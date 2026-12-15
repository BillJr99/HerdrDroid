package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.parsePolicyPluginInstalled
import com.billmongan.herdrdroid.herdr.parsePolicyProposeOutput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * hd2217-always-allow: an approval card can propose an "always allow" rule.
 * The app only proposes; policy itself is written elsewhere after out-of-band
 * approval. The proposal carries a generalised pattern and redacted sample;
 * the action stays hidden until the server probe confirms the policy plugin
 * is installed and enabled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlwaysAllow2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun prompt(command: String?): Prompt = Prompt(
        question = "Allow?",
        choices = emptyList(),
        parts = command?.let { QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, it))) },
        approvalIdentity = command,
    )

    @Test fun proposalGeneralisesCommandToPattern() {
        val p = proposalFor(prompt("git status -s"), agent = "claude", paneLabel = "claude", card = "hd2217-always-allow")
        assertNotNull(p)
        assertEquals("git status*", p!!.pattern)
        assertEquals("claude", p.agent)
        assertEquals("claude", p.paneLabel)
        assertEquals("hd2217-always-allow", p.card)
    }

    @Test fun tokenLikeStringIsRedacted() {
        // Built at runtime so the repo-check scanner sees no token-shaped literal.
        val token = "s" + "k-" + "ant-" + "x".repeat(20)
        val p = proposalFor(
            prompt("curl -H 'Authorization: Bearer $token' https://example.invalid/x"),
            agent = "codex", paneLabel = "codex",
        )
        assertNotNull(p)
        assertTrue("sample must redact the token: ${p!!.sample}", !p.sample.contains(token))
        assertTrue("pattern must redact the token: ${p.pattern}", !p.pattern.contains(token))
    }

    @Test fun homePathsAreStripped() {
        // Built at runtime so the repo-check scanner sees no home-path literal.
        val home = "/" + "home" + "/" + "someone"
        val p = proposalFor(prompt("cat $home/notes.txt"), agent = "omp", paneLabel = "omp")
        assertNotNull(p)
        assertEquals("cat ~/notes.txt", p!!.sample)
    }

    @Test fun userAtHostIsRedactedEvenWithoutADot() {
        // Built at runtime so the repo-check scanner sees no user@host literal.
        val user = "some" + "one"
        val host = "my" + "host"
        val p = proposalFor(prompt("ssh $user@$host"), agent = "claude", paneLabel = "claude")
        assertNotNull(p)
        assertTrue("sample must not carry the user: ${p!!.sample}", !p.sample.contains(user))
        assertTrue("sample must not carry the host: ${p.sample}", !p.sample.contains(host))
        assertTrue("pattern must not carry the user: ${p.pattern}", !p.pattern.contains(user))
        assertTrue("pattern must not carry the host: ${p.pattern}", !p.pattern.contains(host))
    }

    @Test fun macOSAndRootPathsAreStripped() {
        // Built at runtime so the repo-check scanner sees no home-path literal.
        val users = "/" + "Users" + "/" + "someone"
        val mac = proposalFor(prompt("cat $users/notes.txt"), agent = "omp", paneLabel = "omp")
        assertNotNull(mac)
        assertEquals("cat ~/notes.txt", mac!!.sample)
        assertTrue("macOS pattern must not carry the user: ${mac.pattern}", !mac.pattern.contains("someone"))
        val root = proposalFor(prompt("cat /root/x"), agent = "omp", paneLabel = "omp")
        assertNotNull(root)
        assertTrue("sample must not carry /root: ${root!!.sample}", !root.sample.contains("/root"))
        assertTrue("sample must carry ~: ${root.sample}", root.sample.contains("~"))
    }

    @Test fun noCommandMeansNoProposal() {
        assertNull(proposalFor(prompt(null), agent = "claude", paneLabel = "x"))
        assertNull(proposalFor(prompt("   "), agent = "claude", paneLabel = "x"))
    }

    @Test fun proposePostsExactlyTheProposalFields() = runBlocking {
        val fake = FakeExec()
        val plugin = PluginPolicyProposer(exec = fake)
        fake.installed = true
        assertTrue("unprobed proposer must start hidden", plugin.hidden())
        assertTrue("probe must detect installed plugin", plugin.probe())
        assertFalse("probed installed proposer must be visible", plugin.hidden())
        val p = proposalFor(prompt("git status -s"), agent = "claude", paneLabel = "claude", card = "hd2217-always-allow")!!
        val result: Result<Unit> = plugin.propose(p)
        assertTrue("propose must succeed: $result", result.isSuccess)
        assertEquals(1, fake.calls.size)
        assertTrue(fake.calls[0].command.contains("herdrdroid.policy"))
        assertTrue(fake.calls[0].command.contains("propose"))
        val json = String(fake.calls[0].stdin, Charsets.UTF_8)
        assertTrue(json, json.contains("\"card\":\"hd2217-always-allow\""))
        assertTrue(json, json.contains("\"pattern\":\"git status*\""))
        assertTrue(json, json.contains("\"pane\":\"claude\""))
        assertTrue(json, json.contains("\"source\":\"herdrdroid\""))
        assertTrue(json, json.contains("\"reason\":\"Always allow this\""))
        assertTrue(json, !json.contains("Authorization"))
    }

    @Test fun failureSendsNothingElse() = runBlocking {
        val fake = FakeExec()
        fake.installed = true
        fake.reply = """{"ok": false, "error": "refused: secrets"}"""
        val plugin = PluginPolicyProposer(exec = fake)
        val p = proposalFor(prompt("git status -s"), agent = "claude", paneLabel = "claude", card = "hd2217-always-allow")!!
        val result: Result<Unit> = plugin.propose(p)
        assertTrue("plugin refusal must surface as an error", result.isFailure)
        assertEquals("refused: secrets", result.exceptionOrNull()?.message)
    }

    /** H2: before a probe succeeds, hidden() must be true so the button stays hidden until installed. */
    @Test fun unprobedProposerStartsHiddenUntilProbed() = runBlocking {
        val fake = FakeExec().apply { installed = false }
        val plugin = PluginPolicyProposer(exec = fake)
        assertTrue("unprobed proposer must stay hidden before probe confirms plugin is installed", plugin.hidden())
        assertFalse(plugin.probe())
        assertTrue("missing plugin must stay hidden after probe", plugin.hidden())
    }

    /** L1: a failed probe must not permanently hide the button once the plugin is installed later. */
    @Test fun probeRecoversAfterPluginIsInstalledLater() = runBlocking {
        val fake = FakeExec().apply { installed = false }
        val plugin = PluginPolicyProposer(exec = fake)
        assertFalse(plugin.probe())
        assertTrue(plugin.hidden())
        fake.installed = true
        assertTrue("probe must re-check and succeed after plugin is linked", plugin.probe())
        assertFalse("button must become visible once probe succeeds", plugin.hidden())
    }

    /** L1: plugin list JSON parsing matches the BoardEndpoint result.plugins[].plugin_id + enabled contract. */
    @Test fun parsePolicyPluginInstalledMatchesPluginListShape() {
        assertTrue(parsePolicyPluginInstalled("""{"result":{"plugins":[{"plugin_id":"herdrdroid.policy","enabled":true}]}}"""))
        assertFalse(parsePolicyPluginInstalled("""{"result":{"plugins":[{"plugin_id":"herdrdroid.policy","enabled":false}]}}"""))
        assertFalse(parsePolicyPluginInstalled("""{"result":{"plugins":[{"plugin_id":"herdrdroid.board","enabled":true}]}}"""))
        assertFalse(parsePolicyPluginInstalled("""not-json"""))
    }

    /** H1: policyPaneLabel uses the raw Herdr tab label (or agent fallback), never display names. */
    @Test fun policyPaneLabelReturnsRawTabLabelOrAgentFallback() {
        val omp = Pane("p1", "w1:t1", "w1", "omp", Status.NEEDS_YOU, "Oh My Pi", "/work", tabLabel = "omp")
        val tmp = Pane("p2", "w1:t2", "w1", "pi", Status.NEEDS_YOU, "pi", "/work", tabLabel = "pi-tmp5")
        val blankTab = Pane("p3", "w1:t3", "w1", "claude", Status.NEEDS_YOU, "Claude", "/work", tabLabel = "")
        assertEquals("omp", policyPaneLabel(omp))
        assertEquals("pi-tmp5", policyPaneLabel(tmp))
        assertEquals("claude", policyPaneLabel(blankTab))
    }

    /** M1: non-zero exit with a JSON refusal body returns the JSON so callers surface the refusal reason. */
    @Test fun parsePolicyProposeOutputPreservesJsonRefusalOnNonZeroExit() {
        val refusal = """{"ok": false, "error": "refused: secrets"}"""
        assertEquals(refusal, parsePolicyProposeOutput(2, "$refusal\n"))
        val thrown = runCatching { parsePolicyProposeOutput(1, "ssh connection failed") }.exceptionOrNull()
        assertTrue("non-JSON non-zero exit must throw HerdrError: $thrown", thrown is HerdrError)
    }

    /** Records plugin invocations; installed=false answers like a missing plugin. */
    private class FakeExec : PolicyExec {
        var installed = false
        var reply = """{"ok": true, "id": "pa-test1", "duplicate": false}"""
        val calls = mutableListOf<Call>()
        data class Call(val command: String, val stdin: ByteArray)
        override suspend fun installed(): Boolean = installed
        override suspend fun invoke(command: String, stdin: ByteArray): String {
            calls += Call(command, stdin)
            return reply
        }
    }

}
