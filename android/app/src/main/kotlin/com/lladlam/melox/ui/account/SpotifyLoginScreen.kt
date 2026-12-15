package com.lladlam.melox.ui.account

import com.lladlam.melox.ui.meloXUserMessage

import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.layout.imePadding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.network.MeloXHttpClient
import com.lladlam.melox.core.provider.spotify.SpotifyClientConfig
import com.lladlam.melox.core.provider.spotify.SpotifyOAuth
import com.lladlam.melox.core.provider.spotify.SpotifySessionStore
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXSystemColors
import com.lladlam.melox.ui.legal.MeloXLegalLinks
import kotlinx.coroutines.launch

@Composable
fun SpotifyLoginScreen(onDismiss: () -> Unit, onLoggedIn: () -> Unit) {
    val activityContext = LocalContext.current
    val resources = LocalResources.current
    val context = activityContext.applicationContext
    var error by remember { mutableStateOf<String?>(null) }
    var authorizing by remember { mutableStateOf(false) }
    var clientIdInput by remember { mutableStateOf(SpotifyClientConfig.read(context)) }
    var configured by remember { mutableStateOf(SpotifyClientConfig.isConfigured(context)) }
    val scope = rememberCoroutineScope()
    val doneMessage = stringResource(R.string.account_spotify_return)

    BackHandler(onBack = onDismiss)

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        MeloXLoginHeader(
            title = stringResource(R.string.account_login_spotify),
            onBack = onDismiss,
            onCancel = onDismiss,
        )
        Text(
            stringResource(R.string.account_spotify_hint),
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = .68f),
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        // The Client ID stays visible and editable after saving: a typo
        // must never become a dead end that only clearing app data fixes.
        Text(
            stringResource(R.string.account_spotify_client_hint, SpotifyOAuth.RedirectUri),
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = .68f),
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        MeloXGlassTextField(
            value = clientIdInput,
            onValueChange = { clientIdInput = it; error = null },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.account_spotify_client_placeholder), maxLines = 1) },
            singleLine = true,
        )
        MeloXGlassButton(
            onClick = {
                val candidate = clientIdInput.trim()
                if (!isValidSpotifyClientId(candidate)) {
                    error = "Client ID 格式不正确：应为 16–64 位字母或数字（Spotify 后台通常为 32 位）"
                } else {
                    // Changing the Client ID invalidates tokens issued under
                    // the old app: clear the session so it cannot be reused.
                    if (candidate != SpotifyClientConfig.effective(context)) {
                        SpotifySessionStore.clear(context)
                        SessionExpiry.clear(
                            context,
                            com.lladlam.melox.core.music.model.MusicSource.Spotify,
                        )
                    }
                    SpotifyClientConfig.write(context, candidate)
                    clientIdInput = candidate
                    configured = true
                    error = null
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = clientIdInput.isNotBlank(),
            style = MeloXGlassButtonStyle.Plain,
        ) { Text(stringResource(R.string.account_save_client_id)) }
        if (configured) {
            MeloXGlassButton(
                onClick = {
                    SpotifyClientConfig.clear(context)
                    SpotifySessionStore.clear(context)
                    clientIdInput = ""
                    configured = SpotifyClientConfig.isConfigured(context)
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                style = MeloXGlassButtonStyle.Plain,
            ) { Text("清除已保存的 Client ID", color = com.lladlam.melox.ui.glass.MeloXDestructiveRed) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
        // 上游 0.6.2（22ebcb3）：改走 loopback 授权，本地起一个回环端口接回调，
        // 不再依赖 SpotifyCallbackActivity。
        MeloXGlassButton(
            onClick = {
                if (authorizing) return@MeloXGlassButton
                authorizing = true
                error = null
                scope.launch {
                    runCatching {
                        SpotifyOAuth(context, SpotifyClientConfig.effective(context), MeloXHttpClient.shared)
                            .authorize(doneMessage)
                    }.onSuccess {
                        authorizing = false
                        onLoggedIn()
                    }.onFailure {
                        authorizing = false
                        error = it.meloXUserMessage(resources.getString(R.string.account_spotify_auth_failed))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = configured && !authorizing,
            style = MeloXGlassButtonStyle.BorderedProminent,
        ) { Text(stringResource(if (authorizing) R.string.account_spotify_waiting else R.string.account_spotify_browser)) }
        Spacer(Modifier.weight(1f))
        MeloXLegalLinks(tint = androidx.compose.ui.graphics.Color(0xFF1DB954))
    }
}

/** Spotify client ids are 32 hex characters; accept a small margin. */
internal fun isValidSpotifyClientId(value: String): Boolean =
    value.length in 16..64 && value.all { it.isLetterOrDigit() }
