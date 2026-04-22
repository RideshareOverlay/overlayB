package com.boltoverlay.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

/**
 * Tracks accepted rides and earnings.
 * Data persisted in SharedPreferences as JSON.
 */
object EarningsTracker {

    private const val PREFS = "earnings_prefs"
    private const val KEY_RIDES = "rides"

    data class Ride(
        val timestamp: Long,
        val fare: Double,
        val km: Double,
        val minutes: Int,
        val pickup: String,
        val dropoff: String
    )

    /**
     * Anonymizes an address by removing the street number.
     * "Calea Victoriei 26, București" → "Calea Victoriei, București"
     * "Strada Florilor 12A" → "Strada Florilor"
     * "Auchan Pallady" → "Auchan Pallady" (landmarks unchanged)
     */
    private fun anonymize(address: String): String {
        // Remove street number — pattern: word(s) followed by number (with optional letter)
        // at the end or before a comma
        return address
            .replace(Regex("\\s+\\d+[A-Za-z]?(?=\\s*,|\\s*$)"), "")
            .trim()
            .trimEnd(',')
            .trim()
    }

    fun saveRide(context: Context, fare: Double, km: Double, minutes: Int, pickup: String, dropoff: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_RIDES, "[]")
        val arr = JSONArray(existing)
        val obj = JSONObject().apply {
            put("ts",      System.currentTimeMillis())
            put("fare",    fare)
            put("km",      km)
            put("minutes", minutes)
            put("pickup",  anonymize(pickup))
            put("dropoff", anonymize(dropoff))
        }
        arr.put(obj)
        prefs.edit().putString(KEY_RIDES, arr.toString()).apply()
    }

    fun getTodayRides(context: Context): List<Ride> {
        return getAllRides(context).filter { isToday(it.timestamp) }
    }

    fun getThisWeekRides(context: Context): List<Ride> {
        return getAllRides(context).filter { isThisWeek(it.timestamp) }
    }

    fun getAllRides(context: Context): List<Ride> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RIDES, "[]"))
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            Ride(
                timestamp = obj.getLong("ts"),
                fare      = obj.getDouble("fare"),
                km        = obj.getDouble("km"),
                minutes   = obj.getInt("minutes"),
                pickup    = obj.optString("pickup", ""),
                dropoff   = obj.optString("dropoff", "")
            )
        }.sortedByDescending { it.timestamp }
    }

    fun deleteRide(context: Context, timestamp: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RIDES, "[]"))
        val newArr = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            if (obj.getLong("ts") != timestamp) newArr.put(obj)
        }
        prefs.edit().putString(KEY_RIDES, newArr.toString()).apply()
    }

    fun clearAll(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_RIDES, "[]").apply()
    }

    data class Summary(val totalFare: Double, val totalKm: Double, val totalMinutes: Int)

    fun summary(rides: List<Ride>): Summary {
        return Summary(
            totalFare    = rides.sumOf { it.fare },
            totalKm      = rides.sumOf { it.km },
            totalMinutes = rides.sumOf { it.minutes }
        )
    }

    private fun isToday(ts: Long): Boolean {
        val cal = Calendar.getInstance()
        val today = Calendar.getInstance().apply { timeInMillis = ts }
        return cal.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) &&
                cal.get(Calendar.YEAR) == today.get(Calendar.YEAR)
    }

    private fun isThisWeek(ts: Long): Boolean {
        val now  = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = ts }
        return now.get(Calendar.WEEK_OF_YEAR) == then.get(Calendar.WEEK_OF_YEAR) &&
                now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    }

    fun formatTime(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) "${h}h ${m}min" else "${m}min"
    }
}