package com.movtery.zalithlauncher.ui.screens.account

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.movtery.zalithlauncher.game.account.AccountsManager
import com.movtery.zalithlauncher.game.account.microsoft.FOXY_REDIRECT_URI
import com.movtery.zalithlauncher.game.account.microsoft.buildFoxyMicrosoftAuthUrl
import com.movtery.zalithlauncher.game.account.microsoft.exchangeAuthorizationCode
import kotlinx.coroutines.launch
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MicrosoftLoginScreen(
    onLoginSuccess: () -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Microsoft Login wird geladen...") }
    var isLoading by remember { mutableStateOf(false) }
    var alreadyHandled by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("FoxyLauncher2 - Microsoft Login") },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        Text("←")
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val url = request?.url.toString()
                                // Microsoft schickt uns zurück mit ?code=
                                if (!alreadyHandled && (url.startsWith(FOXY_REDIRECT_URI) || url.contains("code="))) {
                                    val code = Uri.parse(url).getQueryParameter("code")
                                    if (code != null) {
                                        alreadyHandled = true
                                        isLoading = true
                                        status = "Verbinde mit Microsoft..."
                                        scope.launch {
                                            try {
                                                val account = exchangeAuthorizationCode(
                                                    code = code,
                                                    context = EmptyCoroutineContext,
                                                    statusUpdate = { s -> status = s.name }
                                                )
                                                AccountsManager.addAccount(account)
                                                AccountsManager.setCurrentAccount(account)
                                                onLoginSuccess()
                                            } catch (e: Exception) {
                                                status = "Fehler: ${e.message}"
                                                isLoading = false
                                                alreadyHandled = false
                                            }
                                        }
                                    }
                                    return true
                                }
                                return false
                            }
                        }
                        loadUrl(buildFoxyMicrosoftAuthUrl())
                    }
                }
            )
            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            if (status.isNotEmpty() && isLoading) {
                Text(text = status, modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}
