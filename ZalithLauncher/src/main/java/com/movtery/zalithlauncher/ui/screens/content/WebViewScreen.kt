package com.movtery.zalithlauncher.ui.screens.content

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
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
import org.apache.commons.io.FileUtils
import java.net.URLDecoder

fun NavBackStack<TitledNavKey>.navigateToWeb(webUrl: String) = this.navigateTo(
    screenKey = NormalNavKey.WebScreen(webUrl),
    useClassEquality = true
)

// === KOMPLETTER FIX: Code in ?code= UND #code= finden + richtig decodieren ===
private fun checkMicrosoftRedirect(url: String?): String? {
    if (url == null) return null
    if (!url.contains("code=") && !url.contains("error=")) return null

    var authCode: String? = null
    var authError: String? = null

    try {
        val uri = Uri.parse(url)
        authCode = uri.getQueryParameter("code")
        authError = uri.getQueryParameter("error")

        // FIX 1: Microsoft schickt Code oft nach # statt nach ?
        // z.B. oauth20_desktop.srf#code=XXX
        if (authCode == null && authError == null && uri.fragment != null) {
            val fragUri = Uri.parse("https://x/?" + uri.fragment)
            authCode = fragUri.getQueryParameter("code")
            authError = fragUri.getQueryParameter("error")
        }

        // FIX 2: Letzter Versuch - direkt im Text suchen
        if (authCode == null && url.contains("code=")) {
            var raw = url.substringAfter("code=")
                .substringBefore("&")
                .substringBefore("#")
            if (raw.isNotEmpty()) {
                authCode = try { URLDecoder.decode(raw, "UTF-8") } catch (e: Exception) { raw }
            }
        }
        if (authError == null && url.contains("error=")) {
            authError = url.substringAfter("error=").substringBefore("&").substringBefore("#")
        }
    } catch (e: Exception) {
        return null
    }

    if (!authCode.isNullOrEmpty()) {
        MicrosoftAuthCodeHolder.authCode = authCode
        return authCode
    }
    if (!authError.isNullOrEmpty()) {
        MicrosoftAuthCodeHolder.authError = authError
        return "ERROR:$authError"
    }
    return null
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
        // FIX 3: Wenn Code da ist, Seite sofort schließen!
        var codeCaptured by remember { mutableStateOf(false) }

        // Wenn Code gefunden -> WebView stoppen + zurück gehen
        LaunchedEffect(codeCaptured) {
            if (codeCaptured) {
                webViewHolder.value?.stopLoading()
                webViewHolder.value?.loadUrl("about:blank")
                isWebLoading = false
                // Kurz warten damit Holder gesetzt ist, dann zurück
                kotlinx.coroutines.delay(300)
                try {
                    backStackViewModel.mainScreen.removeLastOrNull()
                } catch (e: Exception) {
                    // Falls remove nicht geht, einfach nichts tun - Holder ist schon gesetzt
                }
            }
        }

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(color = MaterialTheme.colorScheme.surface)
            ) {
                AnimatedVisibility(visible = isWebLoading && !codeCaptured) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                    )
                }
                AnimatedVisibility(visible = webUrl.isNotEmptyOrBlank() && !codeCaptured) {
                    MarqueeText(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                            .clickable(enabled = urlAvailable) {
                                eventViewModel.sendEvent(EventViewModel.Event.OpenLink(webUrl))
                            },
                        text = webUrl,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = {
                        WebView(context).apply {
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val url = request?.url?.toString()
                                    // Nur bei oauth20_desktop.srf oder code= abfangen
                                    if (url != null && (url.contains("oauth20_desktop") || url.contains("code=") || url.contains("error="))) {
                                        if (checkMicrosoftRedirect(url) != null) {
                                            codeCaptured = true
                                            view?.stopLoading()
                                            return true
                                        }
                                    } else if (checkMicrosoftRedirect(url) != null) {
                                        codeCaptured = true
                                        view?.stopLoading()
                                        return true
                                    }
                                    return false
                                }
                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    // FIX: Microsoft macht nach dem E-Mail-Code einen JS-Redirect
                                    // ohne onPageStarted - nur hier sehen wir ihn!
                                    if (checkMicrosoftRedirect(url) != null) {
                                        codeCaptured = true
                                        view?.stopLoading()
                                    }
                                    if (url != null && !codeCaptured) webUrl = url
                                }
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    if (checkMicrosoftRedirect(url) != null) {
                                        codeCaptured = true
                                        view?.stopLoading()
                                        return
                                    }
                                    webUrl = url ?: ""
                                    isWebLoading = false
                                }
                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    if (checkMicrosoftRedirect(url) != null) {
                                        codeCaptured = true
                                        view?.stopLoading()
                                        return
                                    }
                                    webUrl = url ?: ""
                                    isWebLoading = true
                                }
                            }
                            // FIX: Als echter Chrome ausgeben, sonst blockt Microsoft den Code-Login!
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
