package com.lladlam.melox.ui.player

import com.lladlam.melox.ui.meloXUserMessage

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.playback.MeloXListenTogetherCoordinator
import com.lladlam.melox.ui.MeloXPageHost
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.theme.MeloXTheme
import kotlinx.coroutines.launch

/**
 * Listen-together invite entry.
 *
 * Single confirmation (2026-12-15 audit finding 1): when the user already
 * confirmed in the clipboard dialog, MainActivity passes
 * [EXTRA_ALREADY_CONFIRMED] and this activity joins directly — it must not
 * ask "是否加入" a second time. Entries that did not go through a prior
 * confirmation still get the confirm dialog here.
 */
class MeloXListenTogetherInviteActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val room = intent.getStringExtra("room").orEmpty()
        val inviter = intent.getStringExtra("inviter").orEmpty()
        val alreadyConfirmed = intent.getBooleanExtra(EXTRA_ALREADY_CONFIRMED, false)
        if (room.isBlank() || inviter.isBlank()) {
            finish()
            return
        }
        setContent {
            MeloXPageHost {
                MeloXTheme {
                    val context = LocalContext.current
                    val scope = rememberCoroutineScope()
                    var busy by remember { mutableStateOf(false) }
                    var error by remember { mutableStateOf<String?>(null) }
                    // Bumped to retry after a failed auto-join.
                    var joinAttempt by remember { mutableIntStateOf(0) }

                    fun join() {
                        if (busy) return
                        busy = true
                        error = null
                        scope.launch {
                            val ops = NeteaseMusicOperationsClient(
                                cookieProvider = {
                                    NeteaseSessionStore.readCookie(context.applicationContext)
                                },
                            )
                            runCatching { ops.joinListenTogetherRoom(room, inviter) }
                                .onSuccess {
                                    MeloXListenTogetherCoordinator.adoptRoom(
                                        context.applicationContext, it,
                                    )
                                    finish()
                                }
                                .onFailure { error = it.meloXUserMessage("加入房间失败") }
                            busy = false
                        }
                    }

                    // Already confirmed in the clipboard dialog: join now,
                    // no second confirmation. A failure surfaces below with
                    // retry/cancel instead of re-asking to join.
                    LaunchedEffect(joinAttempt) {
                        if (alreadyConfirmed) join()
                    }

                    MeloXGlassDialog(
                        visible = true,
                        onDismiss = { if (!busy) finish() },
                        busy = busy,
                    ) {
                        Text("发现一起听邀请", style = MaterialTheme.typography.titleLarge)
                        when {
                            busy -> {
                                Row(
                                    modifier = Modifier.padding(top = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator()
                                    Text(
                                        "正在加入房间…",
                                        modifier = Modifier.padding(start = 12.dp),
                                        color = MaterialTheme.colorScheme.onSurface
                                            .copy(alpha = 0.64f),
                                    )
                                }
                            }
                            error != null -> Text(
                                error ?: "加入房间失败",
                                modifier = Modifier.padding(top = 8.dp),
                                color = MaterialTheme.colorScheme.error,
                            )
                            else -> Text(
                                "房间 $room\n是否加入？",
                                modifier = Modifier.padding(top = 8.dp),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.64f),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .padding(top = 18.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            MeloXGlassButton(
                                onClick = { finish() },
                                enabled = !busy,
                                modifier = Modifier.widthIn(min = 96.dp),
                                style = MeloXGlassButtonStyle.Plain,
                            ) { Text("取消", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            if (!alreadyConfirmed || error != null) {
                                Spacer(Modifier.width(10.dp))
                                MeloXGlassButton(
                                    onClick = {
                                        if (alreadyConfirmed) joinAttempt++ else join()
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.widthIn(min = 96.dp),
                                    style = MeloXGlassButtonStyle.BorderedProminent,
                                ) {
                                    Text(
                                        if (error != null) "重试" else "加入",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_ALREADY_CONFIRMED = "already_confirmed"

        fun launch(
            context: Context,
            room: String,
            inviter: String,
            alreadyConfirmed: Boolean = false,
        ) {
            context.startActivity(
                Intent(context, MeloXListenTogetherInviteActivity::class.java)
                    .putExtra("room", room)
                    .putExtra("inviter", inviter)
                    .putExtra(EXTRA_ALREADY_CONFIRMED, alreadyConfirmed)
                    .apply {
                        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
            )
        }
    }
}
