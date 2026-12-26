package dev.droiddive.android.evals

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.WRITE_CONTACTS
import android.app.AlarmManager
import android.app.UiAutomation
import android.content.ContentProviderOperation
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import androidx.test.platform.app.InstrumentationRegistry
import dev.droiddive.android.device.PhoneRule
import java.util.Calendar

/** Starts [app] as if it had just been installed, but without its question about notifications. */
private fun startAfresh(phone: PhoneRule, app: String) {
    phone.shell("pm clear $app")
    phone.shell("pm grant $app android.permission.POST_NOTIFICATIONS")
}

object ContactApp : RealApp {
    private const val NAME = "Nikola Dimov"
    private const val NUMBER = "0888123456"

    override fun prepare(phone: PhoneRule) {
        withContacts { phone.context.contentResolver.delete(ContactsContract.RawContacts.CONTENT_URI, null, null) }
        startAfresh(phone, "com.android.contacts")
    }

    override fun problem(phone: PhoneRule): String? {
        val contacts =
            withContacts {
                phone.context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)!!.use {
                    buildList { while (it.moveToNext()) add(it.getString(0).orEmpty() to it.getString(1).orEmpty().filter(Char::isDigit)) }
                }
            }
        return if (contacts == listOf(NAME to NUMBER)) null else "wrong contacts"
    }

    override fun solve(phone: PhoneRule) {
        fun data(type: String, column: String, value: String) =
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, type)
                .withValue(column, value)
                .build()
        val contact =
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .build()
        withContacts {
            phone.context.contentResolver.applyBatch(
                ContactsContract.AUTHORITY,
                arrayListOf(
                    contact,
                    data(StructuredName.CONTENT_ITEM_TYPE, StructuredName.DISPLAY_NAME, NAME),
                    data(Phone.CONTENT_ITEM_TYPE, Phone.NUMBER, NUMBER),
                ),
            )
        }
    }

    /** The app itself may not read contacts, and must not for these tests. */
    private fun <T> withContacts(action: () -> T): T {
        val shell = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        shell.adoptShellPermissionIdentity(READ_CONTACTS, WRITE_CONTACTS)
        try {
            return action()
        } finally {
            shell.dropShellPermissionIdentity()
        }
    }
}

object ClockApp : RealApp {
    override fun prepare(phone: PhoneRule) = startAfresh(phone, "com.android.deskclock")

    override fun problem(phone: PhoneRule): String? {
        val next = phone.context.getSystemService(AlarmManager::class.java).nextAlarmClock ?: return "no alarm"
        val time = Calendar.getInstance().apply { timeInMillis = next.triggerTime }
        return if (time[Calendar.HOUR_OF_DAY] == 6 && time[Calendar.MINUTE] == 45) null else "wrong alarm time"
    }

    override fun solve(phone: PhoneRule) {
        phone.shell(
            "am start -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR 6 " +
                "--ei android.intent.extra.alarm.MINUTES 45 --ez android.intent.extra.alarm.SKIP_UI true",
        )
        phone.waitUntil("the alarm is set") { problem(phone) == null }
    }
}
