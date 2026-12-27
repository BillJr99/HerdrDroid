package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screens captured from each agent's usage command, trimmed to the parts that matter. */
class QuotaTest {
    private fun one(items: List<QuotaItem>, label: String) = items.single { it.label == label }

    @Test fun claude() {
        val s = """
   Current week (all models)
   █████████████████████████                          50% used
   Resets Nov 12, 2:59am (America/New_York)

   Current week (Fable)
   █████████████                                      26% used
   Resets Nov 12, 2:59am (America/New_York)

   100% Give "fork" subagents a cheaper model
   91%  Start fresh when you switch tasks · run /clear

   Subagents               % of usage
   fork                           16%

   Usage credits
                                                      0% used
   ${'$'}0.00 / ${'$'}200.00 spent · Resets Dec 1 (America/New_York)
"""
        val items = parseQuota(s)
        assertEquals(3, items.size)
        assertEquals(50.0, one(items, "Current week (all models)").usedPercent, 0.01)
        assertEquals("Nov 12, 2:59am", one(items, "Current week (all models)").resets)
        assertEquals("Dec 1", one(items, "Usage credits").resets)
    }

    @Test fun codex() {
        val s = """
  Model:               GPT (reasoning low)
  Weekly limit:        [████████████████████] 100% left (resets 6:04 AM on 18 Nov)
  Context window:      [████████████████████] 95% left (12K used / 258K)
  Credits:             2013 credits
"""
        val items = parseQuota(s)
        assertEquals(1, items.size)
        assertEquals(0.0, one(items, "Weekly limit").usedPercent, 0.01)
        assertEquals("6:04 AM on 18 Nov", one(items, "Weekly limit").resets)
    }

    @Test fun copilot() {
        val items = parseQuota("""
   Active account/provider usage
   Plan       ■■■■■■■■■■■■■■■■■■■■ 0% used
              0 / 1,500 AIC
""")
        assertEquals(listOf("Plan"), items.map { it.label })
    }

    @Test fun grok() {
        val items = parseQuota("""
                       │  Weekly limit (SuperGrok)                                                          │
                       │  ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░  0%                                                │
                       │  Resets: November 17, 12:44                                                        │
""")
        assertEquals(1, items.size)
        assertEquals("Weekly limit (SuperGrok)", items[0].label)
        assertEquals("November 17, 12:44", items[0].resets)
    }

    @Test fun antigravity() {
        val items = parseQuota("""
CLAUDE AND GPT MODELS
  Models within this group: Claude Opus, Claude Sonnet, GPT-OSS
  Weekly Limit Remaining
    [██████████████████████████████████████████████████] 80.00%
    Quota available
  Five Hour Limit Remaining
    [██████████████████████████████████████████████████] 100.00%
    Quota available
GEMINI 4 ARGON
  Gemini 4 Argon Weekly Limit
    [██████████████████████████████████████████████████] 100.00%
    Quota available
""", bareMeansLeft = true)
        assertEquals(3, items.size)
        assertEquals(20.0, one(items, "Claude and GPT Models · Weekly Limit Remaining").usedPercent, 0.01)
        assertEquals(0.0, one(items, "Gemini 4 Argon Weekly Limit").usedPercent, 0.01)
    }

    @Test fun hermes() {
        val items = parseQuota("""
Nous Rate Limits (captured just now):

  Requests/min [██░░░░░░░░] 12.3%  12/100 used  (88 left, resets in 30s)
  ⚠ requests at 85% — resets in 2m
""")
        assertEquals(1, items.size)
        assertEquals(12.3, items[0].usedPercent, 0.01)
        assertEquals("30s", items[0].resets)
    }

    @Test fun piFooterIsNotAQuota() {
        assertTrue(parseQuota("0.0%/128k (auto)      (compat-llmproxy) llmproxy/flagship__free").isEmpty())
    }

    @Test fun profilesByAgent() {
        assertEquals("agy", QuotaProfiles.key("Antigravity"))
        assertEquals(null, QuotaProfiles.key("opencode"))
        assertEquals(null, QuotaProfiles.key(null))
    }

    /** Grok draws its box over the conversation; the text to its left must not leak into labels. */
    @Test fun grokOverConversation() {
        val items = parseQuota("""
                       │─────────────────────────────────────────────────────────────────────────────────────│
     Worked for 12s    │  Weekly limit (SuperGrok)                                                           │
                       │                                                                                     │
                       │  ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░  0%                                                 │
     ❯ A long line of t│  Resets: November 17, 12:44                                                         │ally         8:59
       keeps 50% going │                                                                                     │only an
                       │  Credits: ${'$'}100.00                                                              │ reset
""")

        assertEquals(1, items.size)
        assertEquals("Weekly limit (SuperGrok)", items[0].label)
        assertEquals(0.0, items[0].usedPercent, 0.01)
        assertEquals("November 17, 12:44", items[0].resets)
    }

    /** Hermes's real /usage, with its status-bar footer, which is not a limit. */
    @Test fun hermesAccountLimits() {
        val items = parseQuota("""
  Current context:  123,055 / 500,000 (25%)
  Messages:         185

  📈 Account limits
  Provider: openai-codex (Prolite)
  Weekly: 100% remaining (0% used) • resets in 6d 21h (2026-11-18 06:04 EST)
  You have 2 resets banked - use /usage reset to activate
 ☤ gpt │ ~124K/500K │ [██░░░░░░░░] ~25% │ ◎ 99.8% │ ◷ 6.0s │ ↑ 25 t/s │ 3.0d │ ⏲ 27s │ ✓ 1
""")
        assertEquals(listOf("Weekly"), items.map { it.label })
        assertEquals(0.0, items[0].usedPercent, 0.01)
        assertEquals("6d 21h", items[0].resets)
    }

    /**
     * Hermes's footer since mid-November 2026 uses " · " between its fields. Its bar is the context
     * window (422K of 500K tokens), not a usage limit (seen as "84%" on the Hermes card, 2026-11-16).
     */
    @Test fun hermesDotFooterIsNotAQuota() {
        val footer = " ☤ gpt-6.1-sol · 422K/500K · [████████░░] 84% · ◷ 7.6s · ↑ 1 t/s · 2.5d · ⏲ 8s · ✓ 10h 13m            / commands · @ files · ! shell"
        assertTrue(parseQuota(footer).isEmpty())
        val items = parseQuota("""
  📈 Account limits
  Provider: openai-codex (Prolite)
  Weekly: 100% remaining (0% used) • resets in 6d 21h (2026-11-18 06:04 EST)
$footer
""")
        assertEquals(listOf("Weekly"), items.map { it.label })
        assertEquals(0.0, items[0].usedPercent, 0.01)
    }

    /** A gauge labelled only by tokens over a limit is a context window, whatever separates it. */
    @Test fun tokenGaugeIsNotAQuota() {
        assertTrue(parseQuota("gpt-6.1-sol 422K/500K [████████░░] 84%").isEmpty())
        assertTrue(parseQuota("model ~124K/500K [██░░░░░░░░] 25%").isEmpty())
    }

    /** Antigravity's real screen, including its intro lines and blank lines between limits. */
    @Test fun antigravityLive() {
        val items = parseQuota("""
└ Models & Quota

  Account: someone@example.com

GEMINI MODELS
  Models within this group: Gemini Flash, Gemini Pro

  Weekly Limit Remaining
    [██████████████████████████████████████████████████] 100.00%
    Quota available

  Five Hour Limit Remaining
    [██████████████████████████████████████████████████] 100.00%
    Quota available


CLAUDE AND GPT MODELS
  Models within this group: Claude Opus, Claude Sonnet, GPT-OSS

  Weekly Limit Remaining
    [██████████████████████████████████████████████████] 100.00%
    Quota available

GEMINI 4 ARGON
  For paid Pro plans, Argon quota is separate. Higher Argon quota (included as part of the larger Gemini quota bucket) i

  Gemini 4 Argon Weekly Limit
    [██████████████████████████████████████████████████] 100.00%
    Quota available
""", bareMeansLeft = true)
        assertEquals(4, items.size)
        assertTrue(items.all { it.usedPercent == 0.0 })
    }

    @Test fun shortLabels() {
        assertEquals("Week (all)", shortLabel("Current week (all models)"))
        assertEquals("Week (Fable)", shortLabel("Current week (Fable)"))
        assertEquals("Week", shortLabel("Weekly limit"))
        assertEquals("Week (SuperGrok)", shortLabel("Weekly limit (SuperGrok)"))
        assertEquals("Claude/GPT 5h", shortLabel("Claude and GPT Models · Five Hour Limit Remaining"))
        assertEquals("Gemini 4 Argon Week", shortLabel("Gemini 4 Argon Weekly Limit"))
        assertEquals("Plan", shortLabel("Plan"))
        assertEquals("Usage credits", shortLabel("Usage credits"))
    }

    /** Footers captured from each agent's pane on devbox2. */
    @Test fun modelsFromFooters() {
        assertEquals("GPT-6.1-Sol · default", footerModel("codex", """
› Ask Codex to do anything
  GPT-6.1-Sol default · ~/agents/codex
  ← for agents · ? for shortcuts
"""))
        assertEquals("Gemini 4 Argon · medium", footerModel("agy", """
>
? for shortcuts                                                                                               Gemini 4 Argon · medium
"""))
        assertEquals("Grok 4.7 (high)", footerModel("grok", """
  │ ❯                                                                                                                              │
  ╰────────────────────────────────────────────────────────────────────────────────────────────────────────────── Grok 4.7 (high) ─╯
  Shift+Tab:mode  │  Ctrl+.:shortcuts
"""))
        assertEquals("gpt-6.1-sol", footerModel("hermes", """
 ☤ gpt-6.1-sol │ ~124K/500K │ [██░░░░░░░░] ~25% │ ◎ 99.8% │ ◷ 6.0s │ ↑ 25 t/s │ 3.0d │ ⏲ 27s │ ✓ 1... ─ Complete teaching brief r...
❯ Type / to browse commands, or Ctrl+P for the palette
"""))
        assertEquals("GPT-5.6 Terra", footerModel("copilot", """
❯
 Update: v1.0.109 · next launch or /  ·  ← open sidebar · Interactive · Manual Approval · / commands · tab next tab     GPT-5.6 Terra
"""))
        assertEquals("Big Pickle OpenCode", footerModel("opencode", """
  ┃
  ┃  Build · Big Pickle OpenCode
  ╹▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀
  ~/agents/opencode                                           54.1K (27%)  ctrl+p commands    ~/agents/opencode
"""))
        assertEquals("llmproxy/flagship__free", footerModel("pi", """
~/agents/pi
0.0%/128k (auto)                                                                             (compat-llmproxy) llmproxy/flagship__free
"""))
        assertEquals(null, footerModel("claude", "❯\n  ⏵⏵ auto mode on (shift+tab to cycle) · esc to interrupt"))
    }

    /** The freehand commit must not steal muse's fallback: a muse footer without its folder path still names the model. */
    @Test fun museFooterWithoutItsPathUsesTheMuseFallback() {
        assertEquals("muse-wonder-full-1.0", footerModel("muse", "  muse-wonder-full-1.0 · max"))
    }

    @Test fun drawerModelsFromOpenCodeAndKiroFooters() {
        assertEquals("llmproxy flagship free",
            footerModel("opencode", "  ┃  Build · llmproxy flagship free (default) llmproxy (local)"))
        assertEquals("Auto", footerModel("kiro", "work_profile · auto · ◔ 2%        ~/example"))
        assertEquals("Claude Sonnet", footerModel("kiro-cli", "Read Only · Claude Sonnet · ◕ 52%"))
        assertEquals(null, footerModel("opencode", "I used Build · model today"))
    }

    /**
     * 2.2.22 (hd2222-model-label): a Freehand footer joins the provider alias and the concrete
     * model with "__" ("longcat__LongCat-2.5 · high", live row). The drawer's Agents row must
     * show the concrete version, so the 2.5 pane reads differently from the alias-only panes.
     * The 2.6 row is SYNTHETIC (exact model ID LongCat-2.6-Flash-Preview; no live example yet).
     * A "__" that names a profile, not a version ("llmproxy/flagship__free"), stays whole.
     */
    @Test fun drawerModelFromFreehandAliasConcreteRow() {
        assertEquals("LongCat-2.5 · high", footerModel("freehand",
            "  longcat__LongCat-2.5 · high   ? for shortcuts"))
        assertEquals("LongCat-2.6-Flash-Preview · high", footerModel("freehand",
            "  longcat__LongCat-2.6-Flash-Preview · high   ? for shortcuts"))
        assertEquals("llmproxy/flagship__free · high", footerModel("freehand",
            "  llmproxy/flagship__free · high   ? for shortcuts"))
        assertEquals("llmproxy/longcat · high", footerModel("freehand",
            "  llmproxy/longcat · high   ? for shortcuts"))
    }

    @Test fun claudeModelPicker() {
        val screen = """
   Select model
   ❯ 1.  Default (recommended) ✔  Fable 5.2
     2.  Opus 5.5                 For complex work and everyday tasks
     3.  Fable 5.2                For your toughest challenges
   ◐ Medium effort (default) ←/→ to adjust
   Enter to set as default · s to use this session only · Esc to cancel
"""
        assertEquals(PaneInfo("Fable 5.2", "medium"), claudeModelScreen(screen))
        val picked = "   ❯ 2.  Opus 5.5 ✔               For complex work and everyday tasks\n   ◐ High effort ←/→ to adjust"
        assertEquals(PaneInfo("Opus 5.5", "high"), claudeModelScreen(picked))
        val p = QuotaProfiles.forAgent("claude")!!
        // /model is never typed into Claude (its model comes from the session log).
        assertEquals(null, p.infoCommand)
        assertEquals(false, p.whileWorking)
        assertTrue(p.openMarker!!.containsMatchIn("   Esc to cancel"))
        assertTrue(p.screenOpen(screen))
        assertEquals(false, p.screenOpen("I'll use high effort here.\n Do you want to proceed?\n ❯ 1. Yes\n Esc to cancel"))
    }

    @Test fun hermesReasoning() {
        val p = QuotaProfiles.forAgent("hermes")!!
        val screen = "⚙️  /reasoning\n  Reasoning effort:  medium\n  Reasoning display: on ✓ (clamped to 10 lines)\n"
        assertEquals(PaneInfo(null, "medium"), p.parseInfo!!(screen))
    }

    /** With Antigravity's usage screen still open, the model line has nothing to its left. */
    @Test fun antigravityFooterUnderDialog() {
        assertEquals("Gemini 4 Argon · medium", footerModel("agy", """
  ↑/↓ Scroll · pgup/pgdown Page · ctrl+end Bottom · ctrl+home Top · esc Close
                                                                                                              Gemini 4 Argon · medium
"""))
    }

    @Test fun leftoverScreenIsRecognisedOnlyWithItsNumbers() {
        val p = QuotaProfiles.forAgent("claude")!!
        val usage = """
   Current week (all models)
   █████████████████████████                          50% used
   Resets Nov 12, 2:59am (America/New_York)

   Esc to cancel
"""
        assertTrue(p.screenOpen(usage))
        val permission = """
 Bash command
   rm -rf build
 Do you want to proceed?
 ❯ 1. Yes
   2. No
   Esc to cancel
"""
        assertEquals(false, p.screenOpen(permission))
        assertEquals(false, p.screenOpen("❯ \n  ⏵⏵ auto mode on · esc to interrupt"))
        assertEquals(false, p.whileWorking)
    }

    @Test fun claudeUsageIsNotAQuestionAndAnApprovalAfterItIsNotUsage() {
        val usage = """
            Status   Config   Usage
            Current session
            50% used
            Esc to cancel
        """.trimIndent()
        assertTrue(claudeUsageOpen(usage))
        assertEquals(null, detectPrompt(usage, blocked = true, agent = "claude"))
        assertTrue(claudeUsageOpen(usage.replace("50% used", "Loading…")))
        assertEquals(false, claudeUsageOpen(usage + "\n❯ "))
        val next = usage + "\nDo you want to proceed?\n❯ 1. Yes\n2. No\nEsc to cancel"
        assertEquals(false, claudeUsageOpen(next))
        assertEquals(listOf("Yes", "No"), detectPrompt(next, true, "claude")?.choices?.map { it.label })
    }

    @Test fun wrappedClaudeUsageWithAKnownFooterIsRecognised() {
        val usage = """
            Settings  Status   Config   Usage   Stats
            Session
            Current week (all models) · Resets Nov 19, 7:59am
            (UTC)
            ████████████▋
            24% used
            ↓
            Esc to close
        """.trimIndent()
        assertTrue(claudeUsageOpen(usage))
        assertEquals(null, detectPrompt(usage, blocked = true, agent = "claude"))
    }

    @Test fun claudeUsageCannotBorrowTheFooterOfALaterDialog() {
        val text = "Status   Config   Usage\nCurrent session\n30% used\nEsc to close\nApprove this tool call\nEsc to cancel"
        assertEquals(false, claudeUsageOpen(text))
    }

    @Test fun profilesWithoutAScreenNeverClose() {
        val codex = QuotaProfiles.forAgent("codex")!!
        assertEquals(false, codex.screenOpen("Esc to cancel 50% used"))
    }

    @Test fun ompUsageJson() {
        val json = """{"generatedAt":1,"reports":[{"provider":"anthropic","fetchedAt":1,"limits":[
            {"id":"5h","label":"5-hour","scope":{"provider":"anthropic"},"window":{"id":"5h","label":"5h","resetLabel":"in 2h"},"amount":{"usedFraction":0.42,"unit":"percent"}},
            {"id":"7d","label":"Weekly","scope":{"provider":"anthropic"},"amount":{"used":30,"limit":120,"unit":"requests"}}]}],
            "accountsWithoutUsage":[],"disabledCredentials":[],"capacity":{}}"""
        val items = ompUsage(json)
        assertEquals(2, items.size)
        assertEquals(42.0, items[0].usedPercent, 0.01)
        assertEquals("anthropic 5-hour", items[0].label)
        assertEquals("in 2h", items[0].resets)
        assertEquals(25.0, items[1].usedPercent, 0.01)
        assertEquals(0, ompUsage("""{"reports":[],"accountsWithoutUsage":[]}""").size)
        val p = QuotaProfiles.forAgent("omp")!!
        assertEquals("omp usage --json", p.cliCommand)
    }

    @Test fun claudeAndOmpModelsForTheCards() {
        assertEquals("Opus 5.5", prettyClaudeModel("claude-opus-5-5"))
        assertEquals("Fable 5.1", prettyClaudeModel("claude-fable-5-1"))
        assertEquals("Sonnet 4", prettyClaudeModel("claude-sonnet-4-20250514"))
        assertEquals("Opus 5.5 (1M)", prettyClaudeModel("claude-opus-5-5[1m]"))
        assertEquals("something-else", prettyClaudeModel("something-else"))
        val omp = " π > ⬢ llmproxy/flagship > 📁 ~/agents/omp ▶────41%────╎────128K─\n╰─"
        assertEquals("llmproxy/flagship", footerModel("omp", omp))
    }

    @Test fun antigravityModelUnderAnyNameAndWithoutEffort() {
        assertEquals("agy", canonicalAgent("antigravity-cli"))
        assertEquals("agy", canonicalAgent("Antigravity"))
        assertEquals("claude", canonicalAgent("claude-code"))
        assertEquals("hermes", canonicalAgent("hermes"))
        val withEffort = "? for shortcuts                                Gemini 4 Argon · medium"
        assertEquals("Gemini 4 Argon · medium", footerModel(canonicalAgent("antigravity-cli"), withEffort))
        val bare = "? for shortcuts                                Gemini 4 Argon"
        assertEquals("Gemini 4 Argon", footerModel("agy", bare))
    }

    @Test fun hermesModelWithEitherSeparator() {
        val now = " ☤ gpt-6.1-sol · ctx -- · [░░░░░░░░░░] -- · 13h 44m · ⏲ 0s · ~/Documents/workspace                    / commands · @ files · ! shell"
        assertEquals("gpt-6.1-sol", footerModel("hermes", now))
        assertEquals("gpt-6.1-sol", footerModel("hermes", " ☤ gpt-6.1-sol │ ~124K/500K │ 3m"))
    }

    @Test fun claudeUsageOnANarrowPane() {
        val screen = """
   Settings  Status   Config   Usage   Stats
   Session
   Total cost:            ${'$'}1018.22
   Current week (all models) · Resets Nov 19, 7:59am
   (UTC)
   ████████████▋
   24% used
                                                     ↓
"""
        val items = parseQuota(screen)
        assertEquals(1, items.size)
        assertEquals("Current week (all models)", items[0].label)
        assertEquals(24.0, items[0].usedPercent, 0.01)
        assertEquals("Nov 19, 7:59am", items[0].resets)
    }

    @Test fun resetTimesInOneShortForm() {
        val ny = java.time.ZoneId.of("America/New_York")
        val now = java.time.ZonedDateTime.of(2026, 11, 13, 9, 0, 0, 0, ny) // a Friday
        assertEquals("Thu 11/19", shortReset("Nov 19, 7:59am (UTC)", now))
        assertEquals("Tue 11/17", shortReset("November 17, 12:44", now))
        assertEquals("3:00p", shortReset("3pm (America/New_York)", now))
        assertEquals("1:12p", shortReset("in 4h 12m", now))
        assertEquals("Sat 12/5", shortReset("Dec 5", now))
        assertEquals("Sun 1/3", shortReset("Jan 3", now))
        assertEquals("Thu 11/19", shortReset("2026-11-19T12:59:00Z", now))
        assertEquals("8:00a", shortReset("8am", now.withHour(20)))
        assertEquals("next week", shortReset("next week", now))
    }

    /** 2.3.2: it threw, in the middle of drawing the Usage screen. */
    @Test fun aLengthTooBigToBeOneIsShownAsItCame() {
        val now = java.time.ZonedDateTime.of(2026, 11, 13, 9, 0, 0, 0, java.time.ZoneId.of("UTC"))
        for (raw in listOf("in 99999999999999999999 days", "in 9999999999999 days")) assertEquals(raw, shortReset(raw, now))
    }

    @Test fun temporaryPiPanesReportTheirActualModels() {
        val model = "LongCat-2.6-Flash-Preview · medium"
        val row = "↑330k ↓202k R48M CH99.9% 46.8%/1.0M (auto)         longcat__LongCat-2.6-Flash-Preview • medium"
        for (agent in listOf("pi", "pi-tmp12", "pi-coding-agent")) {
            assertEquals(model, footerModel(agent, row))
            assertEquals(model, headerModel(agent, "pi", "\u001b[2m" + row.replace("         ", " ") + "\u001b[0m", "π - pi"))
        }
        assertEquals(null, footerModel("pi-tmp2", "longcat__LongCat-2.5 • medium"))
        assertEquals(null, footerModel("not-pi-tmp2", row))
    }

    @Test fun concreteProxyNamesKeepTheFullVersionAndEffortAcrossAgents() {
        val model = "LongCat-2.6-Flash-Preview"
        val direct = "longcat__$model"
        assertEquals(model, footerModel("omp", " π > ◑ llmproxy/$direct > 📁 ~/work ▶───"))
        assertEquals(model, footerModel("omp", " ⠸ 2m > ◑ $direct > 📁 ~/work ▶───"))
        assertEquals("llmproxy/longcat", footerModel("omp", " π > ◑ llmproxy/longcat > 📁 ~/work ▶───"))
        assertEquals("$model · medium", footerModel("pi", "2%/128k (auto)    (llmproxy) $direct • medium"))
        assertEquals(model, footerModel("opencode", "  ┃  Build · llmproxy/$direct (default) llmproxy (local)"))
        assertEquals("$model · high", footerModel("freehand", "  $direct · high   ? for shortcuts"))
    }
}
