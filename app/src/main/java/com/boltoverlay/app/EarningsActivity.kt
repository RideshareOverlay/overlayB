package com.boltoverlay.app

import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import java.text.SimpleDateFormat
import java.util.*

class EarningsActivity : AppCompatActivity() {

    private var currentTab = "today"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_earnings)

        val btnToday = findViewById<Button>(R.id.btnToday)
        val btnWeek  = findViewById<Button>(R.id.btnWeek)
        val btnAll   = findViewById<Button>(R.id.btnAll)
        val btnClear = findViewById<Button>(R.id.btnClear)

        btnToday.setOnClickListener { currentTab = "today"; updateTabs(); loadData() }
        btnWeek.setOnClickListener  { currentTab = "week";  updateTabs(); loadData() }
        btnAll.setOnClickListener   { currentTab = "all";   updateTabs(); loadData() }

        btnClear.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Șterge datele")
                .setMessage("Ești sigur că vrei să ștergi toate cursele înregistrate?")
                .setPositiveButton("Șterge") { _, _ ->
                    EarningsTracker.clearAll(this)
                    loadData()
                }
                .setNegativeButton("Anulează", null)
                .show()
        }

        loadData()
    }

    private fun updateTabs() {
        val btnToday = findViewById<Button>(R.id.btnToday)
        val btnWeek  = findViewById<Button>(R.id.btnWeek)
        val btnAll   = findViewById<Button>(R.id.btnAll)
        val active   = 0xFF34D186.toInt()
        val inactive = 0xFF1F2535.toInt()
        val activeText   = 0xFF0F1117.toInt()
        val inactiveText = 0xFFFFFFFF.toInt()

        btnToday.backgroundTintList = android.content.res.ColorStateList.valueOf(if (currentTab == "today") active else inactive)
        btnWeek.backgroundTintList  = android.content.res.ColorStateList.valueOf(if (currentTab == "week")  active else inactive)
        btnAll.backgroundTintList   = android.content.res.ColorStateList.valueOf(if (currentTab == "all")   active else inactive)
        btnToday.setTextColor(if (currentTab == "today") activeText else inactiveText)
        btnWeek.setTextColor(if (currentTab == "week")   activeText else inactiveText)
        btnAll.setTextColor(if (currentTab == "all")     activeText else inactiveText)
    }

    private fun loadData() {
        val rides = when (currentTab) {
            "today" -> EarningsTracker.getTodayRides(this)
            "week"  -> EarningsTracker.getThisWeekRides(this)
            else    -> EarningsTracker.getAllRides(this)
        }

        val summary    = EarningsTracker.summary(rides)
        val totalFare  = summary.totalFare
        val totalKm    = summary.totalKm
        val totalMin   = summary.totalMinutes
        val avgKm  = if (totalKm > 0) totalFare / totalKm else 0.0
        val avgMin = if (totalMin > 0) totalFare / totalMin else 0.0

        findViewById<TextView>(R.id.tvTotalFare).text  = String.format("%.2f lei", totalFare)
        findViewById<TextView>(R.id.tvTotalRides).text = "${rides.size}"
        findViewById<TextView>(R.id.tvTotalKm).text    = String.format("%.1f km", totalKm)
        findViewById<TextView>(R.id.tvTotalTime).text  = EarningsTracker.formatTime(totalMin)
        findViewById<TextView>(R.id.tvAvgKm).text      = if (rides.isNotEmpty()) String.format("%.2f", avgKm) else "—"
        findViewById<TextView>(R.id.tvAvgMin).text     = if (rides.isNotEmpty()) String.format("%.2f", avgMin) else "—"

        // Build ride list
        val container = findViewById<LinearLayout>(R.id.llRidesList)
        container.removeAllViews()

        if (rides.isEmpty()) {
            val tv = TextView(this).apply {
                text = "Nu există curse înregistrate"
                setTextColor(0xFF8A95A8.toInt())
                textSize = 14f
                setPadding(0, 16, 0, 16)
            }
            container.addView(tv)
            return
        }

        val sdf = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        rides.forEach { ride ->
            val card = LayoutInflater.from(this).inflate(R.layout.item_ride, container, false)
            card.findViewById<TextView>(R.id.tvRideTime).text    = sdf.format(Date(ride.timestamp))
            card.findViewById<TextView>(R.id.tvRideFare).text    = String.format("%.2f lei", ride.fare)
            card.findViewById<TextView>(R.id.tvRideKm).text      = String.format("%.1f km • %s", ride.km, EarningsTracker.formatTime(ride.minutes))
            card.findViewById<TextView>(R.id.tvRideRoute).text   = "${ride.pickup} → ${ride.dropoff}"
            val ratio = if (ride.km > 0) ride.fare / ride.km else 0.0
            val ratioView = card.findViewById<TextView>(R.id.tvRideRatio)
            ratioView.text = String.format("%.2f lei/km", ratio)
            ratioView.setTextColor(when {
                ratio >= 4.5 -> 0xFF34D186.toInt()
                ratio >= 3.0 -> 0xFFF0A500.toInt()
                else         -> 0xFFE84040.toInt()
            })

            // Long press to delete this specific ride
            card.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Șterge cursa")
                    .setMessage("Vrei să ștergi această cursă din istoric?")
                    .setPositiveButton("Șterge") { _, _ ->
                        EarningsTracker.deleteRide(this, ride.timestamp)
                        loadData()
                    }
                    .setNegativeButton("Anulează", null)
                    .show()
                true
            }
            container.addView(card)
        }
    }
}