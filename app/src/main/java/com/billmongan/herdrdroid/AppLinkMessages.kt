package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HostKeyChanged
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.store.Server

internal fun hostKeyMessage(e: HostKeyChanged) =
    "This computer's identity changed since you last connected, so the app stopped. " +
        "Expected ${e.expected} but got ${e.actual}. If you know why it changed, open the " +
        "server's settings and forget the saved fingerprint."

internal fun authMessage(server: Server?, creds: Credentials?, e: Exception): String {
    val usedKey = creds?.key != null || (server?.useKey == true && server.hasKey)
    val usedPw = creds?.password != null || server?.passwordCipher != null
    return when {
        e.message?.startsWith("The imported key") == true || e.message?.startsWith("No key") == true ||
            e.message?.startsWith("This server signs in") == true -> e.message!!
        server?.overWebSocket == true ->
            "The server didn't accept this phone's key. Add the public key from this server's settings to " +
                "~/.ssh/authorized_keys for ${server.user} on that computer."
        usedKey && usedPw -> "The server didn't accept the key or the password."
        usedKey -> "The server didn't accept this phone's key."
        else -> "The username or password was not accepted."
    }
}

internal fun friendly(e: Exception): String {
    val root = (e as? LinkDown)?.cause ?: e
    val m = root.message ?: root.javaClass.simpleName
    return when {
        m.contains("WebSocket", false) -> m
        m.contains("timed out", true) || m.contains("timeout", true) ->
            "The computer didn't answer. Check the address, the port, and that you're on the right network."
        m.contains("refused", true) -> "The computer refused the connection. Is SSH running on that port?"
        m.contains("UnknownHost", true) || m.contains("Unable to resolve", true) ->
            "That address couldn't be found."
        m.contains("unreachable", true) -> "The network can't reach that computer right now."
        else -> m
    }
}
