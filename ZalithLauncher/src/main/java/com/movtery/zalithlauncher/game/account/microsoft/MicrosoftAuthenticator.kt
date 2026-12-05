package com.movtery.zalithlauncher.game.account.microsoft

import com.movtery.zalithlauncher.game.account.Account
import com.movtery.zalithlauncher.game.account.AccountLoginException
import com.movtery.zalithlauncher.game.account.AccountType
import com.movtery.zalithlauncher.game.account.AccountsManager
import com.movtery.zalithlauncher.game.account.LoginError
import com.movtery.zalithlauncher.game.account.LoginStage
import com.movtery.zalithlauncher.game.account.microsoft.models.MinecraftAuthResponse
import com.movtery.zalithlauncher.game.account.microsoft.models.XBLProperties
import com.movtery.zalithlauncher.game.account.microsoft.models.XBLRequest
import com.movtery.zalithlauncher.game.account.microsoft.models.XSTSAuthResult
import com.movtery.zalithlauncher.game.account.microsoft.models.XSTSProperties
import com.movtery.zalithlauncher.game.account.microsoft.models.XSTSRequest
import com.movtery.zalithlauncher.game.account.parseLoginApiError
import com.movtery.zalithlauncher.game.account.toAccountLoginException
import com.movtery.zalithlauncher.game.account.wardrobe.SkinModelType
import com.movtery.zalithlauncher.game.account.yggdrasil.findUsing
import com.movtery.zalithlauncher.game.account.yggdrasil.getPlayerProfile
import com.movtery.zalithlauncher.game.account.yggdrasil.getSkinModel
import com.movtery.zalithlauncher.path.GLOBAL_CLIENT
import com.movtery.zalithlauncher.path.GLOBAL_JSON
import com.movtery.zalithlauncher.utils.logging.Logger
import com.movtery.zalithlauncher.utils.network.httpPostJson
import com.movtery.zalithlauncher.utils.network.safeBodyAsJson
import com.movtery.zalithlauncher.utils.network.safeBodyAsText
import com.movtery.zalithlauncher.utils.network.submitForm
import com.movtery.zalithlauncher.utils.string.toUuidStr
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import kotlin.coroutines.CoroutineContext
import com.movtery.zalithlauncher.utils.network.withRetry as withNetworkRetry

private const val TAG = "MicrosoftAuth"

// === AERIX STYLE - KEINE DRITTANBIETER-SPERRE ===
const val FOXY_CLIENT_ID = "00000000402b5328"
const val FOXY_REDIRECT_URI = "https://login.live.com/oauth20_desktop.srf"
// WICHTIG: Genau dieser Scope wie bei Aerix, sonst blockt Microsoft!
const val FOXY_SCOPE = "service::user.auth.xboxlive.com::MBI_SSL"

const val MICROSOFT_AUTH_URL = "https://login.microsoftonline.com"
const val LIVE_AUTH_URL = "https://login.live.com"
const val XBL_AUTH_URL = "https://user.auth.xboxlive.com"
const val XSTS_AUTH_URL = "https://xsts.auth.xboxlive.com"
const val MINECRAFT_SERVICES_URL = "https://api.minecraftservices.com"
private const val TENANT = "/consumers"

fun buildFoxyMicrosoftAuthUrl(): String {
    return "https://login.live.com/oauth20_authorize.srf" +
            "?client_id=" + URLEncoder.encode(FOXY_CLIENT_ID, "UTF-8") +
            "&response_type=code" +
            "&redirect_uri=" + URLEncoder.encode(FOXY_REDIRECT_URI, "UTF-8") +
            "&scope=" + URLEncoder.encode(FOXY_SCOPE, "UTF-8")
}

suspend fun exchangeAuthorizationCode(
    code: String,
    context: CoroutineContext,
    statusUpdate: (AsyncStatus) -> Unit = {}
): Account = coroutineScope {
    statusUpdate(AsyncStatus.GETTING_ACCESS_TOKEN)
    val tokenResponse = withRetry {
        submitForm<JsonObject>(
            // AERIX: altes live.com, NICHT microsoftonline v2.0 - sonst Sperre!
            url = "$LIVE_AUTH_URL/oauth20_token.srf",
            parameters = Parameters.build {
                append("client_id", FOXY_CLIENT_ID)
                append("code", code)
                append("grant_type", "authorization_code")
                append("redirect_uri", FOXY_REDIRECT_URI) // FIX: war redirect_url!
                append("scope", FOXY_SCOPE)
            },
            context = context
        )
    }
    val msAccessToken = tokenResponse["access_token"].text()
    val refreshToken = tokenResponse["refresh_token"].text()
    val xblToken = authenticateXBL(msAccessToken, statusUpdate)
    val xstsToken = authenticateXSTS(xblToken.first, xblToken.second, statusUpdate)
    val authResponse = authenticateMinecraft(xstsToken, statusUpdate)
    verifyGameOwnership(authResponse.accessToken, statusUpdate)
    return@coroutineScope createAccount(authResponse, refreshToken, xblToken.second, statusUpdate)
}

suspend fun microsoftAuthAsync(
    authType: AuthType,
    refreshToken: String,
    accessToken: String = "NULL",
    statusUpdate: (AsyncStatus) -> Unit,
): Account = coroutineScope {
    val (finalAccessToken, newRefreshToken) = when (authType) {
        AuthType.Refresh -> refreshAccessToken(refreshToken, statusUpdate)
        else -> Pair(accessToken, refreshToken)
    }
    val xblToken = authenticateXBL(finalAccessToken, statusUpdate)
    val xstsToken = authenticateXSTS(xblToken.first, xblToken.second, statusUpdate)
    val authResponse = authenticateMinecraft(xstsToken, statusUpdate)
    verifyGameOwnership(authResponse.accessToken, statusUpdate)
    return@coroutineScope createAccount(authResponse, newRefreshToken, xblToken.second, statusUpdate)
}

suspend fun validateAccessToken(account: Account): Boolean = try {
    getPlayerProfile(MINECRAFT_SERVICES_URL, account.accessToken)
    true
} catch (e: AccountLoginException) {
    val apiError = e.error as? LoginError.Api
    if (apiError?.stage == LoginStage.MINECRAFT_PROFILE && apiError.httpStatus in listOf(401, 403, 404)) false else throw e
} catch (e: ResponseException) {
    when (e.response.status.value) { 401, 403 -> false; else -> throw e }
}

private suspend fun refreshAccessToken(refreshToken: String, update: (AsyncStatus) -> Unit): Pair<String, String> {
    update(AsyncStatus.GETTING_ACCESS_TOKEN)
    return withRetry {
        try {
            val response = submitForm<JsonObject>(
                url = "$LIVE_AUTH_URL/oauth20_token.srf",
                parameters = Parameters.build {
                    append("client_id", FOXY_CLIENT_ID)
                    append("refresh_token", refreshToken)
                    append("grant_type", "refresh_token")
                    append("redirect_uri", FOXY_REDIRECT_URI) // FIX: war redirect_url!
                    append("scope", FOXY_SCOPE)
                },
            )
            Pair(response["access_token"].text(), response["refresh_token"]?.jsonPrimitive?.content ?: refreshToken)
        } catch (e: ResponseException) {
            val apiError = e.toAccountLoginException(LoginStage.MICROSOFT_TOKEN).error as LoginError.Api
            if (apiError.response.code == "invalid_grant") {
                throw AccountLoginException(LoginError.CredentialsExpired(stage = LoginStage.MICROSOFT_TOKEN, response = apiError.response), e)
            }
            throw AccountLoginException(apiError, e)
        }
    }
}

private suspend fun authenticateXBL(accessToken: String, update: (AsyncStatus) -> Unit): Pair<String, String> {
    update(AsyncStatus.GETTING_XBL_TOKEN)
    suspend fun requestXblToken(rpsTicket: String): Pair<String, String> {
        val requestBody = XBLRequest(
            properties = XBLProperties(authMethod = "RPS", siteName = "user.auth.xboxlive.com", rpsTicket = rpsTicket),
            relyingParty = "http://auth.xboxlive.com",
            tokenType = "JWT"
        )
        val response = GLOBAL_CLIENT.post("$XBL_AUTH_URL/user/authenticate") {
            contentType(ContentType.Application.Json)
            setBody(requestBody)
        }.safeBodyAsJson<JsonObject>()
        val uhs = response["DisplayClaims"]?.jsonObject?.get("xui")?.jsonArray?.firstOrNull()?.jsonObject?.get("uhs")?.jsonPrimitive?.content
            ?: throw Exception("Missing uhs in XBL response")
        return Pair(response["Token"].text(), uhs)
    }
    return try {
        withRetry {
            try { requestXblToken("d=$accessToken") }
            catch (e: ClientRequestException) {
                if (e.response.status.value == 400) requestXblToken(accessToken) else throw e
            }
        }
    } catch (e: ResponseException) { throw e.toAccountLoginException(LoginStage.XBOX_LIVE) }
}

private suspend fun authenticateXSTS(xblToken: String, uhs: String, update: (AsyncStatus) -> Unit): XSTSAuthResult {
    update(AsyncStatus.GETTING_XSTS_TOKEN)
    return withRetry {
        try {
            val response = httpPostJson<JsonObject>(
                url = "$XSTS_AUTH_URL/xsts/authorize",
                body = XSTSRequest(
                    properties = XSTSProperties(sandboxId = "RETAIL", userTokens = listOf(xblToken)),
                    relyingParty = "rp://api.minecraftservices.com/",
                    tokenType = "JWT"
                ),
            )
            XSTSAuthResult(token = response["Token"].text(), uhs = uhs)
        } catch (e: ResponseException) {
            throw e.toAccountLoginException(LoginStage.XBOX_SECURITY_TOKEN)
        }
    }
}

private suspend fun authenticateMinecraft(xstsResult: XSTSAuthResult, update: (AsyncStatus) -> Unit): MinecraftAuthResponse {
    update(AsyncStatus.AUTHENTICATE_MINECRAFT)
    return withRetry {
        try {
            httpPostJson<MinecraftAuthResponse>(
                url = "$MINECRAFT_SERVICES_URL/authentication/login_with_xbox",
                body = mapOf("identityToken" to "XBL3.0 x=${xstsResult.uhs};${xstsResult.token}"),
            )
        } catch (e: ResponseException) { throw e.toAccountLoginException(LoginStage.MINECRAFT_LOGIN) }
    }
}

private suspend fun verifyGameOwnership(accessToken: String, update: (AsyncStatus) -> Unit) {
    update(AsyncStatus.VERIFY_GAME_OWNERSHIP)
    try {
        withRetry {
            val response = GLOBAL_CLIENT.get("$MINECRAFT_SERVICES_URL/entitlements/mcstore") {
                header(HttpHeaders.Authorization, "Bearer $accessToken")
            }
            if (response.safeBodyAsJson<JsonObject>()["items"]?.jsonArray?.isEmpty() != false) {
                throw AccountLoginException(LoginError.GameNotOwned())
            }
        }
    } catch (e: ResponseException) { throw e.toAccountLoginException(LoginStage.MINECRAFT_ENTITLEMENTS) }
}

private suspend fun createAccount(authResponse: MinecraftAuthResponse, refreshToken: String, uhs: String, statusUpdate: (AsyncStatus) -> Unit): Account {
    statusUpdate(AsyncStatus.GETTING_PLAYER_PROFILE)
    val profile = getPlayerProfile(apiUrl = MINECRAFT_SERVICES_URL, accessToken = authResponse.accessToken)
    val profileId = profile.id
    val account = AccountsManager.loadFromProfileID(profileId, AccountType.MICROSOFT.tag) ?: Account()
    return account.apply {
        this.username = profile.name
        this.accessToken = authResponse.accessToken
        this.expiresAt = System.currentTimeMillis() + authResponse.expiresIn * 1000
        this.accountType = AccountType.MICROSOFT.tag
        this.clientToken = "FoxyLauncher2".toUuidStr().replace("-", "")
        this.profileId = profileId
        this.refreshToken = refreshToken.ifEmpty { "None" }
        this.xUid = uhs
        this.skinModelType = profile.skins.findUsing()?.getSkinModel() ?: SkinModelType.NONE
    }
}

private fun JsonElement?.text() = this?.jsonPrimitive?.content.orEmpty()

private suspend fun <T> withRetry(maxRetries: Int = 3, initialDelay: Long = 1000, maxDelay: Long = 10_000, block: suspend () -> T): T =
    withNetworkRetry("MicrosoftAuthenticator", maxRetries, initialDelay, maxDelay, block)

// --- Für AccountUtils.kt - bleibt drin, wird aber beim Direkt-Login nicht benutzt ---
@kotlinx.serialization.Serializable
data class DeviceCodeResponse(
    @kotlinx.serialization.SerialName("user_code") val userCode: String = "",
    @kotlinx.serialization.SerialName("device_code") val deviceCode: String = "",
    @kotlinx.serialization.SerialName("verification_uri") val verificationUri: String = "",
    @kotlinx.serialization.SerialName("verification_url") val verificationUrl: String = "",
    @kotlinx.serialization.SerialName("expires_in") val expiresIn: Int = 900,
    @kotlinx.serialization.SerialName("interval") val interval: Int = 5,
    @kotlinx.serialization.SerialName("message") val message: String = ""
)

@kotlinx.serialization.Serializable
data class TokenResponse(
    @kotlinx.serialization.SerialName("access_token") val accessToken: String = "",
    @kotlinx.serialization.SerialName("refresh_token") val refreshToken: String = "",
    @kotlinx.serialization.SerialName("expires_in") val expiresIn: Int = 0
)

suspend fun fetchDeviceCodeResponse(context: CoroutineContext): DeviceCodeResponse {
    return withRetry {
        val res = submitForm<DeviceCodeResponse>(
            url = "$MICROSOFT_AUTH_URL$TENANT/oauth2/v2.0/devicecode",
            parameters = Parameters.build {
                append("client_id", FOXY_CLIENT_ID)
                append("scope", "XboxLive.signin offline_access")
            },
            context = context
        )
        if (res.verificationUrl.isEmpty()) res.copy(verificationUrl = res.verificationUri) else res
    }
}

suspend fun getTokenResponse(
    deviceCode: DeviceCodeResponse,
    context: CoroutineContext,
    shouldContinue: (Long) -> Boolean
): TokenResponse {
    val start = System.currentTimeMillis()
    while (true) {
        kotlinx.coroutines.delay((deviceCode.interval * 1000L).coerceAtLeast(1000L))
        val elapsed = (System.currentTimeMillis() - start) / 1000
        if (!shouldContinue(elapsed)) throw CancellationException("Login cancelled by user")
        if (elapsed > deviceCode.expiresIn) throw CancellationException("Device code expired")
        try {
            return submitForm<TokenResponse>(
                url = "$MICROSOFT_AUTH_URL$TENANT/oauth2/v2.0/token",
                parameters = Parameters.build {
                    append("client_id", FOXY_CLIENT_ID)
                    append("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                    append("device_code", deviceCode.deviceCode)
                },
                context = context
            )
        } catch (e: com.movtery.zalithlauncher.game.account.AccountLoginException) {
            val api = e.error as? com.movtery.zalithlauncher.game.account.LoginError.Api
            val code = api?.response?.code ?: ""
            if (code == "authorization_pending" || code == "slow_down") continue
            throw e
        } catch (e: Exception) {
            val msg = (e.message ?: "") + " " + (e.cause?.message ?: "")
            if (msg.contains("authorization_pending") || msg.contains("slow_down")) continue
            if (msg.contains("400")) continue
            throw e
        }
    }
}
