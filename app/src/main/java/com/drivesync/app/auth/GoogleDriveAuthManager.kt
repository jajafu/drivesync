package com.drivesync.app.auth

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.drivesync.app.data.DriveAccountInfo
import com.drivesync.app.drive.GoogleDriveClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

sealed class AuthFlowResult {
    data class Authorized(val accessToken: String, val accountInfo: DriveAccountInfo?) : AuthFlowResult()
    data class NeedsUserConsent(val pendingIntent: PendingIntent) : AuthFlowResult()
    data class Error(val message: String) : AuthFlowResult()
}

class GoogleDriveAuthManager(
    private val context: Context,
    private val driveClient: GoogleDriveClient
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val authClient = Identity.getAuthorizationClient(context.applicationContext)

    private val _accountInfo = MutableStateFlow(loadCachedAccount())
    val accountInfo: StateFlow<DriveAccountInfo?> = _accountInfo.asStateFlow()

    private val _isSignedIn = MutableStateFlow(prefs.getBoolean(KEY_SIGNED_IN, false))
    val isSignedIn: StateFlow<Boolean> = _isSignedIn.asStateFlow()

    private fun buildAuthRequest(): AuthorizationRequest {
        return AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_SCOPE)))
            .build()
    }

    suspend fun requestInteractiveAuthorization(): AuthFlowResult = withContext(Dispatchers.IO) {
        try {
            val result = authClient.authorize(buildAuthRequest()).await()
            if (result.hasResolution()) {
                val pendingIntent = result.pendingIntent
                if (pendingIntent != null) {
                    return@withContext AuthFlowResult.NeedsUserConsent(pendingIntent)
                }
                return@withContext AuthFlowResult.Error("無法開啟 Google 授權視窗")
            }
            val token = result.accessToken
            if (token.isNullOrBlank()) {
                return@withContext AuthFlowResult.Error("未取得 Google Access Token")
            }
            val info = refreshAccountInfoInternal(token)
            markSignedIn(true, token)
            AuthFlowResult.Authorized(token, info)
        } catch (e: Exception) {
            AuthFlowResult.Error(formatAuthError(e))
        }
    }

    suspend fun handleConsentIntent(data: Intent?): AuthFlowResult = withContext(Dispatchers.IO) {
        try {
            if (data == null) {
                return@withContext AuthFlowResult.Error("使用者取消了 Google 授權")
            }
            val result = authClient.getAuthorizationResultFromIntent(data)
            val token = result.accessToken
            if (token.isNullOrBlank()) {
                return@withContext AuthFlowResult.Error("授權完成但未取得 Access Token")
            }
            if (!result.grantedScopes.contains(DRIVE_SCOPE)) {
                return@withContext AuthFlowResult.Error("尚未勾選 Google 雲端硬碟完整存取權限，請重新登入並勾選權限核取方塊")
            }
            val info = refreshAccountInfoInternal(token)
            markSignedIn(true, token)
            AuthFlowResult.Authorized(token, info)
        } catch (e: Exception) {
            AuthFlowResult.Error(formatAuthError(e))
        }
    }

    /**
     * Silently acquires a valid access token for background syncs.
     * Throws [NeedsReauthException] if the user revoked access or hasn't signed in.
     */
    suspend fun getAccessTokenSilently(): String = withContext(Dispatchers.IO) {
        if (!_isSignedIn.value) {
            throw NeedsReauthException("尚未登入 Google 帳號")
        }
        val result = authClient.authorize(buildAuthRequest()).await()
        if (result.hasResolution()) {
            throw NeedsReauthException("Google 授權已過期，請開啟 App 重新登入")
        }
        val token = result.accessToken
        if (token.isNullOrBlank()) {
            throw NeedsReauthException("無法取得 Google Access Token，請重新登入")
        }
        prefs.edit().putString(KEY_LAST_TOKEN, token).apply()
        token
    }

    suspend fun refreshAccountInfo(): DriveAccountInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val token = getAccessTokenSilently()
            refreshAccountInfoInternal(token)
        }.getOrNull()
    }

    private fun refreshAccountInfoInternal(token: String): DriveAccountInfo? {
        val info = runCatching { driveClient.getAbout(token) }.getOrNull()
        if (info != null) {
            prefs.edit()
                .putString(KEY_EMAIL, info.email)
                .putString(KEY_DISPLAY_NAME, info.displayName)
                .putLong(KEY_USED_BYTES, info.usedBytes)
                .putLong(KEY_LIMIT_BYTES, info.limitBytes)
                .apply()
            _accountInfo.value = info
        }
        return info
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val lastToken = prefs.getString(KEY_LAST_TOKEN, null)
        if (!lastToken.isNullOrBlank()) {
            runCatching {
                val client = OkHttpClient()
                val req = Request.Builder()
                    .url("https://oauth2.googleapis.com/revoke")
                    .post(FormBody.Builder().add("token", lastToken).build())
                    .build()
                client.newCall(req).execute().close()
            }
        }
        prefs.edit().clear().apply()
        _isSignedIn.value = false
        _accountInfo.value = null
    }

    private fun markSignedIn(signedIn: Boolean, token: String?) {
        prefs.edit()
            .putBoolean(KEY_SIGNED_IN, signedIn)
            .apply {
                if (token != null) putString(KEY_LAST_TOKEN, token)
            }
            .apply()
        _isSignedIn.value = signedIn
    }

    private fun loadCachedAccount(): DriveAccountInfo? {
        val email = prefs.getString(KEY_EMAIL, null) ?: return null
        return DriveAccountInfo(
            email = email,
            displayName = prefs.getString(KEY_DISPLAY_NAME, email) ?: email,
            usedBytes = prefs.getLong(KEY_USED_BYTES, 0L),
            limitBytes = prefs.getLong(KEY_LIMIT_BYTES, 0L)
        )
    }

    private fun formatAuthError(e: Exception): String {
        val raw = e.localizedMessage ?: e.javaClass.simpleName
        return if (raw.contains("10:") || raw.contains("DEVELOPER_ERROR", ignoreCase = true) || raw.contains("28444")) {
            "Google OAuth 設定尚未完成（DEVELOPER_ERROR）：請確認 Google Cloud Console 的 Android OAuth 用戶端設定與 Google Drive API 狀態。"
        } else {
            "Google 登入失敗：$raw"
        }
    }

    class NeedsReauthException(message: String) : Exception(message)

    companion object {
        const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive"
        private const val PREFS_NAME = "drivesync_auth"
        private const val KEY_SIGNED_IN = "signed_in"
        private const val KEY_LAST_TOKEN = "last_token"
        private const val KEY_EMAIL = "email"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_USED_BYTES = "used_bytes"
        private const val KEY_LIMIT_BYTES = "limit_bytes"
    }
}
