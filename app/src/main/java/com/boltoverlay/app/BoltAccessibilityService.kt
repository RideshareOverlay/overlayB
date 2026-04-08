package com.boltoverlay.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class BoltAccessibilityService : AccessibilityService() {

    private var lastFare   = ""
    private var lastPickup = ""
    private var boltInForeground = false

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

        // Only process ride requests when Bolt is in foreground
        if (!boltInForeground) return

        val fare     = extractFare(allText)              ?: return
        val distLine = findDistanceLine(allText)         ?: return
        val pickup   = extractPickup(allText, distLine)  ?: return
        if (hasIntermediateStops(allText, pickup)) return
        val dropoff  = extractDropoff(allText, pickup)
        if (dropoff.isEmpty()) return

        // Extract Bolt's own trip km for cross-checking our Google Maps result
        val boltKm = extractKmFromDistLine(distLine)

        // Check if driver is currently on a ride (Destinație curentă visible)
        val hasCurrentDropoff = allText.any {
            val lower = it.trim().lowercase()
            lower.contains("current dropoff") ||
                    lower.contains("dropoff curent") ||
                    lower.contains("destinație curentă") ||
                    lower.contains("destinatie curenta")
        }

        // If on active ride, extract current dropoff address
        val currentDropoff = if (hasCurrentDropoff) extractCurrentDropoff(allText) else null

        if (fare != lastFare || pickup != lastPickup) {
            lastFare   = fare
            lastPickup = pickup

            startService(Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_UPDATE
                putExtra("pickup",          pickup)
                putExtra("dropoff",         dropoff)
                putExtra("fare",            fare)
                putExtra("bolt_km",         boltKm.toString())
                putExtra("current_dropoff", currentDropoff ?: "")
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

    private fun extractCurrentDropoff(texts: List<String>): String? {
        // Current dropoff is the address that appears right after
        // "Destinație curentă" / "Current dropoff" label
        for (i in texts.indices) {
            val lower = texts[i].trim().lowercase()
            if (lower.contains("current dropoff") ||
                lower.contains("dropoff curent") ||
                lower.contains("destinație curentă") ||
                lower.contains("destinatie curenta")) {
                // Next non-junk line is the current dropoff address
                for (j in i + 1 until texts.size) {
                    val line = texts[j].trim()
                    if (!isJunk(line) && !isDistanceLine(line)) {
                        return line
                    }
                }
            }
        }
        return null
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