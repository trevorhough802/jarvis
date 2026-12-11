package app.jarvis.assistant.brain

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import app.jarvis.assistant.Prefs

/** Calls, texts, contacts, maps and connectivity: the phone-level actions the brain's tools use. */
class Phone(private val context: Context) {
    data class Contact(val name: String, val number: String, val score: Double)

    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    /** True when there is a working internet connection (not just Wi-Fi without internet). */
    fun online(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Best contact for a spoken name ("mom", "John Smith"). Null if contacts can't be read or nothing is close. */
    fun findContact(spoken: String): Contact? {
        if (!granted(Manifest.permission.READ_CONTACTS)) return null
        val name = spoken.trim().removePrefix("my ").trim()
        val proj = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
        )
        var best: Contact? = null
        var bestRank = -1.0
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val n = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                val score = maxOf(Parsers.similarity(n, name), firstNameScore(n, name))
                // Prefer the primary number, then mobile, among equally good name matches.
                val bonus = (if (c.getInt(3) == 1) 0.002 else 0.0) +
                    (if (c.getInt(2) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE) 0.001 else 0.0)
                if (score + bonus > bestRank) { bestRank = score + bonus; best = Contact(n, num, score) }
            }
        }
        return best?.takeIf { it.score >= 0.6 }
    }

    private fun firstNameScore(contact: String, spoken: String): Double {
        val first = contact.split(' ').firstOrNull() ?: return 0.0
        return Parsers.similarity(first, spoken) * 0.95
    }

    private fun digits(s: String) = s.filter { it.isDigit() || it == '+' }

    /** Numbers Jarvis has already called or texted for Trevor; anyone else counts as "someone new". */
    fun isKnown(number: String) = digits(number).takeLast(10) in Prefs.getString(context, "known_numbers").split(',')
    fun remember(number: String) {
        val set = Prefs.getString(context, "known_numbers").split(',').filter { it.isNotBlank() }.toMutableSet()
        set += digits(number).takeLast(10)
        Prefs.putString(context, "known_numbers", set.joinToString(","))
    }

    @SuppressLint("MissingPermission")
    fun placeCall(number: String) {
        val uri = Uri.fromParts("tel", number, null)
        if (granted(Manifest.permission.CALL_PHONE)) {
            launch(Intent(Intent.ACTION_CALL, uri))
            remember(number)
        } else {
            launch(Intent(Intent.ACTION_DIAL, uri))
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun hangUp(): Boolean {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) return false
        return context.getSystemService(TelecomManager::class.java).endCall()
    }

    @SuppressLint("MissingPermission")
    fun answer(): Boolean {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) return false
        context.getSystemService(TelecomManager::class.java).acceptRingingCall()
        return true
    }

    @SuppressLint("MissingPermission")
    fun inCall(): Boolean = granted(Manifest.permission.READ_PHONE_STATE) &&
        context.getSystemService(TelecomManager::class.java).isInCall

    fun sendText(number: String, message: String) {
        val sms = context.getSystemService(SmsManager::class.java)
        val parts = sms.divideMessage(message)
        if (parts.size > 1) sms.sendMultipartTextMessage(number, null, parts, null, null)
        else sms.sendTextMessage(number, null, message, null, null)
        remember(number)
    }

    /** Opens Google Maps (falls back to any map app, then the web) at a place or a search like "food in Beijing". */
    fun showMap(query: String, directions: Boolean) {
        val q = Uri.encode(query)
        val uri = Uri.parse(if (directions) "google.navigation:q=$q" else "geo:0,0?q=$q")
        val maps = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
        try { launch(maps); return } catch (_: Exception) {}
        try { launch(Intent(Intent.ACTION_VIEW, uri)); return } catch (_: Exception) {}
        val web = if (directions) "https://www.google.com/maps/dir/?api=1&destination=$q" else "https://www.google.com/maps/search/?api=1&query=$q"
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(web)))
    }

    fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
