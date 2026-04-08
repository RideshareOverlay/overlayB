package com.boltoverlay.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        const val MAPS_API_KEY = "AIzaSyAvZ8YUxWcZYD3uNm_TZ4xkZMpGS9zOAvk"
        private const val REQUEST_LOCATION = 1001
        const val PREFS_NAME   = "overlay_prefs"
        const val KEY_OPACITY  = "opacity"
        const val KEY_SIZE     = "size"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Check license first
        if (!LicenseActivity.isActivated(this)) {
            startActivity(Intent(this, LicenseActivity::class.java))
            finish()
            return
        }

        // Silent background subscription check — only locks if explicitly expired
        checkSubscriptionSilently()

        setContentView(R.layout.activity_main)

        val tvStatus         = findViewById<TextView>(R.id.tvStatus)
        val btnOverlay       = findViewById<Button>(R.id.btnOverlay)
        val btnAccessibility = findViewById<Button>(R.id.btnAccessibility)
        val btnLocation      = findViewById<Button>(R.id.btnLocation)

        btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.permission_overlay_title))
                    .setMessage(getString(R.string.permission_overlay_msg))
                    .setPositiveButton(getString(R.string.btn_ok)) { _, _ ->
                        startActivity(Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        ))
                    }
                    .setNegativeButton(getString(R.string.btn_cancel), null)
                    .show()
            } else {
                Toast.makeText(this, "✓ Overlay deja activat!", Toast.LENGTH_SHORT).show()
            }
        }

        btnAccessibility.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.permission_accessibility_title))
                .setMessage(getString(R.string.permission_accessibility_msg))
                .setPositiveButton(getString(R.string.btn_ok)) { _, _ ->
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }

        btnLocation.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Activează locația GPS")
                .setMessage("1. Apasă OK — se deschid setările aplicației\n2. Apasă \"Permisiuni\"\n3. Apasă \"Locație\"\n4. Selectează \"Tot timpul\"\n5. Întoarce-te în aplicație")
                .setPositiveButton("OK, deschide setările") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    })
                }
                .setNegativeButton("Anulează", null)
                .show()
        }

        requestLocationIfNeeded()
        requestBatteryOptimizationExemption()
        updateStatus(tvStatus)

        val btnEarnings = findViewById<Button>(R.id.btnEarnings)
        btnEarnings.setOnClickListener {
            startActivity(Intent(this, EarningsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        if (LicenseActivity.isActivated(this)) {
            updateStatus(findViewById(R.id.tvStatus))
        }
    }

    private fun checkSubscriptionSilently() {
        kotlin.concurrent.thread {
            try {
                val licenseKey = LicenseActivity.getLicenseKey(this) ?: return@thread
                val deviceId = LicenseActivity.getDeviceId(this)

                val url = java.net.URL("${LicenseActivity.SERVER_URL}/check")
                val conn = url.openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.connectTimeout = 8000
                conn.readTimeout = 8000

                val body = """{"license_key":"$licenseKey","device_id":"$deviceId"}"""
                conn.outputStream.write(body.toByteArray())

                val responseCode = conn.responseCode
                if (responseCode == 200) {
                    val response = conn.inputStream.bufferedReader().readText()
                    val json = org.json.JSONObject(response)
                    val active = json.optBoolean("active", true)
                    val message = json.optString("message", "")

                    // Only lock if server explicitly says subscription expired
                    // Never lock on device mismatch, network errors or other issues
                    if (!active && (message.contains("expirat") || message.contains("expired"))) {
                        LicenseActivity.deactivate(this)
                        runOnUiThread {
                            startActivity(
                                Intent(this, LicenseActivity::class.java)
                                    .putExtra("expired", true)
                            )
                            finish()
                        }
                    }
                }
                // Any other response — allow app to work
            } catch (e: Exception) {
                // Network error — allow app to work offline
            }
        }
    }

    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                AlertDialog.Builder(this)
                    .setTitle("Pas important!")
                    .setMessage("Pentru ca overlay-ul să funcționeze tot timpul, dezactivează optimizarea bateriei pentru această aplicație.\n\n1. Apasă OK\n2. Selectează 'Toate aplicațiile'\n3. Găsește RideshareOverlay\n4. Selectează 'Fără restricții'")
                    .setPositiveButton("OK, dezactivează") { _, _ ->
                        startActivity(Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        ))
                    }
                    .setNegativeButton("Mai târziu", null)
                    .show()
            }
        }
    }

    private fun requestLocationIfNeeded() {
        val fine   = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        val permissions = mutableListOf<String>()
        if (fine != PackageManager.PERMISSION_GRANTED || coarse != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
            permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (permissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, permissions.toTypedArray(), REQUEST_LOCATION)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                Toast.makeText(this, "✓ Locație activată!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "⚠ Fără locație, distanțele vor fi aproximative.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateStatus(tvStatus: TextView) {
        val overlayOk       = Settings.canDrawOverlays(this)
        val accessibilityOk = isAccessibilityEnabled()
        val locationOk      = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val sb = StringBuilder()
        sb.append(if (overlayOk)       "✓ Overlay: ACTIV\n"         else "✗ Overlay: INACTIV\n")
        sb.append(if (accessibilityOk) "✓ Accesibilitate: ACTIVĂ\n" else "✗ Accesibilitate: INACTIVĂ\n")
        sb.append(if (locationOk)      "✓ Locație GPS: ACTIVĂ\n"    else "✗ Locație GPS: INACTIVĂ\n")
        sb.append(if (MAPS_API_KEY != "YOUR_API_KEY_HERE") "✓ Cheie API: configurată" else "⚠ Cheie API: LIPSĂ")

        tvStatus.text = sb.toString()
        tvStatus.setTextColor(
            if (overlayOk && accessibilityOk && locationOk && MAPS_API_KEY != "YOUR_API_KEY_HERE")
                0xFF34D186.toInt() else 0xFFF0A500.toInt()
        )
    }

    private fun isAccessibilityEnabled(): Boolean {
        val service = "$packageName/${BoltAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains(service)
    }
}