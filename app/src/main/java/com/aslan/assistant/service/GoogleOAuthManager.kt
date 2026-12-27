package com.aslan.assistant.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.SecureKeyStore
import com.aslan.assistant.llm.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class GoogleOAuthScopeSelection(
    val youtube: Boolean = true,
    val drive: Boolean = true,
    val gmail: Boolean = true,
    val photos: Boolean = true
)

/**
 * RFC 8252 Native App OAuth 2.0 PKCE + Loopback (`127.0.0.1`) Sign-In Manager for Google Account.
 * - Opens Google's official browser Account Chooser & Permission Consent Screen.
 * - Exchanges authorization code + PKCE verifier for encrypted `access_token` + `refresh_token`.
 * - Automatically refreshes expired access tokens silently in the background forever.
 */
object GoogleOAuthManager {
    const val SLOT_CLIENT_ID = "api_key_tool_google_client_id"
    const val SLOT_CLIENT_SECRET = "api_key_tool_google_client_secret"
    const val SLOT_ACCESS_TOKEN = GoogleWorkspaceTools.SLOT_GOOGLE_OAUTH_TOKEN
    const val SLOT_REFRESH_TOKEN = "api_key_tool_google_refresh_token"
    const val SLOT_EXPIRES_AT_MS = "api_key_tool_google_expires_at_ms"

    private const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
    private const val USERINFO_ENDPOINT = "https://www.googleapis.com/oauth2/v3/userinfo"
    private const val LOOPBACK_TIMEOUT_MS = 180_000

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val secureRandom = SecureRandom()

    fun isSignedIn(): Boolean {
        return SecureKeyStore.hasKey(SLOT_ACCESS_TOKEN) || SecureKeyStore.hasKey(SLOT_REFRESH_TOKEN)
    }

    fun hasClientId(): Boolean = !getClean(SLOT_CLIENT_ID).isNullOrBlank()

    private fun getClean(slot: String): String? = SecureKeyStore.getKey(slot)
        ?.replace("\r", "")
        ?.replace("\n", "")
        ?.trim()
        ?.trim('"', '\'')
        ?.takeIf { it.isNotBlank() }

    internal fun generateCodeVerifier(): String {
        val bytes = ByteArray(48)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    internal fun computePkceS256Challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    internal fun buildScopeList(selection: GoogleOAuthScopeSelection): String {
        val scopes = mutableListOf("openid", "email", "profile")
        if (selection.youtube) {
            scopes.add("https://www.googleapis.com/auth/youtube")
        }
        if (selection.drive) {
            scopes.add("https://www.googleapis.com/auth/drive.file")
            scopes.add("https://www.googleapis.com/auth/drive.readonly")
        }
        if (selection.gmail) {
            scopes.add("https://www.googleapis.com/auth/gmail.modify")
        }
        if (selection.photos) {
            scopes.add("https://www.googleapis.com/auth/photospicker.mediaitems.readonly")
        }
        return scopes.joinToString(" ")
    }

    internal fun buildAuthorizationUrl(
        clientId: String,
        redirectUri: String,
        codeChallenge: String,
        state: String,
        scopeString: String,
        loginHintEmail: String? = null
    ): String {
        fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")
        return buildString {
            append(AUTH_ENDPOINT)
            append("?client_id=").append(enc(clientId.trim()))
            append("&redirect_uri=").append(enc(redirectUri))
            append("&response_type=code")
            append("&scope=").append(enc(scopeString))
            append("&code_challenge=").append(enc(codeChallenge))
            append("&code_challenge_method=S256")
            append("&state=").append(enc(state))
            append("&access_type=offline")
            append("&prompt=consent")
            if (!loginHintEmail.isNullOrBlank()) {
                append("&login_hint=").append(enc(loginHintEmail.trim()))
            }
        }
    }

    internal fun parseCallbackQuery(requestLine: String): Map<String, String> {
        val pathPart = requestLine.split(' ').getOrNull(1) ?: return emptyMap()
        val query = pathPart.substringAfter('?', "")
        if (query.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        query.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotBlank()) out[k] = v
            }
        }
        return out
    }

    /**
     * Launches Google's official browser account picker & permission consent screen via loopback PKCE.
     */
    suspend fun signInInteractive(
        context: Context,
        scopes: GoogleOAuthScopeSelection = GoogleOAuthScopeSelection()
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val clientId = getClean(SLOT_CLIENT_ID)
            ?: return@withContext false to "Önce Google Cloud OAuth İstemci Kimliği (Desktop App Client ID) girin."
        val clientSecret = getClean(SLOT_CLIENT_SECRET)
        val loginHint = SettingsStore.googleToolsSettings.value.googleEmailAccount.takeIf { it.contains("@") }

        val verifier = generateCodeVerifier()
        val challenge = computePkceS256Challenge(verifier)
        val state = generateCodeVerifier().take(24)
        val scopeStr = buildScopeList(scopes)

        var server: ServerSocket? = null
        try {
            server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            server.soTimeout = LOOPBACK_TIMEOUT_MS
            val port = server.localPort
            val redirectUri = "http://127.0.0.1:$port/oauth2callback"
            val authUrl = buildAuthorizationUrl(
                clientId = clientId,
                redirectUri = redirectUri,
                codeChallenge = challenge,
                state = state,
                scopeString = scopeStr,
                loginHintEmail = loginHint
            )

            // Open Google's official account picker & consent page in the user's browser
            withContext(Dispatchers.Main) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }

            AppLogger.info("GoogleOAuth", "Google hesap seçme ve izin ekranı tarayıcıda açıldı (port=$port).")

            val socket = server.accept()
            val params = socket.use { client ->
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                val firstLine = reader.readLine().orEmpty()
                val parsed = parseCallbackQuery(firstLine)
                val isError = !parsed["error"].isNullOrBlank()
                val htmlBody = if (isError) {
                    "<html><meta charset='utf-8'><body style='font-family:sans-serif;padding:28px;background:#111;color:#fff'><h2>İzin İptal Edildi</h2><p>Aslan AI Asistan uygulamasına geri dönebilirsiniz.</p></body></html>"
                } else {
                    "<html><meta charset='utf-8'><body style='font-family:sans-serif;padding:28px;background:#0b132b;color:#fff'><h2>✓ Google Hesabı Bağlandı!</h2><p>YouTube, Drive, Gmail ve Fotoğraflar yetkisi alındı. Şimdi Aslan AI Asistan uygulamasına dönebilirsiniz.</p></body></html>"
                }
                val bytes = htmlBody.toByteArray(Charsets.UTF_8)
                val httpResp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                client.getOutputStream().apply {
                    write(httpResp.toByteArray(Charsets.US_ASCII))
                    write(bytes)
                    flush()
                }
                parsed
            }

            val err = params["error"]
            if (!err.isNullOrBlank()) {
                return@withContext false to "Google girişi iptal edildi veya reddedildi: $err"
            }
            if (params["state"] != state) {
                return@withContext false to "Güvenlik doğrulaması (state) uyuşmadı. Lütfen tekrar deneyin."
            }
            val code = params["code"]?.takeIf { it.isNotBlank() }
                ?: return@withContext false to "Google yetkilendirme kodu dönmedi."

            exchangeCodeForTokens(
                clientId = clientId,
                clientSecret = clientSecret,
                code = code,
                redirectUri = redirectUri,
                codeVerifier = verifier
            )
        } catch (_: SocketTimeoutException) {
            false to "Google giriş süresi doldu (3 dk). Tekrar 'Google ile Giriş Yap' düğmesine dokunabilirsiniz."
        } catch (err: Throwable) {
            AppLogger.error("GoogleOAuth", "Google OAuth akışı başarısız", err)
            false to "Google girişi başarısız: ${err.message ?: err::class.java.simpleName}"
        } finally {
            runCatching { server?.close() }
        }
    }

    private fun exchangeCodeForTokens(
        clientId: String,
        clientSecret: String?,
        code: String,
        redirectUri: String,
        codeVerifier: String
    ): Pair<Boolean, String> {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("redirect_uri", redirectUri)
            .add("grant_type", "authorization_code")
            .apply {
                if (!clientSecret.isNullOrBlank()) add("client_secret", clientSecret)
            }
            .build()

        val req = Request.Builder()
            .url(TOKEN_ENDPOINT)
            .post(form)
            .header("Accept", "application/json")
            .build()

        return SharedHttpClient.withTimeout(25).newCall(req).execute().use { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                return@use false to "Google token değişimi başarısız (HTTP ${resp.code}): ${body.take(180)}"
            }
            val root = json.parseToJsonElement(body) as? JsonObject
                ?: return@use false to "Google token yanıtı okunamadı."
            val accessToken = (root["access_token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@use false to "Yanıtta access_token bulunamadı."
            val refreshToken = (root["refresh_token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val expiresInSec = (root["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3500L
            val expiresAtMs = System.currentTimeMillis() + (expiresInSec - 90L).coerceAtLeast(60L) * 1000L

            SecureKeyStore.saveKey(SLOT_ACCESS_TOKEN, accessToken)
            if (refreshToken != null) {
                SecureKeyStore.saveKey(SLOT_REFRESH_TOKEN, refreshToken)
            }
            SecureKeyStore.saveKey(SLOT_EXPIRES_AT_MS, expiresAtMs.toString())

            // Fetch connected email from Google userinfo
            val email = fetchSignedInEmail(accessToken)
            if (!email.isNullOrBlank()) {
                SettingsStore.updateGoogleToolsSettings { it.copy(googleEmailAccount = email) }
            }
            AppLogger.info("GoogleOAuth", "Google OAuth bağlantısı tamamlandı (${email ?: "hesap aktif"}, yenileme=${refreshToken != null}).")
            val who = email ?: SettingsStore.googleToolsSettings.value.googleEmailAccount.ifBlank { "Google hesabınız" }
            true to "$who başarıyla bağlandı! YouTube, Drive, Gmail ve Fotoğraflar artık otomatik yenilenen yetkiyle çalışır."
        }
    }

    private fun fetchSignedInEmail(accessToken: String): String? {
        val req = Request.Builder()
            .url(USERINFO_ENDPOINT)
            .get()
            .header("Authorization", "Bearer $accessToken")
            .build()
        return runCatching {
            SharedHttpClient.withTimeout(15).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = json.parseToJsonElement(resp.body.string()) as? JsonObject
                (root?.get("email") as? JsonPrimitive)?.contentOrNull?.trim()
            }
        }.getOrNull()
    }

    /**
     * Returns a live, non-expired Google OAuth access token — silently refreshing via `refresh_token` if expired!
     */
    suspend fun getValidAccessToken(): String? = withContext(Dispatchers.IO) {
        val currentToken = getClean(SLOT_ACCESS_TOKEN)
        val expiresAt = getClean(SLOT_EXPIRES_AT_MS)?.toLongOrNull() ?: 0L
        val now = System.currentTimeMillis()

        // Valid token (or manual token with no tracked expiry)
        if (!currentToken.isNullOrBlank() && (expiresAt == 0L || now < expiresAt)) {
            return@withContext currentToken
        }

        // Try silent refresh using stored refresh_token
        val refreshToken = getClean(SLOT_REFRESH_TOKEN) ?: return@withContext currentToken
        val clientId = getClean(SLOT_CLIENT_ID) ?: return@withContext currentToken
        val clientSecret = getClean(SLOT_CLIENT_SECRET)

        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .apply {
                if (!clientSecret.isNullOrBlank()) add("client_secret", clientSecret)
            }
            .build()

        val req = Request.Builder()
            .url(TOKEN_ENDPOINT)
            .post(form)
            .header("Accept", "application/json")
            .build()

        runCatching {
            SharedHttpClient.withTimeout(20).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.warn("GoogleOAuth", "Token yenileme başarısız: HTTP ${resp.code}")
                    return@use currentToken
                }
                val root = json.parseToJsonElement(resp.body.string()) as? JsonObject ?: return@use currentToken
                val newAccess = (root["access_token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@use currentToken
                val expiresIn = (root["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3500L
                val newExp = System.currentTimeMillis() + (expiresIn - 90L).coerceAtLeast(60L) * 1000L
                SecureKeyStore.saveKey(SLOT_ACCESS_TOKEN, newAccess)
                SecureKeyStore.saveKey(SLOT_EXPIRES_AT_MS, newExp.toString())
                AppLogger.info("GoogleOAuth", "Google OAuth erişim jetonu sessizce yenilendi.")
                newAccess
            }
        }.getOrDefault(currentToken)
    }

    fun signOut() {
        SecureKeyStore.deleteKey(SLOT_ACCESS_TOKEN)
        SecureKeyStore.deleteKey(SLOT_REFRESH_TOKEN)
        SecureKeyStore.deleteKey(SLOT_EXPIRES_AT_MS)
        AppLogger.info("GoogleOAuth", "Google OAuth oturumu kapatıldı.")
    }

    fun openGoogleCloudCredentialsPage(context: Context): Pair<Boolean, String> {
        return runCatching {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/credentials")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
            true to "Google Cloud Kimlik Bilgileri sayfası açıldı (Masaüstü Uygulaması / Desktop App OAuth İstemci Kimliği oluşturabilirsiniz)."
        }.getOrElse { err ->
            false to "Tarayıcı açılamadı: ${err.message}"
        }
    }
}
