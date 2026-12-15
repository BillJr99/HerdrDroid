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
        val out = sanitizeForProposal("scp bill:s3cret@server.example to the node")
        assertFalse("the password must not survive: $out", out.contains("s3cret"))
        assertFalse("the user:pass@host must not survive: $out", out.contains("bill:s3cret@server.example"))
        assertFalse(out.contains("server.example"))
    }

    @Test fun bare_ipv4_is_masked() {
        val out = sanitizeForProposal("connect to 203.0.113.42 and 198.51.100.7")
        assertFalse("a bare IPv4 must be masked: $out", Regex("""\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""").containsMatchIn(out))
    }

    @Test fun windows_user_path_is_masked() {
        val out = sanitizeForProposal(r"open C:\Users\bill\notes.txt")
        assertFalse("the Windows user path must not survive: $out", out.contains("C:\\Users\\bill"))
        assertFalse(out.contains("bill\\notes.txt"))
    }

    @Test fun other_home_roots_are_masked() {
        val out = sanitizeForProposal("see /var/home/op/x and /root/.ssh/id_rsa")
        assertFalse("a /var/home path must not survive: $out", out.contains("/var/home/bill"))
        assertFalse("a /root path must not survive: $out", out.contains("/root/"))
    }

    @Test fun a_plain_command_is_unchanged() {
        assertEquals("git status -s", sanitizeForProposal("git status -s"))
    }
}
