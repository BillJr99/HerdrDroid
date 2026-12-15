package com.billmongan.herdrdroid.questions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 2.2.17 release audit L6: a proposed policy sample must not carry a user:pass@host whole, a bare
 * IP, a Windows user path, or a /var/home or /root path. Only the host part of user:pass@host was
 * masked before.
 */
class PolicyProposal2218Test {
    @Test fun user_pass_host_is_masked_whole() {
        val out = sanitizeForProposal("scp me:secret@server.example to the node")
        assertFalse("the password must not survive: $out", out.contains("secret"))
        assertFalse("the user:pass@host must not survive: $out", out.contains("me:secret@server.example"))
        assertFalse(out.contains("server.example"))
    }

    @Test fun bare_ipv4_is_masked() {
        val out = sanitizeForProposal("connect to 203.0.113.42 and 198.51.100.7")
        assertFalse("a bare IPv4 must be masked: $out", Regex("""\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""").containsMatchIn(out))
    }

    @Test fun named_home_tokens_are_masked_without_changing_other_tildes() {
        assertEquals("~/notes ~ ~", sanitizeForProposal("~sample/notes ~build-user ~test_2"))
        assertEquals("ls ~ ~/notes file~suffix", sanitizeForProposal("ls ~ ~/notes file~suffix"))
    }

    @Test fun bare_ipv4_with_port_is_masked_as_one_endpoint() {
        assertEquals("connect <ip>/path", sanitizeForProposal("connect 203.0.113.42:8443/path"))
    }

    @Test fun windows_user_path_is_masked() {
        val out = sanitizeForProposal("open C:\\Users\\me\\notes.txt")
        assertFalse("the Windows user path must not survive: $out", out.contains("C:\\Users\\me"))
        assertFalse(out.contains("me\\notes.txt"))
    }

    @Test fun other_home_roots_are_masked() {
        val out = sanitizeForProposal("see /var/home/me/x and /root/.ssh/id_rsa")
        assertFalse("a /var/home path must not survive: $out", out.contains("/var/home/me"))
        assertFalse("a /root path must not survive: $out", out.contains("/root/"))
    }

    @Test fun a_plain_command_is_unchanged() {
        assertEquals("git status -s", sanitizeForProposal("git status -s"))
    }
}
