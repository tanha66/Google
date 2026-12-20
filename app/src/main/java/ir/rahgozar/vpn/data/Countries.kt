package ir.rahgozar.vpn.data

import java.util.Locale

/**
 * Works out which country a server belongs to, so the list can be grouped by
 * flag instead of forcing the user to read thousands of host names.
 *
 * The name of a share link is the only thing we have, and it is free text:
 * sometimes a flag emoji, sometimes an ISO prefix ("DE-12.34.56.78"), sometimes
 * "[NL]" or "Germany #3". Each form is handled in turn.
 */
object Countries {

    const val UNKNOWN = "??"

    private val isoCodes: Set<String> by lazy { Locale.getISOCountries().toHashSet() }

    private val prefixRegex =
        Regex("^[^A-Za-z0-9]{0,6}([A-Za-z]{2})(?=[\\s\\-_.,:;\\[\\]()|])")
    private val bracketRegex =
        Regex("[\\[\\](){}|]([A-Za-z]{2})[\\](){}|]")

    /** Common names that appear without a flag or a code. */
    private val names: List<Pair<String, String>> = listOf(
        "germany" to "DE", "deutschland" to "DE", "frankfurt" to "DE",
        "netherlands" to "NL", "holland" to "NL", "amsterdam" to "NL",
        "united states" to "US", "america" to "US", "usa" to "US",
        "united kingdom" to "GB", "england" to "GB", "london" to "GB",
        "france" to "FR", "paris" to "FR", "italy" to "IT", "milan" to "IT",
        "spain" to "ES", "madrid" to "ES", "poland" to "PL", "warsaw" to "PL",
        "romania" to "RO", "bulgaria" to "BG", "hungary" to "HU",
        "austria" to "AT", "switzerland" to "CH", "belgium" to "BE",
        "sweden" to "SE", "norway" to "NO", "denmark" to "DK", "finland" to "FI",
        "ireland" to "IE", "portugal" to "PT", "greece" to "GR",
        "czech" to "CZ", "slovakia" to "SK", "slovenia" to "SI",
        "serbia" to "RS", "croatia" to "HR", "albania" to "AL",
        "latvia" to "LV", "lithuania" to "LT", "estonia" to "EE",
        "ukraine" to "UA", "russia" to "RU", "moscow" to "RU",
        "turkey" to "TR", "turkiye" to "TR", "istanbul" to "TR",
        "iran" to "IR", "tehran" to "IR", "iraq" to "IQ", "israel" to "IL",
        "saudi" to "SA", "emirates" to "AE", "dubai" to "AE", "uae" to "AE",
        "qatar" to "QA", "kuwait" to "KW", "oman" to "OM", "bahrain" to "BH",
        "jordan" to "JO", "lebanon" to "LB", "egypt" to "EG",
        "armenia" to "AM", "azerbaijan" to "AZ", "georgia" to "GE",
        "kazakhstan" to "KZ", "uzbekistan" to "UZ", "pakistan" to "PK",
        "afghanistan" to "AF", "india" to "IN", "mumbai" to "IN",
        "china" to "CN", "hong kong" to "HK", "hongkong" to "HK",
        "taiwan" to "TW", "japan" to "JP", "tokyo" to "JP", "osaka" to "JP",
        "korea" to "KR", "seoul" to "KR", "singapore" to "SG",
        "indonesia" to "ID", "malaysia" to "MY", "thailand" to "TH",
        "vietnam" to "VN", "philippines" to "PH",
        "australia" to "AU", "sydney" to "AU", "new zealand" to "NZ",
        "canada" to "CA", "toronto" to "CA", "brazil" to "BR", "saopaulo" to "BR",
        "chile" to "CL", "argentina" to "AR", "mexico" to "MX",
        "south africa" to "ZA", "nigeria" to "NG", "kenya" to "KE",
        "moldova" to "MD", "belarus" to "BY", "cyprus" to "CY", "malta" to "MT",
        "luxembourg" to "LU", "iceland" to "IS",
    )

    fun isoOf(name: String): String {
        val text = name.trim()
        if (text.isEmpty()) return UNKNOWN

        // 1) flag emoji (two regional indicators)
        var first = -1
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            if (cp in 0x1F1E6..0x1F1FF) {
                if (first < 0) {
                    first = cp - 0x1F1E6
                } else {
                    val second = cp - 0x1F1E6
                    if (first != second) return isoFrom(first, second)
                    first = -1
                }
            } else if (cp != 0xFE0F) {
                first = -1
            }
            index += Character.charCount(cp)
        }

        // 2) explicit ISO code: "DE-1.2.3.4", "[NL]", "(US)"
        prefixRegex.find(text)?.groupValues?.getOrNull(1)?.let { code ->
            val upper = code.uppercase(Locale.US)
            if (isoCodes.contains(upper)) return upper
        }
        bracketRegex.find(text)?.groupValues?.getOrNull(1)?.let { code ->
            val upper = code.uppercase(Locale.US)
            if (isoCodes.contains(upper)) return upper
        }

        // 3) country names / cities in plain text
        val lower = text.lowercase(Locale.US)
        for ((needle, iso) in names) {
            if (lower.contains(needle)) return iso
        }
        return UNKNOWN
    }

    fun flag(iso: String): String {
        if (iso.length != 2 || iso == UNKNOWN) return "🏳️"
        val upper = iso.uppercase(Locale.US)
        if (upper[0] !in 'A'..'Z' || upper[1] !in 'A'..'Z') return "🏳️"
        val base = 0x1F1E6
        val chars = charArrayOf(
            (base + (upper[0] - 'A')).toChar(),
            (base + (upper[1] - 'A')).toChar(),
        )
        return String(chars)
    }

    fun name(iso: String, persian: Boolean): String {
        if (iso == UNKNOWN) {
            return if (persian) "سایر" else "Other"
        }
        val display = try {
            Locale("", iso).getDisplayCountry(Locale(if (persian) "fa" else "en"))
        } catch (t: Throwable) {
            ""
        }
        return if (display.isBlank() || display.equals(iso, ignoreCase = true)) iso else display
    }

    private fun isoFrom(first: Int, second: Int): String {
        val chars = charArrayOf(('A' + first), ('A' + second))
        val code = String(chars)
        return if (isoCodes.contains(code)) code else UNKNOWN
    }
}
