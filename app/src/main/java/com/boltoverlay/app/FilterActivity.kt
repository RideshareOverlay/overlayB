package com.boltoverlay.app

import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class FilterActivity : AppCompatActivity() {

    companion object {
        const val PREFS_FILTERS = "filter_prefs"
        const val KEY_TIME_ENABLED   = "time_enabled"
        const val KEY_KM_ENABLED     = "km_enabled"
        const val KEY_LEI_KM_ENABLED = "lei_km_enabled"
        const val KEY_LEI_MIN_ENABLED = "lei_min_enabled"
        const val KEY_MAX_TIME   = "max_time"
        const val KEY_MAX_KM     = "max_km"
        const val KEY_MIN_LEI_KM = "min_lei_km"
        const val KEY_MIN_LEI_MIN = "min_lei_min"

        fun passesFilters(
            context: Context,
            totalMinutes: Int,
            totalKm: Double,
            leiPerKm: Double,
            leiPerMin: Double
        ): Boolean {
            val prefs = context.getSharedPreferences(PREFS_FILTERS, Context.MODE_PRIVATE)

            val timeEnabled   = prefs.getBoolean(KEY_TIME_ENABLED, false)
            val kmEnabled     = prefs.getBoolean(KEY_KM_ENABLED, false)
            val leiKmEnabled  = prefs.getBoolean(KEY_LEI_KM_ENABLED, false)
            val leiMinEnabled = prefs.getBoolean(KEY_LEI_MIN_ENABLED, false)

            // If no filters are enabled, never show green outline
            if (!timeEnabled && !kmEnabled && !leiKmEnabled && !leiMinEnabled) return false

            val maxTime   = prefs.getFloat(KEY_MAX_TIME, 20f).toInt()
            val maxKm     = prefs.getFloat(KEY_MAX_KM, 10f).toDouble()
            val minLeiKm  = prefs.getFloat(KEY_MIN_LEI_KM, 4f).toDouble()
            val minLeiMin = prefs.getFloat(KEY_MIN_LEI_MIN, 0.4f).toDouble()

            // ALL enabled filters must match (AND logic)
            if (timeEnabled   && totalMinutes > maxTime)   return false
            if (kmEnabled     && totalKm > maxKm)          return false
            if (leiKmEnabled  && leiPerKm < minLeiKm)      return false
            if (leiMinEnabled && leiPerMin < minLeiMin)    return false

            return true
        }

        fun hasAnyFilterEnabled(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_FILTERS, Context.MODE_PRIVATE)
            return prefs.getBoolean(KEY_TIME_ENABLED, false) ||
                    prefs.getBoolean(KEY_KM_ENABLED, false) ||
                    prefs.getBoolean(KEY_LEI_KM_ENABLED, false) ||
                    prefs.getBoolean(KEY_LEI_MIN_ENABLED, false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_filter)

        val switchTime    = findViewById<Switch>(R.id.switchTime)
        val switchKm      = findViewById<Switch>(R.id.switchKm)
        val switchLeiKm   = findViewById<Switch>(R.id.switchLeiKm)
        val switchLeiMin  = findViewById<Switch>(R.id.switchLeiMin)
        val etMaxTime     = findViewById<EditText>(R.id.etMaxTime)
        val etMaxKm       = findViewById<EditText>(R.id.etMaxKm)
        val etMinLeiKm    = findViewById<EditText>(R.id.etMinLeiKm)
        val etMinLeiMin   = findViewById<EditText>(R.id.etMinLeiMin)
        val btnSave       = findViewById<Button>(R.id.btnSaveFilters)
        val btnReset      = findViewById<Button>(R.id.btnResetFilters)

        // Load saved values
        val prefs = getSharedPreferences(PREFS_FILTERS, Context.MODE_PRIVATE)
        switchTime.isChecked   = prefs.getBoolean(KEY_TIME_ENABLED, false)
        switchKm.isChecked     = prefs.getBoolean(KEY_KM_ENABLED, false)
        switchLeiKm.isChecked  = prefs.getBoolean(KEY_LEI_KM_ENABLED, false)
        switchLeiMin.isChecked = prefs.getBoolean(KEY_LEI_MIN_ENABLED, false)

        val savedMaxTime   = prefs.getFloat(KEY_MAX_TIME, 0f)
        val savedMaxKm     = prefs.getFloat(KEY_MAX_KM, 0f)
        val savedMinLeiKm  = prefs.getFloat(KEY_MIN_LEI_KM, 0f)
        val savedMinLeiMin = prefs.getFloat(KEY_MIN_LEI_MIN, 0f)

        if (savedMaxTime > 0)   etMaxTime.setText(savedMaxTime.toInt().toString())
        if (savedMaxKm > 0)     etMaxKm.setText(String.format("%.1f", savedMaxKm))
        if (savedMinLeiKm > 0)  etMinLeiKm.setText(String.format("%.1f", savedMinLeiKm))
        if (savedMinLeiMin > 0) etMinLeiMin.setText(String.format("%.2f", savedMinLeiMin))

        btnSave.setOnClickListener {
            val editor = prefs.edit()

            editor.putBoolean(KEY_TIME_ENABLED,    switchTime.isChecked)
            editor.putBoolean(KEY_KM_ENABLED,      switchKm.isChecked)
            editor.putBoolean(KEY_LEI_KM_ENABLED,  switchLeiKm.isChecked)
            editor.putBoolean(KEY_LEI_MIN_ENABLED, switchLeiMin.isChecked)

            val maxTime = etMaxTime.text.toString().toFloatOrNull() ?: 20f
            val maxKm   = etMaxKm.text.toString().toFloatOrNull()   ?: 10f
            val minLeiKm  = etMinLeiKm.text.toString().toFloatOrNull()  ?: 4f
            val minLeiMin = etMinLeiMin.text.toString().toFloatOrNull() ?: 0.4f

            editor.putFloat(KEY_MAX_TIME,    maxTime)
            editor.putFloat(KEY_MAX_KM,      maxKm)
            editor.putFloat(KEY_MIN_LEI_KM,  minLeiKm)
            editor.putFloat(KEY_MIN_LEI_MIN, minLeiMin)

            editor.apply()

            Toast.makeText(this, "✓ Filtre salvate!", Toast.LENGTH_SHORT).show()
            finish()
        }

        btnReset.setOnClickListener {
            switchTime.isChecked   = false
            switchKm.isChecked     = false
            switchLeiKm.isChecked  = false
            switchLeiMin.isChecked = false
            etMaxTime.text.clear()
            etMaxKm.text.clear()
            etMinLeiKm.text.clear()
            etMinLeiMin.text.clear()

            prefs.edit().clear().apply()
            Toast.makeText(this, "✓ Filtre resetate!", Toast.LENGTH_SHORT).show()
        }
    }
}