package com.lladlam.melox.ui.account

import com.lladlam.melox.core.provider.applemusic.AppleMusicValidation
import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.layout.imePadding

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.provider.applemusic.AppleMusicSessionStore
import com.lladlam.melox.core.provider.applemusic.AppleMusicSdkBridge
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.legal.MeloXLegalLinks

/**
 * Apple Music credential configuration.
 *
 * Apple does not provide a complete Android third-party authorize() flow like
 * MusicKit on iOS. This screen accepts tokens produced by the user's own
 * MusicKit/backend integration and never asks for an Apple password.
 */
@Composable
fun AppleMusicLoginScreen(
    onDismiss: () -> Unit,
    onLoggedIn: () -> Unit,
) {
    val activityContext = LocalContext.current
    val resources = LocalResources.current
    val context = activityContext.applicationContext
    val initial = remember { AppleMusicSessionStore.read(context) }
    var developerToken by remember { mutableStateOf(initial.developerToken) }
    var musicUserToken by remember { mutableStateOf(initial.musicUserToken) }
    var storefront by remember { mutableStateOf(initial.storefront) }
    var error by remember { mutableStateOf<String?>(null) }
    var validating by remember { mutableStateOf(false) }
    var unverifiedSaved by remember {
        mutableStateOf(initial.isConfigured && !AppleMusicValidation.isVerified(context))
    }
    val scope = rememberCoroutineScope()
    val officialAuthLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val token = AppleMusicSdkBridge.extractMusicUserToken(result.data)?.trim()
        if (token.isNullOrBlank()) {
            error = resources.getString(R.string.account_apple_no_token)
        } else {
            AppleMusicSessionStore.write(
                context, developerToken.trim(), token, storefront.trim(),
            )
            AppleMusicValidation.markVerified(context, developerToken.trim(), token)
            onLoggedIn()
        }
    }

    BackHandler(onBack = onDismiss)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MeloXLoginHeader(
            title = stringResource(R.string.account_configure_apple),
            onBack = onDismiss,
            onCancel = onDismiss,
            modifier = Modifier.padding(horizontal = 0.dp),
        )
        Text(
            stringResource(R.string.account_apple_hint),
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = .62f),
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        MeloXGlassTextField(
            value = developerToken,
            onValueChange = { developerToken = it; error = null },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Developer Token", color = Color.Gray) },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
            ),
        )
        MeloXGlassTextField(
            value = musicUserToken,
            onValueChange = { musicUserToken = it; error = null },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.account_music_user_token), color = Color.Gray) },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
            ),
        )
        MeloXGlassTextField(
            value = storefront,
            onValueChange = { storefront = it.take(8); error = null },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.account_storefront), color = Color.Gray) },
        )
        error?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it)) }
        MeloXGlassButton(
            onClick = {
                val intent = developerToken.trim().takeIf(String::isNotBlank)?.let {
                    AppleMusicSdkBridge.createAuthenticationIntent(context, it)
                }
                if (intent == null) {
                    error = if (developerToken.isBlank()) {
                        resources.getString(R.string.account_developer_token_required)
                    } else {
                        resources.getString(R.string.account_apple_sdk_missing)
                    }
                } else {
                    officialAuthLauncher.launch(intent)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            style = MeloXGlassButtonStyle.BorderedProminent,
        ) { Text(stringResource(R.string.account_apple_sign_in)) }
        if (unverifiedSaved) {
            MeloXInlineMessageText(
                MeloXInlineMessage.info("当前保存的 Token 未通过验证，Apple Music 功能可能不可用。"),
            )
        }
        MeloXGlassButton(
            onClick = {
                // Trim once and use the trimmed values for validate, save
                // and the verified-fingerprint alike; previously a pasted
                // trailing newline validated trimmed but saved/fingerprinted
                // untrimmed, so verification never matched.
                val devToken = developerToken.trim()
                val userToken = musicUserToken.trim()
                val sf = storefront.trim()
                if (devToken.isBlank()) {
                    error = resources.getString(R.string.account_developer_token_required)
                } else if (userToken.isBlank()) {
                    // A catalog probe cannot verify a missing user token;
                    // do not save/mark verified without one.
                    error = "请填写 Music User Token 后再验证保存；仅 Developer Token 无法验证用户授权。"
                } else if (!validating) {
                    validating = true
                    error = null
                    scope.launch {
                        when (val result = AppleMusicValidation.validate(
                            devToken, userToken, sf,
                        )) {
                            AppleMusicValidation.Result.Valid -> {
                                AppleMusicSessionStore.write(
                                    context, devToken, userToken, sf,
                                )
                                AppleMusicValidation.markVerified(
                                    context, devToken, userToken,
                                )
                                validating = false
                                onLoggedIn()
                            }
                            is AppleMusicValidation.Result.Invalid -> {
                                validating = false
                                error = result.message
                            }
                            is AppleMusicValidation.Result.Unreachable -> {
                                // Network failure is not proof the token is
                                // bad: save explicitly as unverified instead
                                // of pretending the login succeeded.
                                AppleMusicSessionStore.write(
                                    context, devToken, userToken, sf,
                                )
                                AppleMusicValidation.markUnverified(context)
                                validating = false
                                unverifiedSaved = true
                                error = result.message + "。已保存为未验证状态，联网后请重新验证。"
                            }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !validating,
            style = MeloXGlassButtonStyle.Bordered,
        ) {
            Text(
                if (validating) "正在验证 Token…"
                else stringResource(R.string.account_save_api_only),
            )
        }
        if (initial.isConfigured) {
            MeloXGlassButton(
                onClick = {
                    AppleMusicSessionStore.clear(context)
                    AppleMusicValidation.markUnverified(context)
                    onLoggedIn()
                },
                modifier = Modifier.fillMaxWidth(),
                style = MeloXGlassButtonStyle.Destructive,
            ) { Text(stringResource(R.string.account_clear_apple)) }
        }
        Spacer(Modifier.weight(1f))
        MeloXLegalLinks()
    }
}
