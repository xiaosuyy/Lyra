package com.lladlam.melox.ui.account

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.lladlam.melox.R
import com.lladlam.melox.core.provider.bilibili.BilibiliProvider
import com.lladlam.melox.core.provider.bilibili.BilibiliSessionStore
import com.lladlam.melox.ui.legal.MeloXLegalLinks
import kotlinx.coroutines.delay

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BilibiliLoginScreen(onDismiss: () -> Unit, onLoggedIn: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    // Clear any previous account's web cookies before polling starts, so a
    // stale session can never be mistaken for a fresh login and account
    // switching is always possible. The stored session is untouched until
    // a new login actually completes.
    // Clear synchronously during first composition, BEFORE the AndroidView
    // factory below creates the WebView and calls loadUrl. The previous
    // LaunchedEffect raced loadUrl: the login page could load (and the
    // poller could read) the previous account's cookies first.
    var cookiesCleared by remember {
        clearBilibiliWebCookies()
        mutableStateOf(true)
    }
    BackHandler { webView?.takeIf(WebView::canGoBack)?.goBack() ?: onDismiss() }

    LaunchedEffect(webView, cookiesCleared) {
        if (webView == null || !cookiesCleared) return@LaunchedEffect
        while (true) {
            CookieManager.getInstance().flush()
            val cookie = collectBilibiliCookies()
            // Empty SESSDATA (cookie name present, value blank after a
            // clear/logout) must not count as a completed login.
            val sessData = cookie.split(';')
                .firstOrNull { it.trim().startsWith("SESSDATA=") }
                ?.substringAfter('=')?.trim().orEmpty()
            if (sessData.isNotEmpty() && BilibiliSessionStore.hasRequiredCookies(cookie)) {
                BilibiliSessionStore.write(context, cookie)
                onLoggedIn()
                return@LaunchedEffect
            }
            delay(600)
        }
    }
    DisposableEffect(Unit) { onDispose { webView?.stopLoading(); webView?.destroy() } }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        MeloXLoginHeader(
            title = stringResource(R.string.account_login_bilibili),
            // Chevron mirrors system back: walk the WebView first, then dismiss.
            onBack = { webView?.takeIf(WebView::canGoBack)?.goBack() ?: onDismiss() },
            onCancel = onDismiss,
        )
        if (loading && loadError == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = MeloXBrandRed)
        loadError?.let { message ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(message, color = MaterialTheme.colorScheme.error)
                MeloXGlassButton(
                    onClick = {
                        loadError = null
                        loading = true
                        reloadTick++
                        webView?.loadUrl("https://passport.bilibili.com/login")
                    },
                    style = MeloXGlassButtonStyle.BorderedProminent,
                ) { Text("重试") }
            }
        }
        Box(Modifier.weight(1f)) {
            AndroidView(factory = { viewContext ->
                WebView(viewContext).apply {
                    webView = this
                    CookieManager.getInstance().let { manager ->
                        manager.setAcceptCookie(true)
                        manager.setAcceptThirdPartyCookies(this, true)
                    }
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = BilibiliProvider.UserAgent
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            loading = false
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) {
                                loading = false
                                loadError = "登录页加载失败，请检查网络后重试"
                            }
                        }
                    }
                    loadUrl("https://passport.bilibili.com/login")
                }
            }, modifier = Modifier.fillMaxSize())
        }
        MeloXLegalLinks(
            modifier = Modifier.padding(vertical = 6.dp),
            tint = androidx.compose.ui.graphics.Color(0xFFFB7299),
        )
    }
}

private fun collectBilibiliCookies(): String {
    val manager = CookieManager.getInstance()
    val values = linkedMapOf<String, String>()
    listOf("https://www.bilibili.com/", "https://passport.bilibili.com/", "https://api.bilibili.com/", "https://bilibili.com/").forEach { url ->
        manager.getCookie(url)?.split(';')?.forEach { item ->
            val parts = item.trim().split('=', limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank()) values[parts[0]] = parts[1]
        }
    }
    return values.toSortedMap().entries.joinToString("; ") { (key, value) -> "$key=$value" }
}
