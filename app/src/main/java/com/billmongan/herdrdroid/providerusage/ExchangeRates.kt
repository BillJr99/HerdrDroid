package com.billmongan.herdrdroid.providerusage

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.net.URL
import java.time.LocalDate
import java.util.Currency
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import org.xmlpull.v1.XmlPullParser

internal val costUnits = setOf("USD", "EUR", "CNY")

/** The ECB quotes units per euro in one dated table. Never combine different days. */
internal data class ExchangeRates(val day: LocalDate, val units: Map<String, BigDecimal>) {
    fun rate(from: String, to: String): BigDecimal? {
        val source = units[from] ?: return null
        return units[to]?.divide(source, MathContext.DECIMAL128)
    }
}

internal fun validRate(text: String): BigDecimal? =
    text.takeIf { it.length <= 24 && it.matches(Regex("""[0-9]+(?:\.[0-9]+)?""")) }
        ?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }

internal fun readRates(xml: String, today: LocalDate = LocalDate.now(java.time.ZoneOffset.UTC)): ExchangeRates? = runCatching {
    require(xml.length in 1..65536 && "<!" !in xml)
    val parser = android.util.Xml.newPullParser()
    parser.setInput(xml.reader())
    val units = mutableMapOf("EUR" to BigDecimal.ONE)
    var day: LocalDate? = null
    var depth = -1
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.eventType == XmlPullParser.END_TAG && parser.depth == depth) depth = -1
        if (parser.eventType != XmlPullParser.START_TAG || parser.name != "Cube") continue
        val date = parser.getAttributeValue(null, "time")
        if (date != null) {
            require(day == null)
            day = LocalDate.parse(date)
            require(!day.isAfter(today))
            depth = parser.depth
        }
        val code = parser.getAttributeValue(null, "currency") ?: continue
        require(depth > 0 && parser.depth == depth + 1 && code.matches(Regex("[A-Z]{3}")))
        val rate = requireNotNull(validRate(parser.getAttributeValue(null, "rate").orEmpty()))
        require(units.put(code, rate) == null)
    }
    require("USD" in units)
    ExchangeRates(requireNotNull(day), units)
}.getOrNull()

internal fun fetchRates(): String {
    val connection = URL("https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml").openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        connection.instanceFollowRedirects = false
        check(connection.responseCode == 200)
        return connection.inputStream.bufferedReader().use { reader ->
            val buffer = CharArray(65537)
            var n = 0
            while (n < buffer.size) {
                val count = reader.read(buffer, n, buffer.size - n)
                if (count < 0) break
                n += count
            }
            check(n < buffer.size)
            String(buffer, 0, n)
        }
    } finally {
        connection.disconnect()
    }
}

/** Display only. Prices, budgets and guard thresholds remain in their source units. */
internal data class CostDisplay(
    val target: String = "USD",
    val rates: ExchangeRates? = null,
    val manual: Map<String, String> = emptyMap(),
    val offline: Boolean = false,
    val dayFirst: Boolean = false,
) {
    fun source(from: String): String? {
        if (from == target || from !in costUnits) return null
        val lookup = rates?.rate(from, target)
        if ((offline || lookup == null) && validRate(manual[from].orEmpty()) != null) return "manual"
        if (lookup == null) return null
        val format = java.time.format.DateTimeFormatter.ofPattern(if (dayFirst) "EEE dd/MM" else "EEE MM/dd", Locale.US)
        return (if (offline) "cached ECB " else "ECB ") + format.format(requireNotNull(rates).day)
    }

    fun estimate(value: Double, from: String): String? {
        val origin = source(from) ?: return null
        if (!value.isFinite()) return null
        val factor = if (origin == "manual") validRate(manual[from].orEmpty()) else rates?.rate(from, target)
        val amount = BigDecimal.valueOf(value).multiply(factor ?: return null)
        val digits = Currency.getInstance(target).defaultFractionDigits.coerceIn(0, 4)
        val rounded = amount.setScale(digits, RoundingMode.HALF_UP)
        val shown = if (amount.signum() != 0 && rounded.signum() == 0) {
            (if (amount.signum() < 0) "> −" else "< ") + BigDecimal.ONE.movePointLeft(digits).toPlainString()
        } else rounded.toPlainString()
        return "Est. $target $shown · $origin"
    }
}
