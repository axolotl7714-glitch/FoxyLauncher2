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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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

fun NavBackStack<TitledNavKey>.navigateToWeb(webUrl: String) = this.navigateTo(
    screenKey = NormalNavKey.WebScreen(webUrl),
    useClassEquality = true
)

// NUR echte Microsoft Redirect-URLs abfangen!
// Alles andere (Login-Seite, 2FA, code_challenge, etc.) IGNORIEREN!
private fun isMicrosoftRedirectUrl(url: String): Boolean {
    val lower = url.lowercase()
    return when {
        // Klassischer Desktop-Redirect von Microsoft
        lower.contains("oauth20_desktop.srf") -> true
        // Native Client Redirect
        lower.contains("oauth2/nativeclient") -> true
        // Localhost Redirect (wird oft benutzt)
        lower.contains("localhost") -> true
        lower.contains("127.0.0.1") -> true
        // Custom Scheme, z.B. zalith://, msauth://, foxy://
        lower.startsWith("zalith://") -> true
        lower.startsWith("msauth://") -> true
        lower.startsWith("foxy://") -> true
        // Generisch: Redirect-URL, die NICHT die Authorize-Seite ist
        // und einen code-Parameter hat
        lower.contains("login.live.com") && lower.contains("code=") && !lower.contains("authorize") -> true
        lower.contains("login.microsoftonline.com") && lower.contains("code=") && !lower.contains("authorize") -> true
        else -> false
    }
}

private fun checkMicrosoftRedirect(url: String?): String? {
    if (url == null) return null
    // WICHTIG: Erst prüfen ob es überhaupt ein Redirect ist!
    // Sonst fangen wir den falschen Code von der Login-Seite ab!
    if (!isMicrosoftRedirectUrl(url)) return null

    try {
        val uri = Uri.parse(url)
        // NUR exakten Parameter "code" nehmen!
        // NIEMALS substringAfter("code="), sonst erwischen wir code_challenge!
        var authCode = uri.getQueryParameter("code")
        var authError = uri.getQueryParameter("error")

        // Code kann auch im Fragment stehen: #code=xxx
        if (authCode == null && uri.fragment != null) {
            val fragUri = Uri.parse("https://x/?" + uri.fragment)
            authCode = fragUri.getQueryParameter("code")
            if (authError == null) authError = fragUri.getQueryParameter("error")
        }

        if (!authCode.isNullOrEmpty()) {
            MicrosoftAuthCodeHolder.authCode = authCode
            return authCode
        }
        if (!authError.isNullOrEmpty()) {
            MicrosoftAuthCodeHolder.authError = authError
            return "ERROR:$authError"
        }
    } catch (e: Exception) {
        return null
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
        var codeCaptured by remember { mutableStateOf(false) }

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

                // WICHTIG: WebView NIE entfernen wenn Code da ist!
                // Nur darüber ein Overlay legen. Sonst wird die WebView
                // zerstört und der Login bricht ab!
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = {
                            WebView(context).apply {
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        val url = request?.url?.toString()
                                        if (checkMicrosoftRedirect(url) != null) {
                                            codeCaptured = true
                                            // NICHT zurück, NICHT about:blank!
                                            // Nur stoppen. Der Launcher macht den Rest alleine!
                                            view?.stopLoading()
                                            return true
                                        }
                                        return false
                                    }
                                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                        super.doUpdateVisitedHistory(view, url, isReload)
                                        if (checkMicrosoftRedirect(url) != null) {
                                            codeCaptured = true
                                            view?.stopLoading()
                                            return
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

                    // Overlay NUR als Anzeige, WebView bleibt darunter!
                    if (codeCaptured) {
                        Box(
                            modifier = Modifier.fillMaxSize()
                                .background(MaterialTheme.colorScheme.surface),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(text = "Login erfolgreich!", style = MaterialTheme.typography.titleLarge)
                                Text(text = "Konto wird hinzugefügt...", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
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
