package com.aicarcompanion.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aicarcompanion.app.handsfree.android.PermissionRequestBridge
import com.aicarcompanion.app.ui.CarCompanionApp
import com.aicarcompanion.app.ui.theme.CarCompanionTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** A hands-free permission request waiting for the user: first the rationale, then the system prompt. */
    private var rationale by mutableStateOf<PermissionRequestBridge.Request?>(null)
    private var asking: PermissionRequestBridge.Request? = null

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        asking?.result?.complete(results.isNotEmpty() && results.values.all { it })
        asking = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as CarCompanionApplication).container
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> container.onAppForegrounded()
                Lifecycle.Event.ON_STOP -> container.onAppBackgrounded()
                else -> Unit
            }
        })
        // Only while visible: hands-free permission requests are never made out of sight.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.permissionBridge.requests.collect { rationale = it }
            }
        }
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            CarCompanionTheme(themeMode = settings.themeMode, reduceMotion = settings.reduceMotion, colorStyle = settings.colorStyle) {
                CarCompanionApp()
                rationale?.let { request ->
                    AlertDialog(
                        onDismissRequest = { decline(request) },
                        title = { Text("Allow this?") },
                        text = { Text(request.rationale) },
                        confirmButton = {
                            TextButton(onClick = {
                                rationale = null
                                asking = request
                                permissionLauncher.launch(request.permissions.toTypedArray())
                            }) { Text("Continue") }
                        },
                        dismissButton = { TextButton(onClick = { decline(request) }) { Text("Not now") } },
                    )
                }
            }
        }
    }

    private fun decline(request: PermissionRequestBridge.Request) {
        rationale = null
        request.result.complete(false)
    }
}
