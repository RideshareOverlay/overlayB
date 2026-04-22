package com.boltoverlay.app

object AddressResolver {

    fun resolve(address: String): String {
        return smartClean(address)
    }

    /**
     * Extracts postal code if present in address.
     * e.g. "Strada Lanului 3, Manolache 077105" → "077105"
     * Returns null if no postal code found.
     */
    fun extractPostalCode(address: String): String? {
        val match = Regex("\\b(0[0-9]{5})\\b").find(address)
        return match?.value
    }

    /**
     * Builds the best possible geocoding query from an address.
     * If postal code is present, uses it as primary geocoding target
     * since it's the most precise identifier for Romanian suburbs/villages.
     */
    fun buildGeocodingQuery(address: String): String {
        val cleaned = smartClean(address)
        val postalCode = extractPostalCode(address)

        // If address has a postal code, prefix query with it for maximum precision
        // e.g. "077105, Strada Lanului 3, România"
        return if (postalCode != null && !cleaned.startsWith(postalCode)) {
            "$postalCode, $cleaned"
        } else {
            cleaned
        }
    }

    private fun smartClean(address: String): String {
        var result = address.trim()

        // Remove airport codes like "(OTP)", "(BBU)"
        result = result.replace(Regex("\\([A-Z]{3}\\)"), "").trim()

        // Remove "din București" or "din Romania"
        result = result.replace(Regex("(?i)\\bdin\\s+bucurești\\b"), "").trim()
        result = result.replace(Regex("(?i)\\bdin\\s+românia\\b"), "").trim()

        // Strip leading entrance/arrival/departure labels
        result = result.replace(
            Regex("(?i)^(intrare\\s*\\d*|intrări|sosiri|plecări|arrivals|departures)\\s*,\\s*"),
            ""
        ).trim()

        // NOTE: Do NOT remove postal codes here anymore — we use them for geocoding
        // Only remove standalone postal codes that appear at the END without street info
        // e.g. "077105" alone → remove, but "Strada X 3, Manolache 077105" → keep

        // Remove trailing commas
        result = result.trimEnd(',').trim()

        if (result.isEmpty()) result = address.trim()

        // Don't append anything if already has coordinates
        if (result.matches(Regex("-?\\d+\\.\\d+,-?\\d+\\.\\d+"))) return result

        // If already contains România/Romania, return as-is
        if (result.contains("România", ignoreCase = true) ||
            result.contains("Romania", ignoreCase = true)) return result

        // Only append România — never append a specific city
        // GPS bias in geocodeWithBias handles finding the right location
        return "$result, România"
    }
}