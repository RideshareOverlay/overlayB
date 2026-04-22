package com.boltoverlay.app

import android.Manifest
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        const val MAPS_API_KEY = "AIzaSyAvZ8YUxWcZYD3uNm_TZ4xkZMpGS9zOAvk"
        private const val REQUEST_LOCATION = 1001
        const val PREFS_NAME        = "overlay_prefs"
        const val KEY_OPACITY       = "opacity"
        const val KEY_SIZE          = "size"
        const val KEY_OVERLAY_ENABLED = "overlay_enabled"
    }

    private fun updateStopButton(btn: Button, enabled: Boolean) {
        if (enabled) {
            btn.text = "⏹ Oprește overlay complet"
            btn.backgroundTintList = android.content.res.ColorStateList.valueOf(0x1AE84040.toInt())
            btn.setTextColor(0xFFE84040.toInt())
        } else {
            btn.text = "▶ Pornește overlay"
            btn.backgroundTintList = android.content.res.ColorStateList.valueOf(0x1A34D186.toInt())
            btn.setTextColor(0xFF34D186.toInt())
        }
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

        // Check for app updates
        checkForUpdates()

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

        val btnReload = findViewById<Button>(R.id.btnReload)
        btnReload.setOnClickListener {
            // Stop the overlay service
            stopService(Intent(this, OverlayService::class.java))
            // Restart it after a short delay
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                startForegroundService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_SHOW
                })
                Toast.makeText(this, "✓ Overlay reîncărcat! Deschide Bolt Driver.", Toast.LENGTH_SHORT).show()
            }, 500)
        }

        val btnEarnings = findViewById<Button>(R.id.btnEarnings)
        btnEarnings.setOnClickListener {
            startActivity(Intent(this, EarningsActivity::class.java))
        }

        val btnFilter = findViewById<Button>(R.id.btnFilter)
        btnFilter.setOnClickListener {
            startActivity(Intent(this, FilterActivity::class.java))
        }

        val btnStop = findViewById<Button>(R.id.btnStop)
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        updateStopButton(btnStop, prefs.getBoolean(KEY_OVERLAY_ENABLED, true))
        btnStop.setOnClickListener {
            val enabled = prefs.getBoolean(KEY_OVERLAY_ENABLED, true)
            if (enabled) {
                // Disable — stop the service completely
                prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, false).apply()
                stopService(Intent(this, OverlayService::class.java))
                updateStopButton(btnStop, false)
                Toast.makeText(this, "⏹ Overlay oprit. Pornește din nou când vrei.", Toast.LENGTH_LONG).show()
            } else {
                // Enable — restart the service
                prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, true).apply()
                startForegroundService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_SHOW
                })
                updateStopButton(btnStop, true)
                Toast.makeText(this, "✓ Overlay pornit!", Toast.LENGTH_SHORT).show()
            }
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

    private fun checkForUpdates() {
        kotlin.concurrent.thread {
            try {
                val url = java.net.URL("https://raw.githubusercontent.com/RideshareOverlay/rideshareoverlay/main/version.json")
                val conn = url.openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                val response = conn.inputStream.bufferedReader().readText()
                val json = org.json.JSONObject(response)
                val latestVersion = json.getInt("version_code")
                val downloadUrl = json.getString("url")
                val notes = json.optString("notes", "").trim()

                val currentVersion = packageManager.getPackageInfo(packageName, 0).versionCode

                if (latestVersion > currentVersion) {
                    runOnUiThread {
                        val message = buildString {
                            append("O versiune nouă este disponibilă.")
                            if (notes.isNotEmpty()) {
                                append("\n\n$notes")
                            }
                            append("\n\nActualizează aplicația pentru a continua.")
                        }
                        val dialog = AlertDialog.Builder(this)
                            .setTitle("🆕 Versiune nouă disponibilă!")
                            .setMessage(message)
                            .setPositiveButton("Actualizează") { _, _ ->
                                downloadAndInstallUpdate(downloadUrl)
                            }
                            .setCancelable(false) // Can't dismiss by tapping outside
                            .create()
                        dialog.show()
                    }
                }
            } catch (e: Exception) {
                // Network error — silently ignore
            }
        }
    }

    private fun downloadAndInstallUpdate(downloadUrl: String) {
        Toast.makeText(this, "Se descarcă actualizarea...", Toast.LENGTH_LONG).show()

        kotlin.concurrent.thread {
            try {
                val url = java.net.URL(downloadUrl)
                val conn = url.openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.connect()

                val apkFile = File(cacheDir, "update.apk")
                val input = conn.inputStream
                val output = apkFile.outputStream()
                input.copyTo(output)
                input.close()
                output.close()

                runOnUiThread {
                    installApk(apkFile)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Eroare la descărcare. Încearcă din nou.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun installApk(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            this,
            "$packageName.provider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val service = "$packageName/${BoltAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains(service)
    }
}