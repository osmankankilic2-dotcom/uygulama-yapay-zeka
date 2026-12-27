package com.aslan.assistant.service

import android.content.Context
import com.aslan.assistant.llm.SecureKeyStore
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

object GoogleReadAccess {
    lateinit var app: Context
    const val GMAIL = "https://www.googleapis.com/auth/gmail.readonly"
    const val YOUTUBE = "https://www.googleapis.com/auth/youtube.readonly"
    private const val SLOT = "android_google_read_scopes"

    fun scopes() = SecureKeyStore.getKey(SLOT).orEmpty().split(" ").filter { it == GMAIL || it == YOUTUBE }
    fun request(scopes: List<String>): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(scopes.map { Scope(it) }).build()

    fun disconnect() = SecureKeyStore.deleteKey(SLOT)

    fun accept(result: AuthorizationResult, wanted: List<String>): Boolean {
        val approved = wanted.intersect(result.grantedScopes.toSet())
        return !result.accessToken.isNullOrBlank() && approved.isNotEmpty() &&
            SecureKeyStore.saveKey(SLOT, approved.joinToString(" "))
    }

    // Call from IO only. Play Services handles renewal. Never show a dialog from a background task.
    fun token(approved: List<String>): String? {
        val result = runCatching {
            Tasks.await(Identity.getAuthorizationClient(app).authorize(request(approved)), 15, TimeUnit.SECONDS)
        }.getOrNull() ?: return null
        return result.accessToken?.takeIf { !result.hasResolution() && result.grantedScopes.containsAll(approved) && scopes() == approved }
    }
}
