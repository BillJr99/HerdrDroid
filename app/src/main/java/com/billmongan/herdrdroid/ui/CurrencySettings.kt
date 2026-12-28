package com.billmongan.herdrdroid.ui

import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.providerusage.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Currency
import java.util.Locale

internal val LocalCosts = compositionLocalOf { CostDisplay() }

@Composable
internal fun currentCosts(vm: AppViewModel): CostDisplay {
    val prefs = vm.prefs
    val target = prefs.currencyCode
    val needed = target != "USD" || vm.providerUsages.values.any { source ->
        source.usage.rows.any { it.unit in costUnits && it.unit != target && it.value != null }
    }
    var rates by remember(vm) { mutableStateOf<ExchangeRates?>(null) }
    var offline by remember(vm) { mutableStateOf(false) }
    LaunchedEffect(needed, vm.foreground) {
        if (!needed || !vm.foreground) return@LaunchedEffect
        while (true) {
            val cached = prefs.rateTable
            val previous = withContext(Dispatchers.IO) { readRates(cached) }
            val today = LocalDate.now(ZoneOffset.UTC)
            rates = previous?.takeUnless { it.day.isBefore(today.minusDays(7)) }
            val age = System.currentTimeMillis() - prefs.rateCheckedAt
            if (rates == null || age !in 0L until 3_600_000L) {
                val update = withContext(Dispatchers.IO) {
                    runCatching { fetchRates().let { it to requireNotNull(readRates(it)) } }.getOrNull()
                }
                offline = update == null || update.second.day.isBefore(today.minusDays(7)) ||
                    previous != null && update.second.day.isBefore(previous.day)
                if (!offline && update != null) {
                    rates = update.second
                    prefs.saveRates(update.first)
                }
            } else offline = false
            delay(if (offline) 900_000L else 3_600_000L - (System.currentTimeMillis() - prefs.rateCheckedAt).coerceIn(0L, 3_599_999L))
        }
    }
    return CostDisplay(target, rates, costUnits.associateWith { prefs.manualRate(it, target) }, offline, prefs.dayFirst)
}

@Composable
internal fun CurrencySettings(vm: AppViewModel) {
    val costs = LocalCosts.current
    val prefs = vm.prefs
    val target = prefs.currencyCode
    val codes = remember {
        Currency.getAvailableCurrencies().filter { it.defaultFractionDigits >= 0 }.sortedBy { it.currencyCode }
            .map { it.currencyCode to (it.currencyCode + " · " + it.getDisplayName(Locale.US)) }
    }
    Section("Display currency") {
        ChoiceMenu(target, "Display currency", "display-currency", codes) { prefs.currencyCode = it }
        Text("Costs use ECB reference rates when available. Only the rate table is requested. Prices and limits stay in their original units.", color = Palette.Muted, fontSize = 13.sp)
        for (from in costUnits - target) {
            val manual = prefs.manualRate(from, target)
            val source = costs.source(from)
            if (source != null) Text("$from to $target · $source", color = Palette.Muted, fontSize = 13.sp)
            if (costs.offline || source == null || manual.isNotBlank()) {
                OutlinedTextField(manual, { if (it.length <= 24) prefs.setManualRate(from, target, it) },
                    label = { Text("Fallback · $target per 1 $from") }, singleLine = true,
                    isError = manual.isNotBlank() && validRate(manual) == null)
            }
        }
        Text("Use a positive decimal such as 0.92. Clear the field to forget a rate. Without a rate, costs keep their original currency.", color = Palette.Muted, fontSize = 13.sp)
    }
}
