package com.boltoverlay.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class BoltAccessibilityService : AccessibilityService() {

    private var lastFare    = ""
    private var lastPickup  = ""
    private var lastDropoff = ""
    private var boltInForeground = false
    private var pendingFare    = ""
    private var pendingKm      = 0.0
    private var pendingMin     = 0
    private var pendingPickup  = ""
    private var pendingDropoff = ""
    private var rideAccepted   = false

    private val skipWords = listOf(
        "bolt", "acceptă", "refuză", "accept", "decline",
        "net", "taxe incluse", "tax included", "refuzul cursei",
        "cerere mare", "high demand", "în afara razei", "out of zone",
        "taxă de drum", "toll fee", "numerar", "cash",
        "locație", "location", "oră", "time", "schedule",
        "rata de acceptare", "acceptance rate",
        "today", "azi", "client business", "business",
        "prioritate", "priority",
        "current dropoff", "dropoff curent",
        "destinație curentă", "destinatie curenta",
        "refuzul cursei nu-ți va afecta", "nu-ți va afecta",
        "comfort", "lite", "green", "pet", "xl", "van", "exec",
        "numerar", "oră"
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return

        // Detect when Bolt Driver comes to / leaves foreground
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: ""
            val isBolt = pkg == "ee.mtakso.driver"

            if (isBolt && !boltInForeground) {
                // Bolt came to foreground
                boltInForeground = true
                startService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_SHOW
                })
            } else if (!isBolt && boltInForeground) {
                // Left Bolt — hide overlay
                boltInForeground = false
                lastFare   = ""
                lastPickup = ""
                startService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_HIDE
                })
            }
        }

        val root = rootInActiveWindow ?: return

        // Only process content from Bolt Driver — ignore all other apps
        val activePackage = root.packageName?.toString() ?: ""
        if (activePackage != "ee.mtakso.driver") return

        val allText = mutableListOf<String>()
        collectText(root, allText)

        // DEBUG — log all text on screen when Bolt is active
        // This helps us see exactly what text appears after accepting a ride
        if (boltInForeground && allText.isNotEmpty()) {
            Log.d("RSO_DEBUG", "=== SCREEN TEXT ===")
            allText.forEach { Log.d("RSO_DEBUG", "  >> $it") }
            Log.d("RSO_DEBUG", "===================")
        }

        // Only process content from Bolt Driver — ignore all other apps
        if (!boltInForeground) return

        val fare     = extractFare(allText)
        val distLine = if (fare != null) findDistanceLine(allText) else null
        val pickup   = if (distLine != null) extractPickup(allText, distLine) else null

        // Check acceptance signals BEFORE any reset logic
        // This is critical — the fare pill appears on the navigation screen
        // where fare/distLine/pickup are null (no ride request visible)
        val hasFarePill = allText.any { text ->
            val t = text.trim()
            t.contains("Bolt") && t.contains("lei") &&
                    (t.contains("Net, cu TVA") || t.contains("Net, with VAT"))
        }

        val hasAmAjuns = allText.any {
            it.trim().equals("am ajuns", ignoreCase = true) ||
                    it.trim().equals("arrived", ignoreCase = true)
        }

        val isRefusedScreen = allText.any {
            val lower = it.trim().lowercase()
            lower.contains("intră online") ||
                    lower.contains("intra online") ||
                    lower.contains("deconectează-te") ||
                    lower.contains("deconecteaza-te")
        }

        val isInCursaInCursa = allText.any {
            val lower = it.trim().lowercase()
            lower.contains("current dropoff") ||
                    lower.contains("dropoff curent") ||
                    lower.contains("destinație curentă") ||
                    lower.contains("destinatie curenta")
        }

        val isAcceptedScreen = (hasFarePill || hasAmAjuns) && !isRefusedScreen

        // Save ride if accepted screen detected and we have a pending fare
        if (isAcceptedScreen && lastFare.isNotEmpty() && !rideAccepted) {
            if (isInCursaInCursa) {
                pendingFare    = lastFare
                pendingPickup  = lastPickup
                pendingDropoff = lastDropoff
                rideAccepted   = true
            } else {
                rideAccepted = true
                val fareVal = lastFare.toDoubleOrNull() ?: 0.0
                if (fareVal > 0) {
                    startService(Intent(this, OverlayService::class.java).apply {
                        action = OverlayService.ACTION_SAVE_RIDE
                        putExtra("fare",    lastFare)
                        putExtra("pickup",  lastPickup)
                        putExtra("dropoff", lastDropoff)
                    })
                }
            }
        }

        // Cursă în cursă finished — save pending ride
        if (!isInCursaInCursa && pendingFare.isNotEmpty()) {
            val fareVal = pendingFare.toDoubleOrNull() ?: 0.0
            if (fareVal > 0) {
                startService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_SAVE_RIDE
                    putExtra("fare",    pendingFare)
                    putExtra("pickup",  pendingPickup)
                    putExtra("dropoff", pendingDropoff)
                })
            }
            pendingFare    = ""
            pendingPickup  = ""
            pendingDropoff = ""
        }

        // If refusal screen, reset everything
        if (isRefusedScreen) {
            rideAccepted = false
            lastFare     = ""
            lastPickup   = ""
            lastDropoff  = ""
            return
        }

        // No ride request on screen — reset overlay to idle
        if (fare == null || distLine == null || pickup == null) {
            if (lastFare.isNotEmpty() && !rideAccepted) {
                lastFare    = ""
                lastPickup  = ""
                lastDropoff = ""
                startService(Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_RESET
                })
            }
            return
        }

        if (hasIntermediateStops(allText, pickup)) return
        val dropoff  = extractDropoff(allText, pickup)
        if (dropoff.isEmpty()) return

        val boltKm = extractKmFromDistLine(distLine)

        if (fare != lastFare || pickup != lastPickup) {
            lastFare     = fare
            lastPickup   = pickup
            lastDropoff  = dropoff
            rideAccepted = false

            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_UPDATE
                putExtra("pickup",  pickup)
                putExtra("dropoff", dropoff)
                putExtra("fare",    fare)
                putExtra("bolt_km", boltKm.toString())
            })
        }
    }

    override fun onInterrupt() {}

    private fun collectText(node: AccessibilityNodeInfo?, out: MutableList<String>) {
        node ?: return
        val t = node.text?.toString()?.trim()
        if (!t.isNullOrEmpty()) out.add(t)
        for (i in 0 until node.childCount) collectText(node.getChild(i), out)
    }

    private fun extractFare(texts: List<String>): String? {
        for (text in texts) {
            // Romanian format: "22,42 lei" or "1.017,70 lei" (dot=thousands, comma=decimal)
            val suffixMatch = Regex("(\\d{1,3}(?:\\.\\d{3})*,\\d+|\\d+,\\d+)\\s+lei", RegexOption.IGNORE_CASE).find(text)
            if (suffixMatch != null) {
                // Remove thousands dots, replace decimal comma with dot
                val cleaned = suffixMatch.groupValues[1].replace(".", "").replace(",", ".")
                return cleaned
            }
            // English format: "lei 22.42" (lei prefix, dot=decimal)
            val prefixMatch = Regex("^lei\\s+(\\d+[.,]\\d+)", RegexOption.IGNORE_CASE).find(text.trim())
            if (prefixMatch != null) return prefixMatch.groupValues[1].replace(",", ".")
        }
        return null
    }

    private fun findDistanceLine(texts: List<String>): String? {
        // If "Current dropoff" or "Destinație curentă" is present, skip the first
        // distance line (which belongs to the current ride) and use the second one
        val hasCurrentDropoff = texts.any {
            val lower = it.trim().lowercase()
            lower.contains("current dropoff") ||
                    lower.contains("dropoff curent") ||
                    lower.contains("destinație curentă") ||
                    lower.contains("destinatie curenta")
        }
        val distanceLines = texts.filter { isDistanceLine(it) }
        return if (hasCurrentDropoff && distanceLines.size >= 2) {
            distanceLines[1]
        } else {
            distanceLines.firstOrNull()
        }
    }

    private fun extractKmFromDistLine(line: String): Double {
        val m = Regex("(\\d+[.,]?\\d*)\\s*km").find(line)
        return m?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
    }

    private fun hasIntermediateStops(texts: List<String>, pickup: String): Boolean {
        val pickupIdx = texts.indexOf(pickup)
        val startIdx  = if (pickupIdx != -1) pickupIdx else 0
        return texts.drop(startIdx).any { text ->
            text.matches(Regex("\\d+\\s*oprir[ei].*", RegexOption.IGNORE_CASE)) ||
                    text.matches(Regex("\\d+\\s*stop.*", RegexOption.IGNORE_CASE))
        }
    }

    private fun extractPickup(texts: List<String>, distLine: String): String? {
        val distIdx = texts.indexOf(distLine)
        if (distIdx == -1 || distIdx + 1 >= texts.size) return null
        val pickupLines = mutableListOf<String>()
        for (i in distIdx + 1 until texts.size) {
            val line = texts[i].trim()
            if (isJunk(line)) continue
            if (isDistanceLine(line)) break
            pickupLines.add(line)
            if (!line.endsWith(",")) break
        }
        return if (pickupLines.isNotEmpty()) pickupLines.joinToString(" ") else null
    }

    private fun extractDropoff(texts: List<String>, pickup: String): String {
        val addresses = mutableListOf<String>()
        var i = 0
        while (i < texts.size) {
            val line = texts[i].trim()
            when {
                isJunk(line) || isDistanceLine(line) -> { i++; continue }
                line.matches(Regex("\\d+\\s*oprir[ei].*", RegexOption.IGNORE_CASE)) -> { i++; continue }
                else -> {
                    val addrLines = mutableListOf(line)
                    if (line.endsWith(",") && i + 1 < texts.size) {
                        val next = texts[i + 1].trim()
                        if (!isJunk(next) && !isDistanceLine(next)) {
                            addrLines.add(next); i++
                        }
                    }
                    val full = addrLines.joinToString(" ")
                    if (full != pickup) addresses.add(full)
                }
            }
            i++
        }
        return addresses.lastOrNull() ?: ""
    }

    private fun isDistanceLine(text: String) =
        text.matches(Regex("\\d+\\s*min\\s*[•·]\\s*\\d+[.,]?\\d*\\s*km.*"))

    private fun isJunk(text: String): Boolean {
        if (text.length < 3) return true
        val lower = text.lowercase()
        return skipWords.any { lower.contains(it) } ||
                text.matches(Regex("\\d+[.,]\\d+\\s*lei.*", RegexOption.IGNORE_CASE)) ||
                text.matches(Regex("[A-Za-zÀ-ȳ]+\\s*[•·]\\s*\\d+.*[★*].*")) ||
                text.matches(Regex("\\d+[.,]\\d+x.*"))
    }
}