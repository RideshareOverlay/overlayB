package com.boltoverlay.app

object AddressResolver {

    // Known Romanian cities/communes that appear in Bolt addresses
    // If address already contains one of these, don't append București
    private val knownCities = listOf(
        "jilava", "otopeni", "voluntari", "ilfov", "pipera", "bragadiru",
        "măgurele", "magurele", "pantelimon", "buftea", "chitila", "tunari",
        "popești", "popesti", "leordeni", "balotești", "balotesti", "snagov",
        "corbeanca", "mogoșoaia", "mogosaia", "clinceni", "chiajna",
        "dragomirești", "dragomiresti", "afumați", "afumati", "dobroești", "dobroesti",
        "ștefănești", "stefanesti", "gruiu", "ciolpani", "nuci", "petrăchioaia",
        "1 decembrie", "vidra", "cernica", "glina", "brănești", "branesti",
        "ploiești", "ploiesti", "brașov", "brasov", "cluj", "timișoara", "timisoara",
        "constanța", "constanta", "iași", "iasi", "craiova", "galați", "galati"
    )

    fun resolve(address: String): String {
        return smartClean(address)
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

        // Remove postal codes (standalone 6-digit numbers)
        result = result.replace(Regex(",?\\s*\\b\\d{6}\\b"), "").trim()

        // Remove trailing commas
        result = result.trimEnd(',').trim()

        if (result.isEmpty()) result = address.trim()

        // Don't append anything if already has coordinates
        if (result.matches(Regex("-?\\d+\\.\\d+,-?\\d+\\.\\d+"))) return result

        // Don't append anything if already contains România/Romania
        if (result.contains("România", ignoreCase = true) ||
            result.contains("Romania", ignoreCase = true)) return result

        // Don't append București if address already has its own city/commune
        val lower = result.lowercase()
        if (knownCities.any { lower.contains(it) }) {
            // Just append România, not București
            return "$result, România"
        }

        // Default: append București, România
        return "$result, București, România"
    }
}