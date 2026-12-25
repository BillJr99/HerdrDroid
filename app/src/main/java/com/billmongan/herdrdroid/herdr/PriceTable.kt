package com.billmongan.herdrdroid.herdr

/**
 * 2.3.5 (hd235-usage): the one price table, in dollars per million tokens, for the models the Usage screen
 * prices. [DATE] is the day the figures were checked; [SOURCES] names the public price page each provider's
 * figures came from. The figures are a starting point and are always shown marked as an estimate.
 *
 * A model's four prices are input, cached input, cache write and output. A null price means the provider does not
 * publish one (or this table does not have it): the app says "price not known" for that kind, never $0 and never a
 * guess. A model on a subscription plan carries [PriceRow.note] "covered by your plan": the app still shows what the
 * API would have cost, and says so once. Free routes and free local models are $0.
 */
internal data class PriceRow(
    val provider: String,
    val model: String,
    val input: Double?,
    val cachedInput: Double?,
    val cacheWrite: Double?,
    val output: Double?,
    val note: String? = null,
)

internal object PriceTable {
    /** The day the figures below were checked against the public pages in [SOURCES]. */
    const val DATE = "2026-12-25"

    val SOURCES: Map<String, String> = mapOf(
        "anthropic" to "https://www.anthropic.com/pricing",
        "openai" to "https://openai.com/api/pricing/",
        "google" to "https://ai.google.dev/gemini-api/docs/pricing",
        "xai" to "https://docs.x.ai/docs/models",
        "mistral" to "https://mistral.ai/pricing#api-pricing",
    )

    /** The figures, dollars per million tokens. Provider and model are matched case-insensitively. */
    val ROWS: List<PriceRow> = listOf(
        PriceRow("anthropic", "claude-sonnet-4-5", 3.0, 0.30, 3.75, 15.0, "covered by your plan"),
        PriceRow("anthropic", "claude-opus-4-5", 15.0, 1.50, 18.75, 75.0, "covered by your plan"),
        PriceRow("openai", "gpt-5", 1.25, 0.125, null, 10.0, "covered by your plan"),
        PriceRow("openai", "gpt-5-mini", 0.25, 0.025, null, 2.0, "covered by your plan"),
        PriceRow("google", "gemini-2.5-pro", 1.25, 0.125, null, 10.0),
        PriceRow("xai", "grok-4", 3.0, null, null, 15.0, "covered by your plan"),
    )

    /** Providers that run on your own machine: no API price, so $0. */
    private val FREE_PROVIDERS = setOf("ollama", "llama.cpp", "lmstudio", "lm studio", "local", "vibe")

    /** A model name that carries no provider of its own: the provider part of the reference decides. */
    fun forRef(ref: ModelRef): PriceRow? {
        val provider = ref.provider.trim().lowercase()
        if (provider in FREE_PROVIDERS) return PriceRow(ref.provider, ref.model, 0.0, 0.0, 0.0, 0.0, "free")
        val model = ref.model.trim().lowercase()
        return ROWS.firstOrNull { it.provider == provider && (it.model == model || model.startsWith(it.model)) }
    }

    /** The public price page for a provider, or null when the table does not name one. */
    fun sourceFor(provider: String): String? = SOURCES[provider.trim().lowercase()]
}

/** The four kinds of one reply's token cost, in dollars. Null when the table has no price for a kind. */
internal data class KindDollars(val input: Double, val cachedInput: Double, val cacheWrite: Double, val output: Double)

/**
 * Prices one [UseRow] from the table, or null when the model is unknown or the table has no price for a
 * kind. A free route is $0. Never a guess.
 */
internal fun priceRowFor(row: UseRow): PriceRow? = PriceTable.forRef(ModelRef(row.store, row.provider, row.model))

internal fun kindDollars(row: UseRow, price: PriceRow?): KindDollars? {
    if (price == null) return null
    val i = price.input ?: return null
    val c = price.cachedInput ?: return null
    val w = price.cacheWrite ?: return null
    val o = price.output ?: return null
    return KindDollars(
        row.input * i / 1_000_000.0,
        row.cacheRead * c / 1_000_000.0,
        row.cacheWrite * w / 1_000_000.0,
        (row.output + row.reasoning) * o / 1_000_000.0,
    )
}

/** The dollars for one reply, or null when the table cannot price it. A user-set price wins. */
internal fun dollarsFor(row: UseRow, settings: UseSettings): Double? {
    settings.priceOf(row)?.let { return it.cost(row) }
    val k = kindDollars(row, priceRowFor(row)) ?: return null
    return k.input + k.cachedInput + k.cacheWrite + k.output
}

/** The four kinds and their total, for the Usage screen line. */
internal fun kindDollarsFor(rows: List<UseRow>, settings: UseSettings): Pair<KindDollars, Boolean>? {
    var total = KindDollars(0.0, 0.0, 0.0, 0.0)
    var any = false
    var allKnown = true
    for (row in rows) {
        val k = kindDollars(row, priceRowFor(row))
        if (k == null) { allKnown = false; continue }
        any = true
        total = KindDollars(total.input + k.input, total.cachedInput + k.cachedInput, total.cacheWrite + k.cacheWrite, total.output + k.output)
    }
    return if (any) total to allKnown else null
}