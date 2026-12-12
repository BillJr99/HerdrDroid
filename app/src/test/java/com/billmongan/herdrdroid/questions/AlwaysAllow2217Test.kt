package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.questions.HttpPolicyProposer
import com.billmongan.herdrdroid.questions.PolicyProposer
import com.billmongan.herdrdroid.questions.proposalFor
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.Charset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * hd2217-always-allow: an approval card can propose an "always allow" rule.
 * The app only proposes; policy itself is written elsewhere after a
 * Telegram approval. The proposal carries a generalised pattern and a
 * scope, redacted; an empty endpoint URL hides the action entirely.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlwaysAllow2217Test {

    private fun prompt(command: String?): Prompt = Prompt(
        question = "Allow?",
        choices = emptyList(),
        parts = command?.let { QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, it))) },
        approvalIdentity = command,
    )

    @Test fun proposalGeneralisesCommandToPattern() {
        val p = proposalFor(prompt("git status -s"), agent = "claude", paneLabel = "claude", scope = com.billmongan.herdrdroid.questions.PolicyScope.Pane)
        assertNotNull(p)
        assertEquals("git status*", p!!.pattern)
        assertEquals("claude", p.agent)
        assertEquals("claude", p.paneLabel)
    }

    @Test fun tokenLikeStringIsRedacted() {
        val p = proposalFor(
            prompt("curl -H 'Authorization: Bearer sk-ant-secretvalue123456' https://example.invalid/x"),
            agent = "codex", paneLabel = "codex", scope = com.billmongan.herdrdroid.questions.PolicyScope.Repo,
        )
        assertNotNull(p)
        assertTrue("sample must redact the token: ${p!!.sample}", !p.sample.contains("sk-ant-secretvalue123456"))
        assertTrue("pattern must redact the token: ${p.pattern}", !p.pattern.contains("sk-ant-secretvalue123456"))
    }

    @Test fun homePathsAreStripped() {
        val p = proposalFor(prompt("cat /home/someone/notes.txt"), agent = "omp", paneLabel = "omp", scope = com.billmongan.herdrdroid.questions.PolicyScope.All)
        assertNotNull(p)
        assertTrue(p!!.sample.contains("~") || !p.sample.contains("/home/"))
    }

    @Test fun noCommandMeansNoProposal() {
        assertNull(proposalFor(prompt(null), agent = "claude", paneLabel = "x", scope = com.billmongan.herdrdroid.questions.PolicyScope.Pane))
        assertNull(proposalFor(prompt("   "), agent = "claude", paneLabel = "x", scope = com.billmongan.herdrdroid.questions.PolicyScope.Pane))
    }

    @Test fun emptyUrlHidesTheAction() {
        val http = HttpPolicyProposer(url = "", tokenProvider = { "t" })
        assertTrue(http.hidden())
    }

    @Test fun proposePostsExactlyTheProposalFields() = runBlocking {
        val server = ServerSocket()
        server.bind(InetSocketAddress("127.0.0.1", 0))
        val port = server.localPort
        val captured = ByteArrayOutputStream()
        val thread = Thread {
            val socket = server.accept()
            val input = socket.getInputStream()
            val buf = ByteArray(8192)
            var n = input.read(buf)
            captured.write(buf, 0, n)
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(Charset.forName("UTF-8")))
            socket.close()
            server.close()
        }
        thread.start()
        val http = HttpPolicyProposer(url = "http://127.0.0.1:$port/propose", tokenProvider = { "test-token" })
        val p = proposalFor(prompt("git status -s"), agent = "claude", paneLabel = "claude", scope = com.billmongan.herdrdroid.questions.PolicyScope.Pane)!!
        val result: Result<Unit> = http.propose(p)
        thread.join(5_000)
        assertTrue("propose must succeed: $result", result.isSuccess)
        val body = captured.toString(Charset.forName("UTF-8"))
        val json = body.substringAfter("\r\n\r\n")
        assertTrue(json, json.contains("\"pattern\":\"git status*\""))
        assertTrue(json, json.contains("\"scope\":\"pane\""))
        assertTrue(json, json.contains("\"agent\":\"claude\""))
        assertTrue(json, json.contains("\"paneLabel\":\"claude\""))
        assertTrue(json, body.contains("Authorization: Bearer test-token"))
    }

    @Test fun failureSendsNothingElse() = runBlocking {
        val http = HttpPolicyProposer(url = "http://127.0.0.1:1/propose", tokenProvider = { "test-token" })
        val p = proposalFor(prompt("git status -s"), agent = "claude", paneLabel = "claude", scope = com.billmongan.herdrdroid.questions.PolicyScope.Pane)!!
        val result: Result<Unit> = http.propose(p)
        assertTrue("connection failure must surface as an error", result.isFailure)
    }
}
