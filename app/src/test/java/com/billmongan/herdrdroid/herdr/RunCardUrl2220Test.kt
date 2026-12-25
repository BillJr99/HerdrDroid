package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.questions.BangCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.20: a command card shows web addresses, e-mail addresses and IPs whole and hides only secrets. */
class RunCardUrl2220Test {
    private fun card(command: String) =
        BangCard("s", Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work"), BangCommands.plain(command), 1)

    @Test fun anAddressIsShownWholeAndCanRun() {
        val wrong = listOf(
            "curl -fsSL https://example.com/install.sh -o install.sh",
            "curl -s 'https://api.example.com:8443/v1/items?page=2&sort=name#top'",
            "git clone https://github.com/example-org/example-repository-with-a-long-name.git",
            "git clone git@git.example.com:example/app.git",
            "wget https://example.com/releases/download/linux/amd64/packages/application/archive.tar.gz",
            "curl -O https://raw.githubusercontent.com/example/app/0123456789abcdef0123456789abcdef01234567/README.md",
            "git config user.email someone@example.com",
            "ssh admin@192.0.2.10 uptime", "ping -c 1 192.0.2.10", "curl http://192.0.2.10:8080/health",
            "ssh -o PasswordAuthentication=no admin@192.0.2.10",
            "curl -H \"Authorization: Bearer \$API_TOKEN\" https://api.example.com/v1/me",
            "git show $HEX40", "cd app && git diff $HEX40..${HEX40.reversed()} -- README.md", "git push --force-with-lease=main:$HEX40 origin main",
            "git checkout $HEX40", "curl -O https://example.com/archive/$HEX32/app.tar.gz", "pip install git+https://example.com/a/b@$HEX40",
            "cat app/src/main/java/com/example/application/settings/Main.kt", "kubectl get secret example",
            "docker run --rm -u 1000:1000 registry.example.com/team/app:1.2 date",
        ).filter { val c = card(it); c.masked || !c.runnable || c.preview != "! $it" }
        assertEquals(emptyList<String>(), wrong)
    }

    /** Made here, so that the repository holds nothing that looks like a key. */
    private val HEX40 get() = "0a1b2c3d4e5f67890".repeat(3).take(40)
    private val HEX32 get() = HEX40.take(32)

    /** Built in pieces, so that the repository holds nothing that looks like a key. */
    private val word = "hunt" + "er2"
    private val long = "aB3dE5" + "gH7jK9" + "mN1pQ4" + "sT6vW8" + "yZ2cF0" + "rL5xU3" + "iO7eA9"

    @Test fun anUnlabelledValueWarnsOnTheCardButStaysOutOfLogsAndExports() {
        val c = card("echo $long")
        assertEquals("! echo $long", c.preview)
        assertFalse(c.masked)
        assertEquals("This has a long value that may be a key.", BangCommands.warning(c.displayed))
        assertEquals(null, com.billmongan.herdrdroid.ui.bangCopyOnlyWhy(c))
        assertFalse(Redact.text(c.displayed).contains(long))
    }

    @Test fun aSecretIsHiddenAndTheCommandIsCopyOnly() {
        val key = "gh" + "p_" + long.take(36)
        val setting = "aws_secret_access_key"
        val configureKey = "${setting.substringBefore('_')} configure set $setting"
        val commands = mapOf(
            "git clone https://someone:$word@example.com/app.git" to word,
            "git clone https://:$word@example.com/app.git" to word,
            "git clone https://someone:p@$word@example.com/app.git" to word,
            "git clone https://$key@git.example.com/example/app.git" to key,
            "curl https://example.com/a?token=$word" to word,
            "curl 'https://example.com/a?x=1&access_token=$word&y=2'" to word,
            "curl 'https://example.com/a?key=$word'" to word,
            "curl 'https://example.com/a?x=1&api-key=$word'" to word,
            "curl 'https://example.com/b/o?X-Amz-Expires=60&X-Amz-Signature=$word'" to word,
            "curl 'https://example.com/b/o?sv=2024&sig=$word'" to word,
            "curl https://hooks.example.com/services/T0123/B4567/$long" to long,
            "curl https://api.example.org/bot123456789:${long.take(35)}/getMe" to long.take(35),
            "curl -u someone@example.com:$word https://example.com/me" to word,
            "curl -sSu someone:$word https://example.com/me" to word,
            "curl --user 'someone:$word' https://example.com/me" to word,
            "curl someone:$word@files.example.com/a" to word,
            "example login --password $word https://example.com" to word,
            "curl -H 'Authorization: Bearer $long' https://example.com/me" to long,
            "PGPASSWORD=$word psql -h 192.0.2.10" to word,
        ) + listOf(HEX40, HEX32).flatMap { hex ->
            listOf("git clone https://$hex@example.com/a/b.git", "git clone https://example.com/a/b.git $hex@example.com", "curl -H 'X-Auth: $hex' https://example.com/me",
                "curl 'https://example.com/a?access=$hex'", "curl 'https://example.com/a?access=x/$hex'", "wandb login $hex", "example login $hex",
                "git config example.value $hex", "git -c http.extraheader='X-Auth: $hex' fetch", "git status; example login $hex").map { it to hex }
        } + listOf("wJalr" + "XUtnFEMI/K7MDENG/" + "bPxRfiCYEXAMPLEKEY").flatMap { key ->
            listOf("$configureKey $key", "example login $key", "curl -H 'X-Auth: $key' https://example.com").map { it to key }
        } + ("$configureKey $word" to word)
        val wrong = commands.filter { (c, secret) -> card(c).let { !it.masked || secret in it.preview } }
        assertEquals(emptySet<String>(), wrong.keys)
        // The rest of the command stays readable.
        assertEquals("! curl 'https://example.com/b/o?sv=2024&sig=[redacted]'", card("curl 'https://example.com/b/o?sv=2024&sig=$word'").preview)
    }

    /** The host you read must be the host that is reached. */
    @Test fun aLookAlikeAddressIsCopyOnly() {
        val wrong = listOf(
            "curl https://ex\u0430mple.com/i.sh", "curl https://\u0430\u0440\u0440.com/i", "git clone git@g\u0456thub.com:a/b.git", "ssh root@ex\u0430mple.com",
            "ssh ex\u0430mple", "curl \u0430\u0440\u0440.com", "curl https://github.com\u2215.example.net/a", "curl github.com\u2044a.example.net",
            "curl https://example\uFF0Ecom/a", "curl https://\uFF45xample.com", "curl https://m\u00FCnchen.example/a", "r\u043C -r build", "\uD835\uDC1Aecho hi",
        ).filter { BangCommands.valid(it) || BangCommands.offered("```sh\n$it\n```").isNotEmpty() || card(it).runnable }
        assertEquals(emptyList<String>(), wrong)
        for (c in listOf("git commit -m 'Gr\u00FC\u00DFe, \u4E16\u754C'", "git commit -m '\u041F\u0440\u0438\u0432\u0435\u0442'", "cat r\u00E9sum\u00E9.txt", "echo ok\u4F60\u597D"))
            assertTrue(c, BangCommands.valid(c))
    }

    /** Alerts, the lock screen, logs and voice use [Redact.text], which still hides addresses. */
    @Test fun everywhereElseAddressesStayHidden() {
        val all = Redact.text("curl https://example.com/a; mail someone@example.com; ping 192.0.2.10")
        for (part in listOf("example.com", "someone", "192.0.2.10")) assertFalse(part, part in all)
    }
}
