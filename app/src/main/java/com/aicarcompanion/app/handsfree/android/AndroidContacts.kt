package com.aicarcompanion.app.handsfree.android

import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import com.aicarcompanion.app.handsfree.Contact
import com.aicarcompanion.app.handsfree.ContactNumber
import com.aicarcompanion.app.handsfree.ContactsProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads display names and phone numbers when asked (needs READ_CONTACTS). Nothing is cached,
 * logged or sent anywhere; the list lives only for the one lookup. Without permission it is empty.
 */
class AndroidContactsProvider(
    private val context: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ContactsProvider {
    override suspend fun all(): List<Contact> = withContext(dispatcher) {
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return@withContext emptyList()
        }
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val columns = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
        )
        val names = LinkedHashMap<Long, String>()
        val numbers = LinkedHashMap<Long, MutableList<ContactNumber>>()
        try {
            context.contentResolver.query(phone, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val number = c.getString(2).orEmpty()
                    val name = c.getString(1) ?: continue
                    if (number.isBlank()) continue
                    val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(context.resources, c.getInt(3), c.getString(4)).toString()
                    names.putIfAbsent(id, name)
                    numbers.getOrPut(id) { mutableListOf() } += ContactNumber(label, number)
                }
            }
        } catch (_: SecurityException) {
            return@withContext emptyList()
        }
        names.map { (id, name) -> Contact(name, numbers[id].orEmpty()) }
    }
}
