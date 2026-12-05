package com.movtery.zalithlauncher.ui.screens.content

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation3.runtime.NavBackStack
import com.movtery.zalithlauncher.game.account.MicrosoftAuthCodeHolder
import com.movtery.zalithlauncher.ui.base.BaseScreen
import com.movtery.zalithlauncher.ui.components.MarqueeText
import com.movtery.zalithlauncher.ui.screens.NormalNavKey
import com.movtery.zalithlauncher.ui.screens.TitledNavKey
import com.movtery.zalithlauncher.ui.screens.navigateTo
import com.movtery.zalithlauncher.utils.string.isNotEmptyOrBlank
import com.movtery.zalithlauncher.viewmodel.EventViewModel
import com.movtery.zalithlauncher.viewmodel.ScreenBackStackViewModel
import kotlinx.coroutines.delay
import org.apache.commons.io.FileUtils

fun NavBackStack<TitledNavKey>.navigateToWeb(webUrl: String) = this.navigateTo(
    screenKey = NormalNavKey.WebScreen(webUrl),
    useClassEquality = true
)

private fun isMicrosoftRedirectUrl(url: String): Boolean {
    val lower = url.lowercase()
    return when {
        lower.contains("oauth20_desktop.srf") -> true
        lower.contains("oauth2/nativeclient") -> true
        lower.contains("localhost") -> true
        lower.contains("127.0.0.1") -> true
        lower.startsWith("zalith://") -> true
        lower.startsWith("msauth://") -> true
        lower.startsWith("foxy://") -> true
        lower.contains("login.live.com") && lower.contains("code=") && !lower.contains("authorize") -> true
        lower.contains("login.microsoftonline.com") && lower.contains("code=") && !lower.contains("authorize") -> true
        else -> false
    }
}

private fun parseAuthCode(url: String): String? {
    try {
        // 1. Query ?code=
        var code = Uri.parse(url).getQueryParameter("code")
        // 2. Fragment #code=
        if (code == null) {
            val frag = Uri.parse(url).fragment
            if (frag != null) {
                frag.split("&").forEach { part ->
                    if (part.startsWith("code=")) code = part.substringAfter("code=")
                }
            }
        }
        // 3. Regex als Fallback, nur echtes ? & # code=, NICHT code_challenge!
        if (code == null) {
            code = Regex("[?&#]code=([^&#]+)").find(url)?.groupValues?.get(1)
        }
        return code?.let { Uri.decode(it) }?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) { return null }
}

private fun parseAuthError(url: String): String? {
    try {
        var err = Uri.parse(url).getQueryParameter("error")
        if (err == null) {
            val frag = Uri.parse(url).fragment
            if (frag != null) {
                frag.split("&").forEach { part ->
                    if (part.startsWith("error=")) err = part.substringAfter("error=")
                }
            }
        }
        if (err == null) err = Regex("[?&#]error=([^&#]+)").find(url)?.groupValues?.get(1)
        return err?.let { Uri.decode(it) }?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) { return null }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewScreen(
    key: NormalNavKey.WebScreen,
    backStackViewModel: ScreenBackStackViewModel,
    eventViewModel: EventViewModel
) {
    BaseScreen(
        screenKey = key,
        currentKey = backStackViewModel.mainScreen.currentKey,
        useClassEquality = true
    ) {
        var webUrl by remember { mutableStateOf(key.url) }
        val urlAvailable = remember(webUrl) {
            webUrl.isNotEmptyOrBlank() && webUrl != "about:blank"
        }
        val context = LocalContext.current
        var isWebLoading by rememberSaveable { mutableStateOf(true) }
        val webViewHolder = remember { mutableStateOf<WebView?>(null) }
        var codeCaptured by remember { mutableStateOf(false) }
        var capturedCode by remember { mutableStateOf<String?>(null) }
        var lastUrl by remember { mutableStateOf("") }

        // FIX: Code immer wieder in den Holder schreiben!
        // Wenn irgendwas den Holder leert, schreiben wir ihn sofort wieder rein!
        LaunchedEffect(codeCaptured, capturedCode) {
            while (codeCaptured && capturedCode != null) {
                MicrosoftAuthCodeHolder.authCode = capturedCode
                Log.d("WebViewDebug", "Holder re-asserted, len=${capturedCode?.length}")
                delay(500)
            }
        }

        fun handleUrl(url: String?): Boolean {
            if (url == null) return false
            lastUrl = url
            Log.d("WebViewDebug", "URL: $url")
            if (!isMicrosoftRedirectUrl(url)) return false
            val code = parseAuthCode(url)
            val err = parseAuthError(url)
            Log.d("WebViewDebug", "Redirect! codeLen=${code?.length} err=$err")
            if (code != null) {
                capturedCode = code
                MicrosoftAuthCodeHolder.authCode = code
                codeCaptured = true
                return true
            }
            if (err != null) {
                MicrosoftAuthCodeHolder.authError = err
                codeCaptured = true
                return true
            }
            return false
        }

        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(modifier = Modifier.fillMaxSize().background(color = MaterialTheme.colorScheme.surface)) {
                AnimatedVisibility(visible = isWebLoading && !codeCaptured) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                }
                AnimatedVisibility(visible = webUrl.isNotEmptyOrBlank() && !codeCaptured) {
                    MarqueeText(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).clickable(enabled = urlAvailable) {
                            eventViewModel.sendEvent(EventViewModel.Event.OpenLink(webUrl))
                        },
                        text = webUrl,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = {
                            WebView(context).apply {
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        val url = request?.url?.toString()
                                        if (handleUrl(url)) { view?.stopLoading(); return true }
                                        return false
                                    }
                                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                        super.doUpdateVisitedHistory(view, url, isReload)
                                        if (handleUrl(url)) { view?.stopLoading(); return }
                                        if (url != null && !codeCaptured) webUrl = url
                                    }
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        if (handleUrl(url)) { view?.stopLoading(); return }
                                        webUrl = url ?: ""
                                        isWebLoading = false
                                    }
                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        super.onPageStarted(view, url, favicon)
                                        if (handleUrl(url)) { view?.stopLoading(); return }
                                        webUrl = url ?: ""
                                        isWebLoading = true
                                    }
                                }
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                settings.userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                                val cookieManager = CookieManager.getInstance()
                                cookieManager.setAcceptCookie(true)
                                cookieManager.setAcceptThirdPartyCookies(this, true)
                                settings.cacheMode = WebSettings.LOAD_DEFAULT
                                loadUrl(key.url)
                                webViewHolder.value = this
                            }
                        },
                        update = { }
                    )
                    if (codeCaptured) {
                        Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                                Text(text = "Login erfolgreich!", style = MaterialTheme.typography.titleLarge)
                                Text(text = "Konto wird hinzugefügt...", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
                                Text(text = "Code-Länge: ${capturedCode?.length ?: 0}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                                Text(text = "Bitte NICHT zurück drücken!", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                                Text(text = "Der Launcher geht alleine zurück.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
            DisposableEffect(Unit) {
                onDispose {
                    webViewHolder.value?.apply {
                        stopLoading()
                        loadUrl("about:blank")
                        clearHistory()
                        removeAllViews()
                        destroy()
                    }
                    webViewHolder.value = null
                    val webCache = context.getDir("webview", 0)
                    FileUtils.deleteQuietly(webCache)
                    CookieManager.getInstance().removeAllCookies(null)
                }
            }
        }
    }
}
