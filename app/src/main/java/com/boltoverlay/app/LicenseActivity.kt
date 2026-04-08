package com.boltoverlay.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

class LicenseActivity : AppCompatActivity() {

    companion object {
        const val SERVER_URL = "https://rideshareoverlay-server.vercel.app"
        const val STRIPE_URL = "https://buy.stripe.com/aFabJ06Rh2dZ3Ou4Bdasg00"
        const val PREFS_LICENSE = "license_prefs"
        const val KEY_LICENSE   = "license_key"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_ACTIVE    = "active"

        fun getDeviceId(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS_LICENSE, Context.MODE_PRIVATE)
            var deviceId = prefs.getString(KEY_DEVICE_ID, null)
            if (deviceId == null) {
                // Use ANDROID_ID which persists across app reinstalls
                deviceId = android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ANDROID_ID
                ) ?: java.util.UUID.randomUUID().toString()
                prefs.edit().putString(KEY_DEVICE_ID, deviceId).apply()
            }
            return deviceId
        }

        fun isActivated(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_LICENSE, Context.MODE_PRIVATE)
            return prefs.getString(KEY_LICENSE, null) != null &&
                    prefs.getBoolean(KEY_ACTIVE, false)
        }

        fun getLicenseKey(context: Context): String? {
            return context.getSharedPreferences(PREFS_LICENSE, Context.MODE_PRIVATE)
                .getString(KEY_LICENSE, null)
        }

        fun setActive(context: Context, active: Boolean) {
            context.getSharedPreferences(PREFS_LICENSE, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ACTIVE, active).apply()
        }

        fun deactivate(context: Context) {
            context.getSharedPreferences(PREFS_LICENSE, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ACTIVE, false).apply()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // If already activated and not expired, go directly to main app
        val expired = intent.getBooleanExtra("expired", false)
        if (!expired && isActivated(this)) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_license)

        val etKey      = findViewById<EditText>(R.id.etLicenseKey)
        val btnActivate = findViewById<Button>(R.id.btnActivate)
        val btnSubscribe = findViewById<Button>(R.id.btnSubscribe)
        val tvStatus   = findViewById<TextView>(R.id.tvLicenseStatus)
        val tvTitle    = findViewById<TextView>(R.id.tvLicenseTitle)
        val tvSubtitle = findViewById<TextView>(R.id.tvLicenseSubtitle)

        // Check if coming from expired subscription
        if (expired) {
            tvTitle.text = "Abonament expirat"
            tvSubtitle.text = "Abonamentul tău a expirat. Reînnoiește pentru a continua."
            tvStatus.text = "⚠ Acces restricționat"
            tvStatus.setTextColor(0xFFE84040.toInt())
        }

        btnActivate.setOnClickListener {
            val key = etKey.text.toString().trim().uppercase()
            if (key.isEmpty()) {
                tvStatus.text = "⚠ Introdu cheia de licență"
                tvStatus.setTextColor(0xFFE84040.toInt())
                return@setOnClickListener
            }

            btnActivate.isEnabled = false
            tvStatus.text = "Se verifică..."
            tvStatus.setTextColor(0xFFF0A500.toInt())

            thread {
                try {
                    val deviceId = getDeviceId(this)
                    val url = java.net.URL("$SERVER_URL/activate")
                    val conn = url.openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.doOutput = true
                    conn.connectTimeout = 10000
                    conn.readTimeout = 10000

                    val body = """{"license_key":"$key","device_id":"$deviceId"}"""
                    conn.outputStream.write(body.toByteArray())

                    val responseCode = conn.responseCode
                    val responseStream = if (responseCode == 200) conn.inputStream else conn.errorStream
                    val response = responseStream?.bufferedReader()?.readText() ?: "{}"
                    val json = org.json.JSONObject(response)
                    val success = json.optBoolean("success", false)
                    val message = when {
                        responseCode == 404 -> "Cheie de licență invalidă"
                        responseCode == 403 -> json.optString("message", "Acces refuzat")
                        success -> json.optString("message", "Activat cu succes!")
                        else -> json.optString("message", "Eroare necunoscută")
                    }

                    runOnUiThread {
                        if (success) {
                            // Save license key and mark as active
                            getSharedPreferences(PREFS_LICENSE, Context.MODE_PRIVATE)
                                .edit()
                                .putString(KEY_LICENSE, key)
                                .putBoolean(KEY_ACTIVE, true)
                                .apply()

                            tvStatus.text = "✓ $message"
                            tvStatus.setTextColor(0xFF34D186.toInt())

                            // Go to main screen after short delay
                            android.os.Handler(mainLooper).postDelayed({
                                startActivity(Intent(this, MainActivity::class.java))
                                finish()
                            }, 1000)
                        } else {
                            tvStatus.text = "✗ $message"
                            tvStatus.setTextColor(0xFFE84040.toInt())
                            btnActivate.isEnabled = true
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        tvStatus.text = "✗ Eroare de conexiune. Verifică internetul."
                        tvStatus.setTextColor(0xFFE84040.toInt())
                        btnActivate.isEnabled = true
                    }
                }
            }
        }

        btnSubscribe.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(STRIPE_URL)))
        }
    }
}