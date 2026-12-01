package com.aicarcompanion.app.handsfree.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Hands-free asks only for the owner-approved Contacts, Phone and SMS permissions (2026-12-01), each
 * requested at first use. Anything beyond them (reading SMS or the call log, writing contacts, a
 * foreground service) stays banned. Reads the manifest source so a regression fails the build.
 */
class ManifestPolicyTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()
    private val permissions = Regex("<uses-permission[^>]*android:name=\"([^\"]+)\"").findAll(manifest).map { it.groupValues[1] }.toList()

    @Test fun `reading SMS or the call log, writing contacts and foreground services stay banned`() {
        val banned = listOf(
            "READ_SMS", "RECEIVE_SMS", "RECEIVE_MMS", "WRITE_CONTACTS",
            "READ_PHONE_NUMBERS", "READ_CALL_LOG", "WRITE_CALL_LOG", "FOREGROUND_SERVICE",
            "MANAGE_OWN_CALLS", "BIND_INCALL_SERVICE",
        )
        banned.forEach { word -> assertTrue("$word is declared", permissions.none { it.contains(word) }) }
    }

    @Test fun `the permission list is exactly the audited one`() {
        assertEquals(
            setOf(
                "INTERNET", "ACCESS_NETWORK_STATE", "RECORD_AUDIO", "BLUETOOTH", "BLUETOOTH_CONNECT", "BLUETOOTH_SCAN",
                "BLUETOOTH_ADMIN", "ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION", "CAMERA",
                // Hands-free, owner approved 2026-12-01; requested at first use only.
                "READ_CONTACTS", "CALL_PHONE", "ANSWER_PHONE_CALLS", "READ_PHONE_STATE", "SEND_SMS",
            ),
            permissions.map { it.substringAfterLast('.') }.toSet(),
        )
    }

    @Test fun `the notification listener is protected by the system permission`() {
        val service = Regex("<service[^>]*PenelopeNotificationListener[^>]*>", RegexOption.DOT_MATCHES_ALL).find(manifest)!!.value
        assertTrue(service.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))
        assertTrue(manifest.contains("android.service.notification.NotificationListenerService"))
    }

    @Test fun `telephony is optional so tablets can still install`() {
        assertTrue(Regex("<uses-feature[^>]*android.hardware.telephony\"[^>]*android:required=\"false\"").containsMatchIn(manifest))
    }

    @Test fun `no service runs in the foreground`() {
        assertFalse(manifest.contains("foregroundServiceType"))
    }
}
