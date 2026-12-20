package org.beyondmaps.core

import java.text.Normalizer
import java.util.Locale

/** Text from a service, safe to show: no control characters, no space around; null when nothing is left. */
fun String?.clean(): String? = this?.filterNot { it.isISOControl() }?.trim()?.takeIf { it.isNotEmpty() }

/** `Café de l'Hôtel` → `cafe de l hotel`: for comparing names written by different hands. */
fun String.folded(): String =
    Normalizer.normalize(this, Normalizer.Form.NFD)
        .replace(MARKS, "")
        .lowercase(Locale.ROOT)
        .replace("œ", "oe").replace("æ", "ae").replace("ß", "ss")
        .replace(NOT_WORD, " ")
        .trim()

private val MARKS = Regex("\\p{M}+")
private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

/** `LYON PART-DIEU` → `Lyon Part-Dieu`: some networks write their signs in capitals. Short words (`CHU`, `ZI`) stay. */
fun String.calm(): String {
    val letters = filter { it.isLetter() }
    if (letters.length < 5) return this
    val whole = letters.none { it.isLowerCase() }
    return WORD.replace(this) { m ->
        val w = m.value
        when {
            w in INITIALS -> w
            whole && m.range.first > 0 && w in SMALL -> w.lowercase()
            (whole && w in SAINTS) || w.length >= (if (whole) 4 else 5) && w.none { it.isLowerCase() } -> w.lowercase().replaceFirstChar { it.uppercase() }
            else -> w
        }
    }
}

private val WORD = Regex("[\\p{L}'’]+")
private val SMALL = setOf("DE", "DU", "DES", "LA", "LE", "LES", "ET", "SUR", "AU", "AUX", "EN")
private val INITIALS = setOf("SNCF", "RATP", "IKEA", "FNAC", "CROUS", "CPAM", "EHPAD", "INSEE", "URSSAF", "CHRU", "ESSEC", "HLM", "UGC")
private val SAINTS = setOf("ST", "STE")

/** Two letters for a country code of two or three (`FRA` → `FR`). */
fun countryCode(code: String?): String? {
    val c = code.clean()?.uppercase(Locale.ROOT) ?: return null
    return if (c.length == 3) ALPHA3[c] ?: c else c
}

private val ALPHA3: Map<String, String> by lazy {
    Locale.getISOCountries().mapNotNull { two ->
        runCatching { Locale.Builder().setRegion(two).build().isO3Country to two }.getOrNull()
    }.toMap()
}
