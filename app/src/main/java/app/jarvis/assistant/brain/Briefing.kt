package app.jarvis.assistant.brain

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.os.BatteryManager
import android.provider.CallLog
import android.provider.CalendarContract
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The "good morning" briefing: weather, what's left on today's calendar, battery, missed calls and the next alarm,
 * in one short spoken reply. [compose] only builds the words (unit tested); [Reader] gathers the facts on the phone.
 * Anything Jarvis can't read (no permission, no location, offline) is simply left out.
 */
object Briefing {
    /** [end] is when a timed event finishes; it defaults to [begin] when unknown. */
    data class Event(val title: String, val begin: Long, val allDay: Boolean, val end: Long = begin)
    data class Missed(val name: String?, val number: String)

    /** Everything that goes into one briefing. A null list means Jarvis isn't allowed to read it yet. */
    data class Facts(
        val now: Long,
        val weather: String?,
        val events: List<Event>?,
        val battery: Int,
        val charging: Boolean,
        val missed: List<Missed>?,
        val nextAlarm: Long?,
        val tz: TimeZone = TimeZone.getDefault(),
    )

    fun compose(f: Facts): String {
        val parts = mutableListOf(greeting(f))
        f.weather?.let { parts += it }
        f.events?.let { parts += calendar(it, f.tz, f.now) }
        // BatteryManager answers Int.MIN_VALUE (or 0) when it can't read the level: say nothing rather than a nonsense number.
        if (f.battery in 1..100) parts += "Battery is at ${f.battery} percent" + (if (f.charging) " and charging." else ".")
        f.missed?.let { parts += missed(it) }
        f.nextAlarm?.takeIf { it > f.now && it - f.now <= 12 * HOUR }?.let { parts += "Your next alarm is at ${clock(it, f.tz)}." }
        val blocked = listOfNotNull(if (f.events == null) "your calendar" else null, if (f.missed == null) "missed calls" else null)
        if (blocked.isNotEmpty()) parts += "To hear ${blocked.joinToString(" and ")} as well, allow them in the Jarvis app."
        return parts.joinToString(" ")
    }

    private fun greeting(f: Facts): String = when (Calendar.getInstance(f.tz).apply { timeInMillis = f.now }.get(Calendar.HOUR_OF_DAY)) {
        in 0..4 -> "You're up early, sir."
        in 5..11 -> "Good morning, sir."
        in 12..16 -> "Good afternoon, sir. Here's where things stand."
        else -> "Good evening, sir. Here's where things stand."
    }

    /** Spoken weather line from Open-Meteo values: "It's 34 degrees and clear, high of 48." */
    fun weatherLine(now: Long, sky: String, high: Long, rainChance: Int): String =
        "It's $now degrees and $sky, high of $high" + (if (rainChance >= 30) ", with a $rainChance percent chance of rain." else ".")

    internal fun calendar(events: List<Event>, tz: TimeZone, now: Long = 0L): String {
        if (events.isEmpty()) return "Your calendar is clear for the rest of today."
        // The same event often shows up twice on Samsung phones (Google and Samsung calendars, or an invite in two
        // accounts). Say it once.
        val sorted = events.distinctBy { Triple(it.title.lowercase(Locale.US), it.allDay, it.begin) }
            .sortedWith(compareBy({ !it.allDay }, { it.begin }))
        val said = sorted.take(3).map { e ->
            when {
                e.allDay -> "${e.title} all day"
                e.begin <= now && e.end > now -> "${e.title}, which is on now until ${clock(e.end, tz)}"
                else -> "${e.title} at ${clock(e.begin, tz)}"
            }
        }
        val more = sorted.size - said.size
        val list = when {
            more > 0 -> said.joinToString(", ") + ", and $more more"
            said.size == 1 -> said[0]
            else -> said.dropLast(1).joinToString(", ") + " and " + said.last()
        }
        return "Today you have $list."
    }

    internal fun missed(calls: List<Missed>): String {
        if (calls.isEmpty()) return "No missed calls."
        val byWho = linkedMapOf<String, Int>()
        for (c in calls) {
            val who = c.name?.takeIf { it.isNotBlank() }
                ?: c.number.filter { it.isDigit() }.takeLast(4).takeIf { it.length == 4 }?.let { "a number ending in ${it.toCharArray().joinToString(" ")}" }
                ?: "a private number"
            byWho[who] = (byWho[who] ?: 0) + 1
        }
        if (calls.size == 1) return "You missed one call from ${byWho.keys.first()}."
        if (byWho.size == 1) return "You missed ${calls.size} calls from ${byWho.keys.first()}."
        val each = byWho.entries.take(3).map { (who, n) -> "${count(n)} from $who" }
        val rest = byWho.size - each.size
        val list = if (rest > 0) each.joinToString(", ") + ", and others" else each.dropLast(1).joinToString(", ") + " and " + each.last()
        return "You missed ${calls.size} calls: $list."
    }

    private fun count(n: Int) = if (n == 1) "one" else n.toString()

    /** "10 AM", "2:30 PM". */
    internal fun clock(at: Long, tz: TimeZone): String {
        val c = Calendar.getInstance(tz).apply { timeInMillis = at }
        val fmt = if (c.get(Calendar.MINUTE) == 0) "h a" else "h:mm a"
        return SimpleDateFormat(fmt, Locale.US).apply { timeZone = tz }.format(Date(at))
    }

    private const val HOUR = 60 * 60 * 1000L

    /** Reads the phone. Each part returns null when its permission is missing, so the briefing just skips it. */
    class Reader(private val context: Context, private val phone: Phone) {
        fun battery(): Pair<Int, Boolean> {
            val bm = context.getSystemService(BatteryManager::class.java)
            return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) to bm.isCharging
        }

        fun nextAlarm(): Long? = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime

        /** Events that haven't ended yet today, from calendars that are switched on, skipping ones Trevor declined. */
        @SuppressLint("MissingPermission")
        fun todaysEvents(now: Long = System.currentTimeMillis()): List<Event>? {
            if (!phone.granted(Manifest.permission.READ_CALENDAR)) return null
            val local = Calendar.getInstance().apply { timeInMillis = now }
            val dayStart = (local.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val dayEnd = dayStart + 24 * HOUR
            // All-day events are stored as midnight UTC, so look a day either side and keep the one dated today.
            val today = Triple(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
            val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            val proj = arrayOf(
                CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.VISIBLE,
                CalendarContract.Instances.STATUS,
            )
            val out = mutableListOf<Event>()
            CalendarContract.Instances.query(context.contentResolver, proj, dayStart - 24 * HOUR, dayEnd + 24 * HOUR)?.use { c ->
                while (c.moveToNext()) {
                    val title = c.getString(0)?.trim().orEmpty().ifBlank { "an event" }
                    val begin = c.getLong(1); val end = c.getLong(2); val allDay = c.getInt(3) == 1
                    if (c.getInt(5) == 0 || c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    // Cancelled meetings stay in the calendar (crossed out); don't read them as if they're still on.
                    if (!c.isNull(6) && c.getInt(6) == CalendarContract.Events.STATUS_CANCELED) continue
                    if (allDay) {
                        utc.timeInMillis = begin
                        val d = Triple(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH))
                        utc.timeInMillis = end - 1
                        val last = Triple(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH))
                        if (compareDays(d, today) <= 0 && compareDays(last, today) >= 0) out += Event(title, begin, true)
                    } else if (end > now && begin < dayEnd) {
                        out += Event(title, begin, false, end)
                    }
                }
            }
            return out
        }

        private fun compareDays(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>) =
            compareValuesBy(a, b, { it.first }, { it.second }, { it.third })

        /** Missed calls from the last day that haven't been looked at yet. */
        @SuppressLint("MissingPermission")
        fun missedCalls(now: Long = System.currentTimeMillis()): List<Missed>? {
            if (!phone.granted(Manifest.permission.READ_CALL_LOG)) return null
            val out = mutableListOf<Missed>()
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.NEW} = 1 AND ${CallLog.Calls.DATE} > ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString(), (now - 24 * HOUR).toString()),
                "${CallLog.Calls.DATE} ASC",
            )?.use { c -> while (c.moveToNext()) out += Missed(c.getString(0), c.getString(1).orEmpty()) }
            return out
        }
    }
}
