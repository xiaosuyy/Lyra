package com.lladlam.melox.core.provider.applemusic

import android.content.Context
import android.content.Intent
import java.lang.reflect.Proxy

/**
 * Optional bridge to Apple's official MusicKit for Android AARs.
 *
 * Apple distributes `musickitauth-release-*.aar` and
 * `mediaplayback-release-*.aar` through the developer download portal rather
 * than Maven. Reflection keeps the catalog-only build compilable until those
 * official binaries are supplied; it never loads classes from the reverse-
 * engineered Apple Music APK.
 */
object AppleMusicSdkBridge {
    private const val AuthFactory = "com.apple.android.sdk.authentication.AuthenticationFactory"
    private const val MediaControllerFactory = "com.apple.android.music.playback.controller.MediaPlayerControllerFactory"
    private const val TokenProvider = "com.apple.android.sdk.authentication.TokenProvider"
    private const val QueueBuilder = "com.apple.android.music.playback.queue.CatalogPlaybackQueueItemProvider\$Builder"
    private const val QueueProvider = "com.apple.android.music.playback.queue.PlaybackQueueItemProvider"
    private const val MediaItemType = "com.apple.android.music.playback.model.MediaItemType"

    @Volatile
    private var authenticationManager: Any? = null

    @Volatile
    private var mediaPlayerController: Any? = null

    /** Hash of the tokens the live controller was created with (never the tokens). */
    @Volatile
    private var controllerFingerprint: String? = null

    /** True while a MusicKit controller exists and may be producing audio. */
    val isActive: Boolean get() = mediaPlayerController != null

    /**
     * Whether the playback layer actually drives this bridge's transport
     * (pause/resume/seek/position) from its command path. Until it does,
     * starting MusicKit would produce audio the user cannot pause or seek
     * (the UI transport controls Media3), and Media3 could sound on top of
     * it. Playback is therefore honestly disabled — catalog + 30s preview
     * only — until the playback layer wires the transport and flips this.
     * HOOK(playback slice): call [setTransportWired] once pause/resume/
     * seek/position have real callers, and route those commands here
     * whenever [isActive].
     */
    @Volatile
    private var transportWired: Boolean = false

    fun setTransportWired(wired: Boolean) {
        transportWired = wired
        if (!wired) stopAndRelease()
    }

    val isTransportWired: Boolean get() = transportWired

    fun isAuthenticationSdkAvailable(): Boolean = classAvailable(AuthFactory)

    /** AAR present AND transport drivable; otherwise full playback is not offered. */
    fun isPlaybackSdkAvailable(): Boolean =
        transportWired && classAvailable(MediaControllerFactory) && classAvailable(QueueBuilder)

    /** AAR presence alone, for diagnostics/account copy. */
    fun isPlaybackAarPresent(): Boolean =
        classAvailable(MediaControllerFactory) && classAvailable(QueueBuilder)

    fun createAuthenticationIntent(context: Context, developerToken: String): Intent? = runCatching {
        val factory = Class.forName(AuthFactory)
        val manager = factory.getMethod("createAuthenticationManager", Context::class.java)
            .invoke(null, context.applicationContext)
        authenticationManager = manager
        val builder = manager.javaClass
            .getMethod("createIntentBuilder", String::class.java)
            .invoke(manager, developerToken)
        runCatching {
            builder.javaClass
                .getMethod("setHideStartScreen", Boolean::class.javaPrimitiveType)
                .invoke(builder, false)
        }
        builder.javaClass.getMethod("build").invoke(builder) as Intent
    }.getOrNull()

    fun extractMusicUserToken(data: Intent?): String? {
        if (data == null) return null
        return runCatching {
            val manager = authenticationManager ?: return@runCatching null
            val result = manager.javaClass
                .getMethod("handleTokenResult", Intent::class.java)
                .invoke(manager, data)
            val isError = result.javaClass
                .getMethod("isError")
                .invoke(result) as Boolean
            if (isError) {
                null
            } else {
                result.javaClass
                    .getMethod("getMusicUserToken")
                    .invoke(result) as? String
            }
        }.getOrNull()?.takeIf(String::isNotBlank)
    }

    /**
     * Sends a catalog-id queue to Apple's Media Playback SDK. The SDK performs
     * the subscription check, playback lease and DRM session itself.
     */
    fun playCatalogQueue(
        context: Context,
        session: AppleMusicSession,
        catalogIds: List<String>,
        startIndex: Int,
    ): Boolean = runCatching {
        if (!isPlaybackSdkAvailable() || !session.isConfigured || !session.hasUserAuthorization) return false
        // No double audio: a live controller is stopped/released below
        // before any new queue is prepared on it.
        if (catalogIds.isEmpty()) return false
        // Never stack a second MusicKit controller on top of a live one:
        // reuse the existing controller for the same account (stopping it
        // first), or release it before creating one for a different account.
        // Callers starting Media3 playback must call stopPlayback() first so
        // the two engines never sound at once.
        val fingerprint = fingerprint(session)
        val existing = mediaPlayerController
        val controller: Any = if (existing != null && controllerFingerprint == fingerprint) {
            stopPlayback()
            existing
        } else {
            if (existing != null) releasePlayback()
            val tokenProviderClass = Class.forName(TokenProvider)
            val provider = Proxy.newProxyInstance(
                tokenProviderClass.classLoader,
                arrayOf(tokenProviderClass),
            ) { _, method, _ ->
                when (method.name) {
                    "getDeveloperToken" -> session.developerToken
                    "getUserToken" -> session.musicUserToken
                    else -> null
                }
            }
            val controllerFactory = Class.forName(MediaControllerFactory)
            controllerFactory
                .getMethod("createLocalController", Context::class.java, tokenProviderClass)
                .invoke(null, context.applicationContext, provider)
        }
        val builder = Class.forName(QueueBuilder).getConstructor().newInstance()
        val songType = Class.forName(MediaItemType).getField("SONG").getInt(null)
        val ids = catalogIds.toTypedArray()
        builder.javaClass
            .getMethod("items", Int::class.javaPrimitiveType, Array<String>::class.java)
            .invoke(builder, songType, ids)
        runCatching {
            builder.javaClass
                .getMethod("startItemIndex", Int::class.javaPrimitiveType)
                .invoke(builder, startIndex.coerceIn(0, ids.lastIndex.coerceAtLeast(0)))
        }
        // The AAR must actually expose the transport surface; a controller
        // we cannot pause/seek must never start sounding.
        val transportOk = listOf("pause", "play").all { name ->
            runCatching { controller.javaClass.getMethod(name) }.isSuccess
        } && listOf("seekTo", "seekToPosition").any { name ->
            runCatching {
                controller.javaClass.getMethod(name, Long::class.javaPrimitiveType)
            }.isSuccess
        } && listOf("getCurrentPosition", "currentPosition").any { name ->
            runCatching { controller.javaClass.getMethod(name) }.isSuccess
        }
        if (!transportOk) {
            if (controller !== existing) {
                runCatching { controller.javaClass.getMethod("release").invoke(controller) }
            }
            return false
        }
        val queueProvider = builder.javaClass.getMethod("build").invoke(builder)
        controller.javaClass
            .getMethod("prepare", Class.forName(QueueProvider), Boolean::class.javaPrimitiveType)
            .invoke(controller, queueProvider, true)
        mediaPlayerController = controller
        controllerFingerprint = fingerprint
        true
    }.getOrDefault(false)

    // ---- transport controls -------------------------------------------------
    // Reflective and defensive about exact SDK method names: each control
    // tries the documented MusicKit names and reports whether one answered,
    // instead of assuming a single AAR version's surface.

    fun pause(): Boolean = callNoArg("pause")

    fun resume(): Boolean = callNoArg("play")

    fun seekTo(positionMs: Long): Boolean {
        val controller = mediaPlayerController ?: return false
        val target = positionMs.coerceAtLeast(0L)
        for (name in listOf("seekTo", "seekToPosition")) {
            val done = runCatching {
                controller.javaClass
                    .getMethod(name, Long::class.javaPrimitiveType)
                    .invoke(controller, target)
                true
            }.getOrDefault(false) || runCatching {
                controller.javaClass
                    .getMethod(name, Int::class.javaPrimitiveType)
                    .invoke(controller, target.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                true
            }.getOrDefault(false)
            if (done) return true
        }
        return false
    }

    /** Current MusicKit playback position, or null when unavailable. */
    fun currentPositionMs(): Long? = readLong("getCurrentPosition", "currentPosition")

    /** Current MusicKit item duration, or null when unavailable. */
    fun durationMs(): Long? = readLong("getDuration", "duration")

    fun isPlaying(): Boolean {
        val controller = mediaPlayerController ?: return false
        runCatching {
            return controller.javaClass.getMethod("isPlaying").invoke(controller) as Boolean
        }
        // Fall back to the playback-state enum name when isPlaying() is absent.
        val state = runCatching {
            controller.javaClass.getMethod("getPlaybackState").invoke(controller)?.toString()
        }.getOrNull().orEmpty().uppercase()
        return "PLAYING" in state && "PAUSED" !in state
    }

    /**
     * Stops MusicKit audio without releasing the controller. The Media3 side
     * must call this before starting its own playback (and vice versa the
     * queue entry point pauses Media3) so both engines never sound together.
     */
    fun stopPlayback(): Boolean = callNoArg("stop", "pause")

    /** Stop and release the controller; used on logout / account switch. */
    fun stopAndRelease() {
        stopPlayback()
        releasePlayback()
    }

    /** Logout must not leave the previous account's MusicKit audio playing. */
    fun onLogout() = stopAndRelease()

    fun releasePlayback() {
        runCatching { mediaPlayerController?.javaClass?.getMethod("release")?.invoke(mediaPlayerController) }
        mediaPlayerController = null
        controllerFingerprint = null
    }

    private fun callNoArg(vararg names: String): Boolean {
        val controller = mediaPlayerController ?: return false
        for (name in names) {
            val done = runCatching {
                controller.javaClass.getMethod(name).invoke(controller)
                true
            }.getOrDefault(false)
            if (done) return true
        }
        return false
    }

    private fun readLong(vararg names: String): Long? {
        val controller = mediaPlayerController ?: return null
        for (name in names) {
            val value = runCatching {
                (controller.javaClass.getMethod(name).invoke(controller) as? Number)?.toLong()
            }.getOrNull()
            if (value != null && value >= 0L) return value
        }
        return null
    }

    private fun fingerprint(session: AppleMusicSession): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${session.developerToken}\n${session.musicUserToken}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun classAvailable(name: String): Boolean = runCatching { Class.forName(name); true }.getOrDefault(false)
}
