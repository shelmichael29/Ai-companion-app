package com.aicarcompanion.app.handsfree.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.aicarcompanion.app.handsfree.HandsFreePermission
import com.aicarcompanion.app.handsfree.HandsFreePermissions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Carries a permission request from the hands-free code to the visible activity, which shows the
 * rationale and the system prompt. With no activity listening (the app is in the background) the
 * request fails at once: Penelope never asks for permissions out of sight.
 */
class PermissionRequestBridge(private val timeoutMillis: Long = TIMEOUT_MILLIS) {
    class Request(val permissions: List<String>, val rationale: String) {
        val result = CompletableDeferred<Boolean>()
    }

    private val _requests = MutableSharedFlow<Request>(extraBufferCapacity = 1)
    val requests: SharedFlow<Request> = _requests
    private val mutex = Mutex()

    /** True if the user granted every permission. */
    suspend fun request(permissions: List<String>, rationale: String): Boolean = mutex.withLock {
        if (_requests.subscriptionCount.value == 0) return false
        val request = Request(permissions, rationale)
        if (!_requests.tryEmit(request)) return false
        withTimeoutOrNull(timeoutMillis) { request.result.await() } ?: false.also { request.result.complete(false) }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 120_000L
    }
}

/** Runtime permissions for the hands-free features, asked for only when a feature is first used. */
class AndroidHandsFreePermissions(
    private val context: Context,
    private val bridge: PermissionRequestBridge,
    private val assistantName: () -> String = { com.aicarcompanion.app.assistant.persona.AssistantProfiles.default.name },
    private val onGranted: (HandsFreePermission) -> Unit = {},
) : HandsFreePermissions {
    private val _blocked = MutableStateFlow<HandsFreePermission?>(null)
    override val blocked: StateFlow<HandsFreePermission?> = _blocked.asStateFlow()

    override fun isGranted(permission: HandsFreePermission) =
        manifestPermissions(permission).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override suspend fun request(permission: HandsFreePermission): Boolean {
        if (isGranted(permission)) return true
        bridge.request(manifestPermissions(permission), permission.rationale(assistantName()))
        val ok = isGranted(permission)
        _blocked.value = if (ok) null else permission
        if (ok) onGranted(permission)
        return ok
    }

    override fun refresh() {
        _blocked.value?.let { if (isGranted(it)) _blocked.value = null }
    }

    companion object {
        fun manifestPermissions(permission: HandsFreePermission): List<String> = when (permission) {
            HandsFreePermission.CONTACTS -> listOf(Manifest.permission.READ_CONTACTS)
            HandsFreePermission.CALL_PHONE -> listOf(Manifest.permission.CALL_PHONE)
            HandsFreePermission.CALL_CONTROL -> listOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE)
            HandsFreePermission.SEND_SMS -> listOf(Manifest.permission.SEND_SMS)
        }
    }
}
