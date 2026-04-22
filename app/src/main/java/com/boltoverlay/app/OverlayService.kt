package com.boltoverlay.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private var dismissRunnable: Runnable? = null
    private var manuallyDismissed = false
    private var savedOverlayX = 12
    private var savedOverlayY = 100
    private var lastCalculatedKm  = 0.0
    private var lastCalculatedMin = 0
    private val addressCache = mutableMapOf<String, String>()

    companion object {
        const val ACTION_SHOW      = "SHOW"
        const val ACTION_HIDE      = "HIDE"
        const val ACTION_UPDATE    = "UPDATE"
        const val ACTION_STOP      = "STOP"
        const val ACTION_RESET     = "RESET"
        const val ACTION_SAVE_RIDE = "SAVE_RIDE"
        private const val NOTIF_CHANNEL = "rideshare_overlay"
        private const val NOTIF_ID = 1
        private const val CACHE_PREFS = "address_cache"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, buildNotification("Se așteaptă cursă..."),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, buildNotification("Se așteaptă cursă..."))
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        // Load persistent address cache
        val prefs = getSharedPreferences(CACHE_PREFS, MODE_PRIVATE)
        prefs.all.forEach { (k, v) -> if (v is String) addressCache[k] = v }
        // Keep-alive ping every 30 seconds to prevent Android from killing the service
        startKeepAlive()
    }

    private fun startKeepAlive() {
        val keepAliveRunnable = object : Runnable {
            override fun run() {
                // Only keep alive if overlay is enabled
                val enabled = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
                    .getBoolean(MainActivity.KEY_OVERLAY_ENABLED, true)
                if (enabled) {
                    updateNotification("Se așteaptă cursă...")
                    handler.postDelayed(this, 30_000)
                }
            }
        }
        handler.postDelayed(keepAliveRunnable, 30_000)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Only restart if overlay is enabled — respect driver's stop button
        val enabled = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
            .getBoolean(MainActivity.KEY_OVERLAY_ENABLED, true)
        if (enabled) {
            val restartIntent = Intent(applicationContext, OverlayService::class.java).apply {
                action = ACTION_SHOW
            }
            val pendingIntent = android.app.PendingIntent.getService(
                applicationContext, 1, restartIntent,
                android.app.PendingIntent.FLAG_ONE_SHOT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
            alarmManager.set(
                android.app.AlarmManager.ELAPSED_REALTIME,
                android.os.SystemClock.elapsedRealtime() + 1000,
                pendingIntent
            )
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Check if overlay is enabled by driver
        val overlayEnabled = getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
            .getBoolean(MainActivity.KEY_OVERLAY_ENABLED, true)

        when (intent?.action) {
            ACTION_STOP -> {
                removeOverlay()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_HIDE -> hideOverlay()
            ACTION_RESET -> {
                // Ride request gone — clear green border, keep overlay visible but idle
                val currentView = overlayView
                if (currentView != null) {
                    handler.post {
                        val card = currentView.findViewById<androidx.cardview.widget.CardView>(R.id.overlayCard)
                        card?.foreground = null
                    }
                }
            }
            ACTION_SAVE_RIDE -> {
                // Save accepted ride to earnings tracker
                val fare    = intent.getStringExtra("fare")?.toDoubleOrNull() ?: return START_STICKY
                val pickup  = intent.getStringExtra("pickup")  ?: ""
                val dropoff = intent.getStringExtra("dropoff") ?: ""
                // Use last known calculated values from overlay
                EarningsTracker.saveRide(this, fare, lastCalculatedKm, lastCalculatedMin, pickup, dropoff)
            }
            ACTION_UPDATE -> {
                if (!overlayEnabled) return START_STICKY
                val pickup  = intent.getStringExtra("pickup")  ?: return START_STICKY
                val dropoff = intent.getStringExtra("dropoff") ?: return START_STICKY
                val fareStr = intent.getStringExtra("fare")    ?: return START_STICKY
                val boltKm  = intent.getStringExtra("bolt_km")?.toDoubleOrNull() ?: 0.0
                val fare    = fareStr.toDoubleOrNull()         ?: return START_STICKY
                manuallyDismissed = false
                showOverlay(pickup, dropoff, fare, boltKm)
            }
            ACTION_SHOW -> {
                if (!overlayEnabled) return START_STICKY
                manuallyDismissed = false
                if (overlayView == null) showEmptyOverlay()
            }
            else -> {
                if (!overlayEnabled) return START_STICKY
                val pickup  = intent?.getStringExtra("pickup")  ?: return START_STICKY
                val dropoff = intent?.getStringExtra("dropoff") ?: return START_STICKY
                val fareStr = intent?.getStringExtra("fare")    ?: return START_STICKY
                val boltKm  = intent?.getStringExtra("bolt_km")?.toDoubleOrNull() ?: 0.0
                val fare    = fareStr.toDoubleOrNull()          ?: return START_STICKY
                manuallyDismissed = false
                showOverlay(pickup, dropoff, fare, boltKm)
            }
        }
        return START_STICKY
    }

    private fun showOverlay(pickup: String, dropoff: String, fare: Double, boltKm: Double) {
        removeOverlay()

        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val size  = prefs.getInt(MainActivity.KEY_SIZE, 10) / 10f

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_layout, null)
        applyScale(view, size)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = savedOverlayX; y = savedOverlayY }

        var moved = false; var tx = 0f; var ty = 0f; var ix = 0; var iy = 0
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = event.rawX; ty = event.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - tx; val dy = event.rawY - ty
                    if (abs(dx) > 5 || abs(dy) > 5) moved = true
                    params.x = (ix - dx).toInt(); params.y = (iy + dy).toInt()
                    savedOverlayX = params.x; savedOverlayY = params.y
                    windowManager.updateViewLayout(view, params); true
                }
                MotionEvent.ACTION_UP -> { if (!moved) { manuallyDismissed = true; removeOverlay() }; true }
                else -> false
            }
        }

        overlayView = view
        windowManager.addView(view, params)
        dismissRunnable?.let { handler.removeCallbacks(it) }
        dismissRunnable = null

        thread {
            try {
                val apiKey   = MainActivity.MAPS_API_KEY
                val location = getBestLocation()
                val origin   = if (location != null) "${location.first},${location.second}" else "București,Romania"

                val resolvedPickup  = AddressResolver.resolve(pickup)
                val resolvedDropoff = AddressResolver.resolve(dropoff)

                // Resolve coordinates for pickup and dropoff
                val pickupCoords = if (location != null) {
                    if (isLandmarkAddress(pickup))
                        searchWithPlacesApi(pickup, location, apiKey)
                            ?: geocodeWithBias(resolvedPickup, location, apiKey, tight = true)
                    else
                        geocodeWithBias(resolvedPickup, location, apiKey, tight = true)
                            ?: geocodeWithBias(pickup, location, apiKey, tight = true)
                            ?: searchWithPlacesApi(pickup, location, apiKey)
                } else null

                val dropoffCoords = if (location != null) {
                    if (isLandmarkAddress(dropoff))
                        searchWithPlacesApi(dropoff, location, apiKey)
                            ?: geocodeWithBias(resolvedDropoff, location, apiKey, tight = false)
                    else
                        geocodeWithBias(resolvedDropoff, location, apiKey, tight = false)
                            ?: geocodeWithBias(dropoff, location, apiKey, tight = false)
                            ?: searchWithPlacesApi(dropoff, location, apiKey)
                } else null

                val waypointPickup  = pickupCoords  ?: resolvedPickup
                val waypointDropoff = dropoffCoords ?: resolvedDropoff

                // Single waypoint call: driver → pickup → dropoff
                // Falls back to two separate calls if waypoint call fails
                val result = try {
                    fetchWithWaypoint(origin, waypointPickup, waypointDropoff, apiKey)
                } catch (e: Exception) {
                    // Fallback to two separate calls
                    val leg1 = fetchDistance(origin, waypointPickup, apiKey)
                    val leg2 = fetchDistance(waypointPickup, waypointDropoff, apiKey)
                    Pair(leg1.first + leg2.first, leg1.second + leg2.second)
                }

                var totalMin = result.first
                var totalKm  = result.second

                // Cross-check with Bolt's own km — if >40% off, retry dropoff with Places API
                if (boltKm > 0.5) {
                    val diff = abs(totalKm - (boltKm + (pickupCoords?.let {
                        // rough estimate of leg1 km to subtract
                        0.0 } ?: 0.0))) / boltKm
                    if (diff > 0.4) {
                        val placesCoords = searchWithPlacesApi(dropoff, location, apiKey)
                        if (placesCoords != null) {
                            val retry = try {
                                fetchWithWaypoint(origin, waypointPickup, placesCoords, apiKey)
                            } catch (e: Exception) {
                                val l1 = fetchDistance(origin, waypointPickup, apiKey)
                                val l2 = fetchDistance(waypointPickup, placesCoords, apiKey)
                                Pair(l1.first + l2.first, l1.second + l2.second)
                            }
                            val retryDiff = abs(retry.second - boltKm) / boltKm
                            if (retryDiff < diff) {
                                totalMin = retry.first
                                totalKm  = retry.second
                            }
                        }
                    }
                }

                val ratioKm  = if (totalKm > 0.1) fare / totalKm else 0.0
                val ratioMin = if (totalMin > 0) fare / totalMin else 0.0

                updateNotification("Cursă: ${String.format("%.2f", fare)} lei • ${String.format("%.2f", ratioKm)} lei/km")
                // Store calculated values — saved to earnings only when driver accepts
                lastCalculatedKm  = totalKm
                lastCalculatedMin = totalMin

                handler.post {
                    if (overlayView != null) {
                        val currentView = overlayView ?: return@post
                        currentView.findViewById<TextView>(R.id.tvTotalTime).text = "$totalMin min"
                        currentView.findViewById<TextView>(R.id.tvTotalKm).text   = String.format("%.1f km", totalKm)
                        currentView.findViewById<TextView>(R.id.tvRatio).text     = String.format("%.2f", ratioKm)
                        currentView.findViewById<TextView>(R.id.tvRatioMin).text  = String.format("%.2f lei/min", ratioMin)
                        updateRatioColor(currentView, ratioKm)

                        // Check filters and apply green border to CardView if all pass
                        val card = currentView.findViewById<androidx.cardview.widget.CardView>(R.id.overlayCard)
                        if (card != null &&
                            FilterActivity.hasAnyFilterEnabled(this) &&
                            FilterActivity.passesFilters(this, totalMin, totalKm, ratioKm, ratioMin)) {
                            card.foreground = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.filter_outline)
                        } else {
                            card?.foreground = null
                        }
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    overlayView?.let { view.findViewById<TextView>(R.id.tvTotalTime).text = "Eroare API" }
                }
            }
        }
    }

    private fun hideOverlay() { removeOverlay() }

    private fun showEmptyOverlay() {
        removeOverlay()
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val size  = prefs.getInt(MainActivity.KEY_SIZE, 10) / 10f
        val view  = LayoutInflater.from(this).inflate(R.layout.overlay_layout, null)
        applyScale(view, size)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = savedOverlayX; y = savedOverlayY }

        var moved = false; var tx = 0f; var ty = 0f; var ix = 0; var iy = 0
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = event.rawX; ty = event.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - tx; val dy = event.rawY - ty
                    if (abs(dx) > 5 || abs(dy) > 5) moved = true
                    params.x = (ix - dx).toInt(); params.y = (iy + dy).toInt()
                    savedOverlayX = params.x; savedOverlayY = params.y
                    windowManager.updateViewLayout(view, params); true
                }
                MotionEvent.ACTION_UP -> { if (!moved) { manuallyDismissed = true; removeOverlay() }; true }
                else -> false
            }
        }
        overlayView = view
        windowManager.addView(view, params)
    }

    /**
     * Places API text search — better for landmarks, malls, stations, city halls etc.
     * Used as fallback when Geocoding + cross-check fails.
     */
    private fun searchWithPlacesApi(
        address: String, gpsLocation: Pair<Double, Double>?, apiKey: String
    ): String? {
        return try {
            val enc = { s: String -> s.trim().replace(" ", "+").replace(",", "%2C") }
            val query = AddressResolver.buildGeocodingQuery(address)
            var url = "https://maps.googleapis.com/maps/api/place/textsearch/json" +
                    "?query=${enc(query)}&region=ro&language=ro&key=$apiKey"
            if (gpsLocation != null) {
                url += "&location=${gpsLocation.first},${gpsLocation.second}&radius=100000"
            }
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"; conn.connectTimeout = 6000; conn.readTimeout = 6000
            val json    = JSONObject(conn.inputStream.bufferedReader().readText())
            val results = json.getJSONArray("results")
            if (results.length() == 0) return null
            val loc = results.getJSONObject(0).getJSONObject("geometry").getJSONObject("location")
            val lat = loc.getDouble("lat")
            val lng = loc.getDouble("lng")
            // Sanity check — within ~150km
            if (gpsLocation != null &&
                (abs(lat - gpsLocation.first) > 1.5 || abs(lng - gpsLocation.second) > 1.5)) return null
            val coords = "$lat,$lng"
            val cacheKey = address.trim().lowercase()
            addressCache[cacheKey] = coords
            getSharedPreferences(CACHE_PREFS, MODE_PRIVATE).edit()
                .putString(cacheKey, coords).apply()
            coords
        } catch (e: Exception) { null }
    }

    private fun fetchWithBias(
        origin: String, resolvedDest: String, rawDest: String,
        apiKey: String, gpsLocation: Pair<Double, Double>?, tight: Boolean = true
    ): Pair<Int, Double> {
        return try {
            val isLandmark = isLandmarkAddress(rawDest)
            val destCoords = if (gpsLocation != null) {
                if (isLandmark) {
                    searchWithPlacesApi(rawDest, gpsLocation, apiKey)
                        ?: geocodeWithBias(resolvedDest, gpsLocation, apiKey, tight = true)
                } else {
                    geocodeWithBias(resolvedDest, gpsLocation, apiKey, tight)
                        ?: geocodeWithBias(rawDest, gpsLocation, apiKey, tight)
                        ?: searchWithPlacesApi(rawDest, gpsLocation, apiKey)
                }
            } else null
            val destination = destCoords ?: resolvedDest
            fetchDistance(origin, destination, apiKey)
        } catch (e: Exception) {
            fetchDistance(origin, resolvedDest, apiKey)
        }
    }

    /**
     * Detects if an address is a landmark/business rather than a street address.
     * "McDonald's Sector 6", "Gara de Nord", "Baneasa Shopping City" = landmarks
     * "Strada Florilor 12", "Bulevardul Unirii 5" = street addresses
     */
    private fun isLandmarkAddress(address: String): Boolean {
        val lower = address.trim().lowercase()
        val hasStreetKeyword = listOf(
            "strada", "str.", "bulevardul", "bd.", "calea", "șoseaua", "soseaua",
            "sos.", "aleea", "piața", "piatа", "splaiurile", "intrarea", "fundătura"
        ).any { lower.contains(it) }
        val endsWithNumber = address.trim().matches(Regex(".*\\s+\\d+[A-Za-z]?\\s*,?.*"))
        return !hasStreetKeyword && !endsWithNumber
    }

    private fun geocodeWithBias(
        address: String, gpsLocation: Pair<Double, Double>, apiKey: String, tight: Boolean = true
    ): String? {
        val cacheKey = address.trim().lowercase()
        addressCache[cacheKey]?.let { return it }
        return try {
            val enc = { s: String -> s.trim().replace(" ", "+").replace(",", "%2C") }
            // Use buildGeocodingQuery to leverage postal codes for precise suburb geocoding
            val query = AddressResolver.buildGeocodingQuery(address)
            // Wide bounds — covers ~50km radius which handles suburbs and nearby communes
            val delta = if (tight) 0.45 else 0.9
            val url = "https://maps.googleapis.com/maps/api/geocode/json" +
                    "?address=${enc(query)}" +
                    "&bounds=${gpsLocation.first - delta},${gpsLocation.second - delta}|${gpsLocation.first + delta},${gpsLocation.second + delta}" +
                    "&components=country:RO" +  // Always restrict to Romania
                    "&region=ro" +               // Bias DNS results toward Romania
                    "&language=ro&key=$apiKey"
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"; conn.connectTimeout = 6000; conn.readTimeout = 6000
            val json    = JSONObject(conn.inputStream.bufferedReader().readText())
            val results = json.getJSONArray("results")
            if (results.length() == 0) return null
            val loc = results.getJSONObject(0).getJSONObject("geometry").getJSONObject("location")
            val lat = loc.getDouble("lat"); val lng = loc.getDouble("lng")
            // Sanity check — within ~100km of driver
            val maxDelta = if (tight) 0.9 else 1.8
            if (abs(lat - gpsLocation.first) > maxDelta || abs(lng - gpsLocation.second) > maxDelta) return null
            val coords = "$lat,$lng"
            // Save to both in-memory and persistent cache
            addressCache[cacheKey] = coords
            getSharedPreferences(CACHE_PREFS, MODE_PRIVATE).edit()
                .putString(cacheKey, coords).apply()
            coords
        } catch (e: Exception) { null }
    }

    private fun fetchWithWaypoint(
        origin: String, waypoint: String, destination: String, apiKey: String
    ): Pair<Int, Double> {
        val enc = { s: String -> s.trim().replace(" ", "+").replace(",", "%2C") }
        val url = "https://maps.googleapis.com/maps/api/directions/json" +
                "?origin=${enc(origin)}" +
                "&destination=${enc(destination)}" +
                "&waypoints=${enc(waypoint)}" +
                "&mode=driving&departure_time=now&traffic_model=best_guess&language=ro&key=$apiKey"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"; conn.connectTimeout = 7000; conn.readTimeout = 7000
        val json   = JSONObject(conn.inputStream.bufferedReader().readText())
        val status = json.getString("status")
        if (status != "OK") throw Exception("Ruta negăsită: $status")

        val routes = json.getJSONArray("routes")
        if (routes.length() == 0) throw Exception("Nicio rută găsită")

        val legs = routes.getJSONObject(0).getJSONArray("legs")
        // Leg 0: driver → pickup, Leg 1: pickup → dropoff
        var totalSec = 0
        var totalMeters = 0
        for (i in 0 until legs.length()) {
            val leg = legs.getJSONObject(i)
            // Use duration_in_traffic if available (real traffic)
            totalSec += if (leg.has("duration_in_traffic"))
                leg.getJSONObject("duration_in_traffic").getInt("value")
            else
                leg.getJSONObject("duration").getInt("value")
            totalMeters += leg.getJSONObject("distance").getInt("value")
        }
        return Pair((totalSec / 60.0).roundToInt(), totalMeters / 1000.0)
    }

    private fun fetchDistance(origin: String, destination: String, apiKey: String): Pair<Int, Double> {
        val enc = { s: String -> s.trim().replace(" ", "+").replace(",", "%2C") }
        val url = "https://maps.googleapis.com/maps/api/directions/json" +
                "?origin=${enc(origin)}" +
                "&destination=${enc(destination)}" +
                "&mode=driving&departure_time=now&traffic_model=best_guess&language=ro&key=$apiKey"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"; conn.connectTimeout = 7000; conn.readTimeout = 7000
        val json   = JSONObject(conn.inputStream.bufferedReader().readText())
        val status = json.getString("status")
        if (status != "OK") throw Exception("Ruta negăsită: $status")

        val routes = json.getJSONArray("routes")
        if (routes.length() == 0) throw Exception("Nicio rută găsită")

        val legs = routes.getJSONObject(0).getJSONArray("legs")
        var totalSec = 0
        var totalMeters = 0
        for (i in 0 until legs.length()) {
            val leg = legs.getJSONObject(i)
            totalSec += if (leg.has("duration_in_traffic"))
                leg.getJSONObject("duration_in_traffic").getInt("value")
            else
                leg.getJSONObject("duration").getInt("value")
            totalMeters += leg.getJSONObject("distance").getInt("value")
        }
        return Pair((totalSec / 60.0).roundToInt(), totalMeters / 1000.0)
    }

    private fun applyScale(view: View, scale: Float) {
        val metrics = resources.displayMetrics
        fun sp(base: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, base * scale, metrics)
        view.findViewById<TextView>(R.id.tvTotalTime)?.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(14f))
        view.findViewById<TextView>(R.id.tvTotalKm)?.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(14f))
        view.findViewById<TextView>(R.id.tvRatio)?.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(17f))
        view.findViewById<TextView>(R.id.tvRatioMin)?.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp(12f))
    }

    private fun updateRatioColor(view: View, ratio: Double) {
        val ratioView = view.findViewById<TextView>(R.id.tvRatio)
        when {
            ratio >= 4.5 -> ratioView.setTextColor(0xFF34D186.toInt())
            ratio >= 3.0 -> ratioView.setTextColor(0xFFF0A500.toInt())
            else         -> ratioView.setTextColor(0xFFE84040.toInt())
        }
    }

    private fun getBestLocation(): Pair<Double, Double>? {
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val best = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: SecurityException) { null } }
                .minByOrNull { it.accuracy }
            if (best != null) Pair(best.latitude, best.longitude) else null
        } catch (e: Exception) { null }
    }

    // --- Notification ---

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIF_CHANNEL, "Rideshare Overlay",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Serviciu activ overlay curse"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String) =
        NotificationCompat.Builder(this, NOTIF_CHANNEL)
            .setContentTitle("Rideshare Overlay activ")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(false)
            .setSilent(true)
            .setAutoCancel(false)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Oprește",
                PendingIntent.getService(
                    this, 1,
                    Intent(this, OverlayService::class.java).apply {
                        action = ACTION_STOP
                    },
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(text))
    }

    private fun removeOverlay() {
        dismissRunnable?.let { handler.removeCallbacks(it) }
        overlayView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} ; overlayView = null }
    }

    override fun onDestroy() {
        super.onDestroy()
        removeOverlay()
        addressCache.clear()
    }
}