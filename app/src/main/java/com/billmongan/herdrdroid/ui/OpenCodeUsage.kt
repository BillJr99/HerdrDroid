package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.UsageAccount
import com.billmongan.herdrdroid.herdr.DAY_WINDOW
import com.billmongan.herdrdroid.herdr.LimitPeriod
import com.billmongan.herdrdroid.herdr.LimitTarget
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.ManualLimit
import com.billmongan.herdrdroid.herdr.ModelPrice
import com.billmongan.herdrdroid.herdr.ModelRef
import com.billmongan.herdrdroid.herdr.OpenCodeUse
import com.billmongan.herdrdroid.herdr.kindDollarsFor
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UseRow
import com.billmongan.herdrdroid.herdr.UseSettings
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.amountText
import com.billmongan.herdrdroid.herdr.isOpenCode
import com.billmongan.herdrdroid.herdr.limitUse
import com.billmongan.herdrdroid.herdr.shortReset
import com.billmongan.herdrdroid.herdr.spendLimitHit
import com.billmongan.herdrdroid.herdr.useAmount
import com.billmongan.herdrdroid.herdr.usePlot
import com.billmongan.herdrdroid.openPanes
import com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS
import com.billmongan.herdrdroid.realOpenCodeReading
import com.billmongan.herdrdroid.saveUseSettings
import com.billmongan.herdrdroid.store.Server
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** The servers with an OpenCode pane, or with a limit the user set for one. */
internal fun AppViewModel.openCodeServers(): List<Server> = if (!showQuotas) emptyList() else
    servers.ifEmpty { listOfNotNull(current) }.filter { s -> openPanes(s.id).any { isOpenCode(it.agent) } || openCodeUsage.settings(s.id).limits.isNotEmpty() }

/** A kind of agent that is open but has no figure at all, with the servers it is on. */
internal data class UnreadAgent(val agent: String, val servers: List<String>, val readable: Boolean)

internal fun AppViewModel.unreadAgents(read: List<UsageAccount>): List<UnreadAgent> = if (!showQuotas) emptyList() else
    servers.ifEmpty { listOfNotNull(current) }.flatMap { s ->
        openPanes(s.id).filter { it.agent != null && !it.isProbe && !isOpenCode(it.agent) }.map { p -> (QuotaProfiles.key(p.agent) ?: p.agent!!.lowercase()) to s.label }
    }.groupBy({ it.first }, { it.second }).filterKeys { key -> read.none { it.agent == key } }.toSortedMap()
        .map { (agent, on) -> UnreadAgent(agent, on.distinct(), QuotaProfiles.forAgent(agent)?.hasPassiveSource == true && !QuotaProfiles.noPlan(agent)) }

@Composable
private fun UsageCard(tag: String, content: @Composable () -> Unit) =
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line), modifier = Modifier.testTag(tag)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }

@Composable
private fun Small(text: String, estimated: Boolean = false, warn: Boolean = false) =
    Text(text, color = if (warn) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp, fontStyle = if (estimated) FontStyle.Italic else FontStyle.Normal)

@Composable
private fun Title(text: String) = Text(text, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)

/**
 * One plain line for an agent with no figure, saying why, never a bare "no usage" (the user, 2.3.5).
 * A free route has no limit and no token reader; an agent with a source has simply not been read; an agent
 * whose only source is the saved report has no report on this server.
 */
internal fun unreadReason(agent: String): String {
    val profile = QuotaProfiles.forAgent(agent)
    return when {
        profile == null && QuotaProfiles.noPlan(agent) -> "A free route: no usage limit, and its token totals are not read here."
        profile == null -> "No usage source is known for this agent yet."
        profile.reportOnly -> "The server has no saved quota report for this agent."
        else -> "No reading yet from its usage source."
    }
}

/** No bar, no line and no 0%: nobody knows this agent's limit. */
@Composable
internal fun UnreadAgentCard(row: UnreadAgent) = UsageCard("unread-${row.agent}") {
    Title(Pane("", "", "", row.agent, Status.UNKNOWN, "", "").agentName)
    Small(row.servers.joinToString(", "))
    Small("Limit unknown")
    Small(unreadReason(row.agent))
}

private fun UseSettings.without(limit: ManualLimit) = copy(limits = limits.filterNot { it.id == limit.id })

/** 2.3.1: one server's OpenCode: its use, the limits the user set, and what the provider said. */
@Composable
internal fun OpenCodeUsageCard(vm: AppViewModel, server: Server) {
    val use = vm.openCodeUsage.of(server.id)
    val settings = vm.openCodeUsage.settings(server.id)
    var editing by remember { mutableStateOf<ManualLimit?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pricing by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val real = vm.realOpenCodeReading(server.id)
    UsageCard("opencode-usage-${server.id}") {
        Title("OpenCode")
        Small(server.label + if (use != null && now - use.at > QUOTA_REPORT_MAX_AGE_MS) " · read ${ago(use.at)}" else "")
        val problem = if (use == null) (if (server.id in vm.openCodeUsage.failed) "No use to read: the server gave no answer." else "Use not read yet.") else use.problem
        if (problem != null) Small(problem)
        else if (use != null) {
            if (use.unread.isNotEmpty()) Small("One of this server's OpenCode logs could not be read, so its use is missing here.", warn = true)
            val day = use.windows[DAY_WINDOW].orEmpty().groupBy { LimitTarget(it.store, it.provider) }
            // An account at its limit may have had no use in the last day.
            val accounts = (day.keys + use.providers.map { LimitTarget(it.store, it.provider) }.filter { t -> spendLimitHit(use, t.anyModel(), null, settings, now) != null }).distinct()
            if (accounts.isEmpty()) Small("No use in the last 24 hours")
            accounts.forEach { account -> AccountUse(use, account, day[account].orEmpty(), settings, now) }
        }
        settings.limits.forEach { limit ->
            key(limit.id) {
                HorizontalDivider(color = Palette.Line)
                LimitRow(use, limit, settings, now, superseded = real != null, edit = { editing = limit }, remove = { vm.saveUseSettings(server.id, settings.without(limit)) })
            }
        }
        if (use != null && problem == null && real == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { adding = true }, modifier = Modifier.testTag("add-limit")) { Text("Set a limit") }
                TextButton(onClick = { pricing = true }, modifier = Modifier.testTag("set-prices")) { Text("Prices") }
            }
        }
    }
    if (use != null && (adding || editing != null)) LimitDialog(editing, limitTargets(use, vm.openPanes(server.id)), close = { adding = false; editing = null }) { made ->
        val old = editing
        vm.saveUseSettings(server.id, if (old == null) settings.copy(limits = settings.limits + made)
            else settings.copy(limits = settings.limits.map { if (it.id == old.id) made else it }))
        adding = false; editing = null
    }
    if (use != null && pricing) PriceDialog(knownModels(use, settings), settings.prices, close = { pricing = false }) { model, price ->
        vm.saveUseSettings(server.id, settings.copy(prices = settings.prices.filterNot { it.ref == model } + listOfNotNull(price)))
        pricing = false
    }
}

private fun LimitTarget.anyModel() = ModelRef(store.orEmpty(), provider.orEmpty(), "")

private fun knownModels(use: OpenCodeUse, settings: UseSettings): List<ModelRef> =
    ((use.windows.values.flatten() + use.series.map { it.row }).map { ModelRef(it.store, it.provider, it.model) } + settings.prices.map { it.ref })
        .distinct().sortedBy { "${it.provider}/${it.model}" }

/** What a limit can be for: each account and model with use, each OpenCode pane's folder, and all of it. */
internal fun limitTargets(use: OpenCodeUse, panes: List<Pane>): List<Pair<LimitTarget, String>> {
    val rows = use.windows.values.flatten() + use.series.map { it.row }
    val accounts = (rows.map { LimitTarget(it.store, it.provider) } + use.providers.map { LimitTarget(it.store, it.provider) }).distinct()
    val models = rows.map { LimitTarget(it.store, it.provider, it.model) }.distinct()
    return accounts.map { it to "Account: ${it.name}" } + models.map { it to "Model: ${it.name}" } +
        panes.filter { isOpenCode(it.agent) && it.cwd.isNotBlank() }.groupBy { it.cwd }.map { (dir, list) ->
            LimitTarget(dir = dir).let { it to "Pane: ${list.joinToString(", ") { p -> p.tabLabel.ifBlank { p.id } }} (every session in its folder)" }
        } + (LimitTarget() to "All of OpenCode on this server")
}

@Composable
private fun AccountUse(use: OpenCodeUse, account: LimitTarget, rows: List<UseRow>, settings: UseSettings, now: Long) {
    Text(account.name, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    spendLimitHit(use, account.anyModel(), null, settings, now)?.let { hit ->
        Small("At limit: the provider said so ${ago(hit.at)}." + hit.until?.let { " It ends at the latest ${shortReset(Instant.ofEpochMilli(it).toString())}." }.orEmpty(), warn = true)
    }
    val tokens = useAmount(rows, LimitUnit.TOKENS, settings)
    val requests = useAmount(rows, LimitUnit.REQUESTS, settings)
    Small("Last 24 hours: ${amountText(tokens.value, LimitUnit.TOKENS)}, ${amountText(requests.value, LimitUnit.REQUESTS)}")
    Dollars(rows, settings)
    rows.groupBy { it.model }.takeIf { it.size > 1 }?.forEach { (_, list) ->
        Small("${LimitTarget(model = list.first().model).name}: ${amountText(list.sumOf { it.tokens }.toDouble(), LimitUnit.TOKENS)}")
    }
    // A pane's limit covers part of an account, so the account's own is still not known.
    if (settings.limits.none { it.target.dir == null && it.target.model == null && it.target.covers(account.anyModel(), null) }) Small("Limit unknown")
    val points = remember(use, account) { usePlot(use, account, null, LimitUnit.TOKENS, settings) }
    val top = points.maxOfOrNull { it.value } ?: 0.0
    if (points.size >= 2 && top > 0) UseChart(points, ofLimit = false, top = top, topLabel = "24-hour use, top ${amountText(top, LimitUnit.TOKENS)}")
    else if (use.cut) Small("Too much use for a chart.")
}

@Composable
private fun Dollars(rows: List<UseRow>, settings: UseSettings) {
    val sum = useAmount(rows, LimitUnit.DOLLARS, settings)
    val kinds = kindDollarsFor(rows, settings)
    if (kinds != null) {
        val (k, allKnown) = kinds
        val total = k.total
        val exact = total == 0.0 && allKnown
        Small(
            (if (exact) "Cost in 24 hours: " else "Estimated cost in 24 hours: ") +
                amountText(total, LimitUnit.DOLLARS) +
                " (input ${amountText(k.input, LimitUnit.DOLLARS)}, cached input ${amountText(k.cachedInput, LimitUnit.DOLLARS)}" +
                ", cache write ${amountText(k.cacheWrite, LimitUnit.DOLLARS)}, output ${amountText(k.output, LimitUnit.DOLLARS)})" +
                if (allKnown) (if (exact) "" else ", from the price table") else "; price not known for some kinds",
            estimated = !exact,
        )
    } else if (!sum.unknown && (sum.value > 0 || sum.estimated)) {
        Small("${amountText(sum.value, LimitUnit.DOLLARS)} in 24 hours" + if (sum.estimated) " (estimated)" else "", sum.estimated)
    } else {
        Small("Price not known for these models; set them under Prices.", warn = true)
    }
}

@Composable
private fun LimitRow(use: OpenCodeUse?, limit: ManualLimit, settings: UseSettings, now: Long, superseded: Boolean, edit: () -> Unit, remove: () -> Unit) {
    val at = limitUse(limit, use, settings, now)
    val sum = at.used
    Column(Modifier.fillMaxWidth().testTag("limit-row"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(limit.label, color = Palette.Ink, fontSize = 14.sp)
        Small("Limit set by you" + if (limit.hold) " · holds the panes it covers at 95%" else "")
        if (superseded) Small("OpenCode now reports its own limit, and that one is used. You can remove yours.")
        else {
            val percent = at.percent
            when {
                sum == null -> Small("Use not read yet")
                percent == null -> Small("Use in dollars unknown")
                else -> Small("${quotaPercent(percent)} used: ${amountText(sum.value, limit.unit)}" + if (sum.estimated) " (estimated)" else "", sum.estimated, warn = percent >= 80)
            }
            sum?.unpriced?.takeIf { it.isNotEmpty() }?.let { Small("No price for ${it.joinToString(", ")}, so its use is not counted. Set it under Prices.", warn = true) }
            Small(limit.resetsAt(now)?.let { "Resets ${shortReset(Instant.ofEpochMilli(it).toString())}" } ?: "Rolling: use stops counting when it is ${periodText(limit)} old")
            val points = remember(use, limit, settings) { use?.let { usePlot(it, limit.target, limit, limit.unit, settings) }.orEmpty() }
            if (percent != null && points.size >= 2) UseChart(points, reset = limit.resetsAt(now), start = limit.startsAt(now))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!superseded) TextButton(onClick = edit, modifier = Modifier.semantics { contentDescription = "Edit ${limit.label}" }) { Text("Edit") }
            TextButton(onClick = remove, modifier = Modifier.semantics { contentDescription = "Remove ${limit.label}" }) { Text(if (superseded) "Remove my limit" else "Remove") }
        }
    }
}

private fun periodText(limit: ManualLimit) = "${limit.every} ${limit.period.one}" + if (limit.every == 1) "" else "s"

/** A number as typed: "10", "2.5", "200,000"; null when it isn't one. */
internal fun typedNumber(text: String): Double? = text.trim().removePrefix("$").replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

/** The limit the form describes, or what is wrong with it. [date] and [time] count only when it does not [rolls]. */
internal fun limitFromForm(
    target: LimitTarget?, amount: String, unit: LimitUnit, every: String, period: LimitPeriod,
    rolls: Boolean, date: String, time: String, hold: Boolean, zone: ZoneId = ZoneId.systemDefault(),
): Pair<ManualLimit?, String?> {
    if (target == null) return null to "Choose what the limit is for."
    val sum = typedNumber(amount)?.takeIf { it > 0 } ?: return null to "Type an amount above 0."
    val length = every.trim().toIntOrNull()?.takeIf { it >= 1 } ?: return null to "Type how long the period is, as a whole number."
    val days = length.toLong() * when (period) { LimitPeriod.HOURS -> 1L; LimitPeriod.DAYS -> 24L; LimitPeriod.WEEKS -> 168L; LimitPeriod.MONTHS -> 730L } / 24
    if (days > 366) return null to "The period can be at most a year."
    val anchor = if (rolls) null else {
        val day = runCatching { LocalDate.parse(date.trim()) }.getOrNull() ?: return null to "Type the day of a reset as 2026-12-31."
        val clock = runCatching { LocalTime.parse(time.trim().padStart(5, '0')) }.getOrNull() ?: return null to "Type the time of a reset as 17:30."
        LocalDateTime.of(day, clock)
    }
    // A new id each time: the use read for the old limit must not count for this one.
    return ManualLimit(UUID.randomUUID().toString(), target, sum, unit, length, period, anchor, zone.id, hold) to null
}

@Composable
private fun Field(value: String, label: String, tag: String, onChange: (String) -> Unit) =
    OutlinedTextField(value, { onChange(it.take(40)) }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag(tag))

@Composable
private fun Toggle(text: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag).toggleable(value = on, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }

@Composable
private fun LimitDialog(old: ManualLimit?, targets: List<Pair<LimitTarget, String>>, close: () -> Unit, save: (ManualLimit) -> Unit) {
    // A target with no use now is still the limit's own.
    val choices = targets + listOfNotNull(old?.target?.takeIf { t -> targets.none { it.first == t } }?.let { it to it.name })
    var target by remember { mutableStateOf(old?.target) }
    var amount by remember { mutableStateOf(old?.amount?.toBigDecimal()?.stripTrailingZeros()?.toPlainString().orEmpty()) }
    var unit by remember { mutableStateOf(old?.unit ?: LimitUnit.DOLLARS) }
    var every by remember { mutableStateOf((old?.every ?: 24).toString()) }
    var period by remember { mutableStateOf(old?.period ?: LimitPeriod.HOURS) }
    var rolls by remember { mutableStateOf(old == null || old.anchor == null) }
    var date by remember { mutableStateOf((old?.anchor?.toLocalDate() ?: LocalDate.now().plusDays(1)).toString()) }
    var time by remember { mutableStateOf((old?.anchor?.toLocalTime() ?: LocalTime.MIDNIGHT).toString()) }
    var hold by remember { mutableStateOf(old?.hold == true) }
    var wrong by remember { mutableStateOf<String?>(null) }
    FieldDialog(
        onDismissRequest = close,
        title = { Text(if (old == null) "Set a limit" else "Edit the limit") },
        text = {
            ChoiceMenu(choices.firstOrNull { it.first == target }?.second ?: "What is it for?", "Choose what the limit is for", "limit-target",
                choices.mapIndexed { i, c -> "$i" to c.second }) { target = choices[it.toInt()].first }
            Field(amount, "Amount", "limit-amount") { amount = it }
            ChoiceMenu(unit.name.lowercase().replaceFirstChar { it.uppercase() }, "Choose the unit", "limit-unit",
                LimitUnit.entries.map { it.name to it.name.lowercase().replaceFirstChar { c -> c.uppercase() } }) { unit = LimitUnit.valueOf(it) }
            if (unit == LimitUnit.TOKENS) Small("Counts input, output, reasoning and cache tokens.")
            Field(every, "Period: how many", "limit-every") { every = it }
            ChoiceMenu(period.one.replaceFirstChar { it.uppercase() } + "s", "Choose hours, days, weeks or months", "limit-period",
                LimitPeriod.entries.map { it.name to it.one.replaceFirstChar { c -> c.uppercase() } + "s" }) { period = LimitPeriod.valueOf(it) }
            Toggle("Rolling", rolls, "limit-rolls") { rolls = it }
            if (rolls) Small("Counts the use of the period before now.")
            else {
                Field(date, "Day of a reset (2026-12-31)", "limit-date") { date = it }
                Field(time, "Time of that reset (17:30)", "limit-time") { time = it }
                Small("The other resets follow it, one period apart.")
            }
            Toggle("Hold the panes at this limit", hold, "limit-hold") { hold = it }
            Small("Off: the app only warns. On: at 95% it marks the panes Held, and notices skip them.")
            wrong?.let { Small(it, warn = true) }
        },
        confirmButton = {
            TextButton(onClick = {
                val (limit, why) = limitFromForm(target, amount, unit, every, period, rolls, date, time, hold)
                wrong = why
                limit?.let(save)
            }, modifier = Modifier.testTag("limit-save")) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** The price the form describes, or what is wrong. [fields]: input, output, cache read, cache write, then the size and the same four above it. */
internal fun priceFromForm(model: ModelRef, fields: List<String>): Pair<ModelPrice?, String?> {
    val usual = fields.take(4).map { typedNumber(it) ?: return null to "Type the four prices. Type 0 for one that is free." }
    val high = fields.drop(5).map { if (it.isBlank()) null else typedNumber(it) ?: return null to "A price for long prompts is not a number." }
    val above = if (fields[4].isBlank()) null else typedNumber(fields[4])?.toLong()?.takeIf { it > 0 } ?: return null to "The prompt size is not a number."
    if (above == null && high.any { it != null }) return null to "Type the prompt size the higher prices start at."
    return ModelPrice(model.store, model.provider, model.model, usual[0], usual[1], usual[2], usual[3], above, high[0], high[1], high[2], high[3]) to null
}

@Composable
private fun PriceDialog(models: List<ModelRef>, prices: List<ModelPrice>, close: () -> Unit, save: (ModelRef, ModelPrice?) -> Unit) {
    fun typed(p: ModelPrice?): List<String> {
        fun t(v: Double?) = v?.toBigDecimal()?.stripTrailingZeros()?.toPlainString().orEmpty()
        return listOf(t(p?.input), t(p?.output), t(p?.cacheRead), t(p?.cacheWrite), p?.above?.toString().orEmpty(), t(p?.inputAbove), t(p?.outputAbove), t(p?.cacheReadAbove), t(p?.cacheWriteAbove))
    }
    var model by remember { mutableStateOf(models.singleOrNull()) }
    var fields by remember { mutableStateOf(typed(prices.firstOrNull { it.ref == model })) }
    var wrong by remember { mutableStateOf<String?>(null) }
    fun name(m: ModelRef) = LimitTarget(m.store, null, "${m.provider}/${m.model}").name
    FieldDialog(
        onDismissRequest = close,
        title = { Text("Prices") },
        text = {
            Small("Dollars for a million tokens. Dollars worked out from your prices are estimates.")
            if (models.isEmpty()) Small("No model has been used in the time the app read.")
            else ChoiceMenu(model?.let(::name) ?: "Which model?", "Choose the model", "price-model", models.mapIndexed { i, m -> "$i" to name(m) }) { i ->
                model = models[i.toInt()]
                fields = typed(prices.firstOrNull { it.ref == model })
                wrong = null
            }
            if (model != null) PRICE_FIELDS.forEachIndexed { i, label ->
                if (i == 4) Small("Some models cost more for long prompts. Leave the rest blank if this one does not.")
                Field(fields[i], label, "price-$i") { v -> fields = fields.mapIndexed { k, old -> if (k == i) v else old } }
            }
            model?.takeIf { m -> prices.any { it.ref == m } }?.let { m -> TextButton(onClick = { save(m, null) }) { Text("Remove this price") } }
            wrong?.let { Small(it, warn = true) }
        },
        confirmButton = {
            TextButton(enabled = model != null, onClick = {
                val m = model ?: return@TextButton
                val (price, why) = priceFromForm(m, fields)
                wrong = why
                price?.let { save(m, it) }
            }, modifier = Modifier.testTag("price-save")) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

private val PRICE_FIELDS = listOf(
    "Input", "Output", "Cache read", "Cache write", "Higher price above this many prompt tokens",
    "Input, long prompt", "Output, long prompt", "Cache read, long prompt", "Cache write, long prompt",
)
