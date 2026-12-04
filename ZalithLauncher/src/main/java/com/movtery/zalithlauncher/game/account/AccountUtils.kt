/*
 * Zalith Launcher 2
 * Copyright (C) 2025-2026 MovTery <movtery228@qq.com> and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/gpl-3.0.txt>.
 */

package com.movtery.zalithlauncher.game.account

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.context.COPY_LABEL_DEVICE_CODE
import com.movtery.zalithlauncher.coroutine.Task
import com.movtery.zalithlauncher.coroutine.TaskSystem
import com.movtery.zalithlauncher.game.account.auth_server.AuthServerHelper
import com.movtery.zalithlauncher.game.account.auth_server.data.AuthServer
import com.movtery.zalithlauncher.game.account.auth_server.getAuthServeInfo
import com.movtery.zalithlauncher.game.account.microsoft.AsyncStatus
import com.movtery.zalithlauncher.game.account.microsoft.AuthType
import com.movtery.zalithlauncher.game.account.microsoft.buildFoxyMicrosoftAuthUrl
import com.movtery.zalithlauncher.game.account.microsoft.exchangeAuthorizationCode
import com.movtery.zalithlauncher.game.account.microsoft.microsoftAuthAsync
import com.movtery.zalithlauncher.path.DOWNLOAD_OKHTTP_CLIENT
import com.movtery.zalithlauncher.path.URL_USER_AGENT
import com.movtery.zalithlauncher.ui.AndroidStringText
import com.movtery.zalithlauncher.ui.androidText
import com.movtery.zalithlauncher.ui.screens.content.elements.MicrosoftLoginOperation
import com.movtery.zalithlauncher.utils.copyText
import com.movtery.zalithlauncher.utils.logging.Logger
import com.movtery.zalithlauncher.viewmodel.ErrorViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.util.*

private const val TAG = "AccountUtils"

// --- NEU: Hier landet der Code aus dem Browser / WebView ---
object MicrosoftAuthCodeHolder {
    @Volatile var code: String? = null
    @Volatile var error: String? = null
    fun reset() { code = null; error = null }
}

fun Account.isAuthServerAccount(): Boolean {
    return !isLocalAccount() && !Objects.isNull(otherBaseUrl) && otherBaseUrl != "0"
}

fun Account.isMicrosoftAccount(): Boolean {
    return accountType == AccountType.MICROSOFT.tag
}

fun Account.isLocalAccount(): Boolean {
    return accountType == AccountType.LOCAL.tag
}

fun Account?.isNoLoginRequired(): Boolean {
    return this == null || isLocalAccount()
}

fun Account.isSkinChangeAllowed(): Boolean {
    return isMicrosoftAccount() || isLocalAccount()
}

fun Account.accountTypePriority(): Int {
    return when (this.accountType) {
        AccountType.MICROSOFT.tag -> 0
        null -> Int.MAX_VALUE
        else -> 1
    }
}

private const val MICROSOFT_LOGGING_TASK = "microsoft_logging_task"

fun isMicrosoftLogging() = TaskSystem.containsTask(MICROSOFT_LOGGING_TASK)

fun microsoftLogin(
    context: Context,
    useSystemBrowser: Boolean,
    toWeb: (url: String) -> Unit,
    toSystemBrowser: (url: String) -> Unit,
    backToMain: () -> Unit,
    checkIfInWebScreen: () -> Boolean,
    updateOperation: (MicrosoftLoginOperation) -> Unit,
    showToast: (AndroidStringText, duration: Int) -> Unit,
    submitError: (ErrorViewModel.ThrowableMessage) -> Unit,
    onSuccess: () -> Unit = {}
) {
    val task = Task.runTask(
        id = MICROSOFT_LOGGING_TASK,
        dispatcher = Dispatchers.IO,
        task = { task ->
            Logger.info(TAG, "Starting Microsoft account login (Browser / Auth-Code Flow)")
            MicrosoftAuthCodeHolder.reset()
            task.updateProgress(-1f)
            task.updateMessage(androidText(R.string.account_microsoft_fetch_device_code))

            // 1. Browser-Login-URL bauen (statt Device-Code!)
            val authUrl = buildFoxyMicrosoftAuthUrl()
            Logger.debug(TAG, "Auth URL: $authUrl")

            withContext(Dispatchers.Main) {
                if (useSystemBrowser) {
                    toSystemBrowser(authUrl)
                } else {
                    toWeb(authUrl)
                }
            }

            // 2. Auf den Code warten (max. 10 Minuten)
            // Der Code wird von der WebView / vom Deep-Link in MicrosoftAuthCodeHolder.code gesetzt
            task.updateProgress(-1f)
            task.updateMessage(androidText(R.string.account_microsoft_get_token, ""))
            var code: String? = null
            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < 10 * 60 * 1000) {
                code = MicrosoftAuthCodeHolder.code
                if (code != null) break
                if (MicrosoftAuthCodeHolder.error != null) {
                    throw CancellationException("Microsoft login error: ${MicrosoftAuthCodeHolder.error}")
                }
                // Wenn User die WebView verlassen hat -> abbrechen
                if (!useSystemBrowser && !checkIfInWebScreen()) {
                    Logger.debug(TAG, "User left the web page during Microsoft login")
                    showToast(androidText(R.string.account_microsoft_exit_by_user), Toast.LENGTH_LONG)
                    throw CancellationException("User left web page")
                }
                delay(500)
            }
            val authCode = code ?: throw CancellationException("Microsoft login timed out - no code received")

            if (!useSystemBrowser) {
                backToMain()
            }

            // 3. Code gegen Token tauschen + Xbox + Minecraft (wie bisher)
            task.updateProgress(0.1f)
            val account = exchangeAuthorizationCode(
                code = authCode,
                context = coroutineContext
            ) { asyncStatus ->
                when (asyncStatus) {
                    AsyncStatus.GETTING_ACCESS_TOKEN -> { task.updateProgress(0.25f); task.updateMessage(androidText(R.string.account_microsoft_getting_access_token)) }
                    AsyncStatus.GETTING_XBL_TOKEN -> { task.updateProgress(0.4f); task.updateMessage(androidText(R.string.account_microsoft_getting_xbl_token)) }
                    AsyncStatus.GETTING_XSTS_TOKEN -> { task.updateProgress(0.55f); task.updateMessage(androidText(R.string.account_microsoft_getting_xsts_token)) }
                    AsyncStatus.AUTHENTICATE_MINECRAFT -> { task.updateProgress(0.7f); task.updateMessage(androidText(R.string.account_microsoft_authenticate_minecraft)) }
                    AsyncStatus.VERIFY_GAME_OWNERSHIP -> { task.updateProgress(0.85f); task.updateMessage(androidText(R.string.account_microsoft_verify_game_ownership)) }
                    AsyncStatus.GETTING_PLAYER_PROFILE -> { task.updateProgress(1f); task.updateMessage(androidText(R.string.account_microsoft_getting_player_profile)) }
                }
            }
            task.updateMessage(androidText(R.string.account_logging_in_saving))
            account.downloadYggdrasil()
            AccountsManager.saveAccount(account)
            AccountsManager.markSessionValidated(account)
            Logger.info(TAG, "Microsoft account login successful: ${account.username}")
            onSuccess()
        },
        onError = { th ->
            if (th !is CancellationException) {
                Logger.error(TAG, "Microsoft account login failed", th)
                submitError(
                    ErrorViewModel.ThrowableMessage(
                        title = androidText(R.string.account_logging_in_failed),
                        message = accountErrorText(th)
                    )
                )
            }
        },
        onFinally = {
            updateOperation(MicrosoftLoginOperation.None)
        }
    )

    TaskSystem.submitTask(task)
}

private suspend fun microsoftAuth(
    authType: AuthType,
    refreshToken: String,
    accessToken: String = "NULL",
    updateProgress: (Float) -> Unit,
    updateMessage: (AndroidStringText?) -> Unit,
): Account {
    return microsoftAuthAsync(authType, refreshToken, accessToken) { asyncStatus ->
        when (asyncStatus) {
            AsyncStatus.GETTING_ACCESS_TOKEN -> {
                updateProgress(0.25f)
                updateMessage(androidText(R.string.account_microsoft_getting_access_token))
            }
            AsyncStatus.GETTING_XBL_TOKEN -> {
                updateProgress(0.4f)
                updateMessage(androidText(R.string.account_microsoft_getting_xbl_token))
            }
            AsyncStatus.GETTING_XSTS_TOKEN -> {
                updateProgress(0.55f)
                updateMessage(androidText(R.string.account_microsoft_getting_xsts_token))
            }
            AsyncStatus.AUTHENTICATE_MINECRAFT -> {
                updateProgress(0.7f)
                updateMessage(androidText(R.string.account_microsoft_authenticate_minecraft))
            }
            AsyncStatus.VERIFY_GAME_OWNERSHIP -> {
                updateProgress(0.85f)
                updateMessage(androidText(R.string.account_microsoft_verify_game_ownership))
            }
            AsyncStatus.GETTING_PLAYER_PROFILE -> {
                updateProgress(1f)
                updateMessage(androidText(R.string.account_microsoft_getting_player_profile))
            }
        }
    }
}

fun microsoftRefresh(
    account: Account,
    onSuccess: suspend (Account, Task) -> Unit,
    onFailed: (th: Throwable) -> Unit = {},
    onFinally: () -> Unit = {}
): Task? {
    if (TaskSystem.containsTask(account.profileId)) return null

    return Task.runTask(
        id = account.profileId,
        dispatcher = Dispatchers.IO,
        task = { task ->
            account.refreshMicrosoft(task)
            onSuccess(account, task)
        },
        onError = { e ->
            if (e is CancellationException) return@runTask
            onFailed(e)
        },
        onFinally = onFinally
    )
}

suspend fun Account.refreshMicrosoft(task: Task) {
    val newAcc = microsoftAuth(
        AuthType.Refresh,
        refreshToken,
        accessToken,
        updateProgress = task::updateProgress,
        updateMessage = task::updateMessage,
    )
    apply {
        this.accessToken = newAcc.accessToken
        this.clientToken = newAcc.clientToken
        this.profileId = newAcc.profileId
        this.username = newAcc.username
        this.refreshToken = newAcc.refreshToken
        this.xUid = newAcc.xUid
    }
}

fun otherLogin(
    context: Context,
    account: Account,
    onSuccess: suspend (Account, task: Task) -> Unit = { _, _ -> },
    onFailed: (th: Throwable) -> Unit = {},
    onFinally: () -> Unit = {}
): Task? {
    if (TaskSystem.containsTask(account.uniqueUUID)) return null

    return AuthServerHelper(
        baseUrl = account.otherBaseUrl!!,
        serverName = account.accountType!!,
        email = account.otherAccount!!,
        password = account.otherPassword!!,
        onSuccess = onSuccess,
        onFailed = onFailed,
        onFinally = onFinally
    ).justLogin(context, account)
}

fun Throwable.isReloginRequired(): Boolean {
    val error = (this as? AccountLoginException)?.error ?: return false
    return error is LoginError.CredentialsExpired ||
            (error is LoginError.Api &&
                    error.stage == LoginStage.AUTH_SERVER_REFRESH &&
                    error.httpStatus == 403)
}

fun localLogin(userName: String, userUUID: String?) {
    val account = if (userUUID != null) {
        Account(
            username = userName,
            profileId = userUUID,
            accountType = AccountType.LOCAL.tag
        )
    } else {
        Account(
            username = userName,
            accountType = AccountType.LOCAL.tag
        )
    }
    AccountsManager.saveAccount(account)
}

private val regex = Regex("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})")

fun accountUUID(input: String): UUID {
    val formatted = regex.replace(input, "$1-$2-$3-$4-$5")
    return UUID.fromString(formatted)
}

fun accountUUID(input: UUID): String {
    return input.toString().replace("-", "")
}

fun getUUIDFromUserName(username: String): UUID {
    return UUID.nameUUIDFromBytes(("OfflinePlayer:$username").toByteArray(Charsets.UTF_8))
}

fun addOtherServer(
    serverUrl: String,
    onThrowable: (Throwable) -> Unit = {}
) {
    val task = Task.runTask(
        task = { task ->
            task.updateProgress(-1f)
            task.updateMessage(androidText(R.string.account_other_login_getting_full_url))
            val isNide8 = isValidPassportId(serverUrl)
            val fullServerUrl = if (isNide8) {
                "https://auth.mc-user.com:233/$serverUrl"
            } else {
                tryGetFullServerUrl(serverUrl)
            }
            ensureActive()
            task.updateProgress(0.5f)
            task.updateMessage(androidText(R.string.account_other_login_getting_server_info))
            runCatching {
                getAuthServeInfo(fullServerUrl)
            }.onFailure { th ->
                Logger.error(TAG, "Failed to get server info", th)
                onThrowable(th)
            }.getOrNull()?.let { data ->
                JSONObject(data).optJSONObject("meta")?.let { meta ->
                    if (AccountsManager.isAuthServerExists(fullServerUrl)) {
                        return@runTask
                    }
                    val server = AuthServer(
                        serverName = meta.optString("serverName"),
                        baseUrl = fullServerUrl,
                        register = if (!isNide8) {
                            meta.optJSONObject("links")?.optString("register") ?: ""
                        } else "https://login.mc-user.com:233/$serverUrl"
                    )
                    task.updateProgress(0.8f)
                    task.updateMessage(androidText(R.string.account_other_login_saving_server))
                    AccountsManager.saveAuthServer(server)
                    task.updateProgress(1f)
                    task.updateMessage(androidText(R.string.generic_done))
                }
            }
        },
        onError = { e ->
            onThrowable(e)
            Logger.error(TAG, "Failed to add auth server", e)
        }
    )

    TaskSystem.submitTask(task)
}

@Composable
fun getAccountTypeName(account: Account): String {
    return if (account.isMicrosoftAccount()) {
        stringResource(R.string.account_type_microsoft)
    } else if (account.isAuthServerAccount()) {
        account.accountType ?: "Unknown"
    } else {
        stringResource(R.string.account_type_local)
    }
}

fun tryGetFullServerUrl(baseUrl: String): String {
    fun String.addSlashIfMissing(): String {
        if (!endsWith("/")) return "$this/"
        return this
    }

    val initialUrl = addHttpsIfMissing(baseUrl)

    fun probe(url: String): Response =
        DOWNLOAD_OKHTTP_CLIENT.newCall(
            Request.Builder().url(url).header("User-Agent", URL_USER_AGENT).build()
        ).execute()

    return runCatching {
        var finalUrl = initialUrl

        probe(finalUrl).use { response ->
            response.header("x-authlib-injector-api-location")?.let { ali ->
                val resolved = response.request.url.resolve(ali)?.toString()?.addSlashIfMissing()
                if (resolved != null && resolved != finalUrl.addSlashIfMissing()) {
                    finalUrl = resolved
                }
            }
        }

        finalUrl.addSlashIfMissing()
    }.getOrElse { e ->
        Logger.error(TAG, "Failed to get full server url", e)
        initialUrl
    }
}

private fun addHttpsIfMissing(baseUrl: String): String {
    return if (!baseUrl.startsWith("http://", true) && !baseUrl.startsWith("https://")) {
        "https://$baseUrl".lowercase(Locale.ROOT)
    } else baseUrl.lowercase(Locale.ROOT)
}

fun getPassportServerId(url: String): String {
    return url.replace("https://auth.mc-user.com:233/", "").trimEnd('/')
}

private fun isValidPassportId(id: String): Boolean {
    val pattern = Regex("^[0-9a-f]{32}$", RegexOption.IGNORE_CASE)
    return pattern.matches(id)
}
