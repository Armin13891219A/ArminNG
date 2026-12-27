package app.subscanner.android.core

import java.util.Locale

/**
 * Bilingual country search matcher supporting Persian names (with Arabic/Persian letter & ZWNJ
 * normalization), English names, ISO-2/ISO-3 codes, and common aliases (e.g., "آمریکا" -> US).
 */
object CountryMatcher {

    private val ALIASES_BY_CODE: Map<String, List<String>> = mapOf(
        "US" to listOf("united states", "usa", "u.s.a", "u.s", "america", "آمریکا", "امریکا", "ایالات متحده", "یو اس", "یواس", "امریکن"),
        "GB" to listOf("united kingdom", "uk", "england", "britain", "great britain", "انگلیس", "انگلستان", "بریتانیا", "یو کی"),
        "DE" to listOf("germany", "deutschland", "آلمان", "المان", "ژرمن"),
        "NL" to listOf("netherlands", "holland", "هلند", "نیدرلند"),
        "FR" to listOf("france", "فرانسه"),
        "SE" to listOf("sweden", "سوئد", "سوید"),
        "FI" to listOf("finland", "فنلاند"),
        "CH" to listOf("switzerland", "swiss", "سوئیس", "سوییس", "سویس"),
        "CA" to listOf("canada", "کانادا"),
        "JP" to listOf("japan", "ژاپن"),
        "SG" to listOf("singapore", "سنگاپور"),
        "TR" to listOf("turkey", "turkiye", "ترکیه"),
        "PL" to listOf("poland", "لهستان"),
        "AT" to listOf("austria", "اتریش"),
        "BE" to listOf("belgium", "بلژیک"),
        "IT" to listOf("italy", "ایتالیا"),
        "ES" to listOf("spain", "اسپانیا"),
        "PT" to listOf("portugal", "پرتغال"),
        "IE" to listOf("ireland", "ایرلند"),
        "DK" to listOf("denmark", "دانمارک"),
        "NO" to listOf("norway", "نروژ"),
        "CZ" to listOf("czech", "czechia", "چک"),
        "RO" to listOf("romania", "رومانی"),
        "BG" to listOf("bulgaria", "بلغارستان"),
        "HU" to listOf("hungary", "مجارستان"),
        "UA" to listOf("ukraine", "اوکراین"),
        "RU" to listOf("russia", "روسیه"),
        "IL" to listOf("israel", "اسرائیل", "اسراییل"),
        "AE" to listOf("uae", "emirates", "dubai", "united arab emirates", "امارات", "دبی", "دوبی"),
        "IN" to listOf("india", "هند", "هندوستان"),
        "HK" to listOf("hong kong", "hongkong", "هنگ کنگ", "هنگکنگ"),
        "KR" to listOf("south korea", "korea", "کره", "کره جنوبی"),
        "TW" to listOf("taiwan", "تایوان"),
        "AU" to listOf("australia", "استرالیا"),
        "NZ" to listOf("new zealand", "نیوزیلند", "زلاند نو"),
        "BR" to listOf("brazil", "برزیل"),
        "MX" to listOf("mexico", "مکزیک"),
        "AR" to listOf("argentina", "آرژانتین", "ارژانتین"),
        "GR" to listOf("greece", "یونان"),
        "LU" to listOf("luxembourg", "لوکزامبورگ"),
        "SK" to listOf("slovakia", "اسلواکی"),
        "SI" to listOf("slovenia", "اسلوونی"),
        "EE" to listOf("estonia", "استونی"),
        "LV" to listOf("latvia", "لتونی"),
        "LT" to listOf("lithuania", "لیتوانی"),
        "IS" to listOf("iceland", "ایسلند"),
        "MD" to listOf("moldova", "مولداوی"),
        "RS" to listOf("serbia", "صربستان"),
        "KZ" to listOf("kazakhstan", "قزاقستان"),
        "AZ" to listOf("azerbaijan", "آذربایجان", "اذربایجان"),
        "AM" to listOf("armenia", "ارمنستان"),
        "GE" to listOf("georgia", "گرجستان"),
        "IR" to listOf("iran", "ایران"),
        "ZA" to listOf("south africa", "آفریقای جنوبی", "افریقای جنوبی"),
        "ID" to listOf("indonesia", "اندونزی"),
        "TH" to listOf("thailand", "تایلند"),
        "VN" to listOf("vietnam", "ویتنام"),
        "MY" to listOf("malaysia", "مالزی"),
        "PH" to listOf("philippines", "فیلیپین"),
        "CL" to listOf("chile", "شیلی"),
        "CO" to listOf("colombia", "کلمبیا"),
        "EG" to listOf("egypt", "مصر"),
        "SA" to listOf("saudi", "saudi arabia", "عربستان"),
        "QA" to listOf("qatar", "قطر"),
        "BH" to listOf("bahrain", "بحرین"),
        "KW" to listOf("kuwait", "کویت"),
        "OM" to listOf("oman", "عمان"),
        "BD" to listOf("bangladesh", "بنگلادش"),
        "PK" to listOf("pakistan", "پاکستان"),
        "CN" to listOf("china", "چین"),
    )

    fun normalize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw.lowercase(Locale.US)) {
            when (ch) {
                'آ', 'أ', 'إ', 'ٱ' -> sb.append('ا')
                'ي', 'ى' -> sb.append('ی')
                'ك' -> sb.append('ک')
                'ة' -> sb.append('ه')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ی')
                '\u200C', '\u200B', '\u064B', '\u064C', '\u064D', '\u064E', '\u064F', '\u0650', '\u0651', '\u0652' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString().trim().replace(Regex("\\s+"), " ")
    }

    fun matches(query: String, code: String, countryName: String): Boolean {
        val nq = normalize(query)
        if (nq.isEmpty()) return true
        val normCode = normalize(code).let { if (it == "uk") "gb" else it }
        val normName = normalize(countryName)
        if (normCode.contains(nq) || normName.contains(nq)) return true
        val aliases = ALIASES_BY_CODE[code.trim().uppercase(Locale.US).let { if (it == "UK") "GB" else it }]
            ?: return false
        return aliases.any { normalize(it).contains(nq) || nq.contains(normalize(it)) && normalize(it).length >= 2 }
    }
}
