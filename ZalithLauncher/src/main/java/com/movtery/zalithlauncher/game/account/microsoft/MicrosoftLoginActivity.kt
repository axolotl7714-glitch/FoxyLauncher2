package com.movtery.zalithlauncher.game.account.microsoft

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.movtery.zalithlauncher.game.account.AccountsManager
import kotlinx.coroutines.launch

class MicrosoftLoginActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var alreadyGotCode = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        setContentView(webView)

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.javaScriptCanOpenWindowsAutomatically = true

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url.toString()

                // Microsoft ist fertig -> Code kommt hier an
                // https://login.live.com/oauth20_desktop.srf?code=XXXX
                if (url.startsWith("https://login.live.com/oauth20_desktop.srf")) {
                    if (url.contains("code=") && !alreadyGotCode) {
                        alreadyGotCode = true
                        val code = url.substringAfter("code=").substringBefore("&")
                        webView.stopLoading()

                        lifecycleScope.launch {
                            try {
                                val account = exchangeAuthorizationCode(
                                    code = code,
                                    context = coroutineContext
                                )
                                AccountsManager.addAccount(account)
                                setResult(RESULT_OK)
                                finish()
                            } catch (e: Exception) {
                                e.printStackTrace()
                                alreadyGotCode = false
                            }
                        }
                        return true
                    }
                    if (url.contains("error=")) {
                        finish()
                        return true
                    }
                }
                return false
            }
        }

        webView.loadUrl(buildFoxyMicrosoftAuthUrl())
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
    }
}
