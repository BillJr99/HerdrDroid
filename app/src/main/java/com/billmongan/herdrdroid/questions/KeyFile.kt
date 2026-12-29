package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.shq
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * 2.3.4: the key of a server whose code tool is not the plugin's, from the file that you name. What the file holds is
 * never quoted, logged or kept: every message here is a fixed sentence.
 */

private const val KEY_FILE_BYTES = 4096
/** A key as the plugin's own tool makes and takes them. */
internal val COPIED_KEY = Regex("[A-Z2-7]{32}")
internal const val BAD_KEY_PATH = "Type the whole path of the key file. It starts with / or ~/."
internal const val NO_KEY_IN_FILE = "That file holds no key that the app can use: it must be one key of 32 characters, or one otpauth://totp link with SHA1, 6 digits and 30 seconds."

/** A whole path, or one under the home folder. Nothing in it is expanded. */
internal fun keyPathAllowed(path: String): Boolean =
    (path.startsWith("/") || path.startsWith("~/")) && !path.endsWith("/") && path.length <= 1000 && path.none(Char::isISOControl)

/** Prints the file at [path] once, when it is a small file of this user's own that nobody else can read. */
internal fun keyFileCommand(path: String): String {
    require(keyPathAllowed(path))
    val file = if (path.startsWith("~/")) "\"\$HOME\"/" + shq(path.drop(2)) else shq(path)
    return "sh -c " + shq("f=$file; [ ! -L \"\$f\" ] || exit 21; [ -f \"\$f\" ] && [ -r \"\$f\" ] || exit 22; [ -O \"\$f\" ] || exit 23; " +
        "case \"\$(LC_ALL=C ls -ldn \"\$f\")\" in -???------*) ;; *) exit 24;; esac; [ \"\$(wc -c < \"\$f\")\" -le $KEY_FILE_BYTES ] || exit 25; exec cat < \"\$f\"") + " # key-file"
}

/** Why the file could not be read, by the exit of [keyFileCommand]. */
internal fun keyFileProblem(exit: Int, server: String): String = when (exit) {
    21 -> "That path is a link. Type the path of the file itself."
    22 -> "There is no such file on $server, or it can't be read."
    23 -> "That file belongs to another user on $server, so it is not used."
    24 -> "Other users on $server can read that file, so it is not used. Close it first with chmod 600."
    25 -> "That file is too big for a key file."
    else -> "The file on $server could not be read."
}

/** The key in a key file, or null when it holds anything else. */
internal fun keyIn(text: String): String? {
    val t = text.takeIf { it.length <= KEY_FILE_BYTES }?.trim() ?: return null
    if (COPIED_KEY.matches(t)) return t
    if (!t.startsWith("otpauth://totp/") || t.any { it.isWhitespace() }) return null
    val pairs = t.substringAfter('?', "").split('&').map { it.substringBefore('=').lowercase() to it.substringAfter('=', "") }
    val named = pairs.toMap()
    // Two of the same name could mean one thing here and another in the authenticator.
    if (named.size != pairs.size || (named["algorithm"] ?: "SHA1") != "SHA1" || (named["digits"] ?: "6") != "6" || (named["period"] ?: "30") != "30") return null
    return named["secret"]?.takeIf(COPIED_KEY::matches)
}

/** The 6-digit code of [key] in the 30 seconds number [step]. */
internal fun codeAt(key: String, step: Long): String {
    val raw = ByteArrayOutputStream()
    var held = 0
    var bits = 0
    for (c in key) {
        held = (held shl 5) or "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c)
        bits += 5
        if (bits >= 8) { bits -= 8; raw.write(held shr bits); held = held and ((1 shl bits) - 1) }
    }
    val digest = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(raw.toByteArray(), "HmacSHA1")) }.doFinal(ByteBuffer.allocate(8).putLong(step).array())
    val at = digest.last().toInt() and 15
    return ((ByteBuffer.wrap(digest, at, 4).int and 0x7fffffff) % 1_000_000).toString().padStart(6, '0')
}

/** Whether [code] is the key's code now, or one step before or after, as the servers' tool has it. */
internal fun codeFits(key: String, code: String, nowMs: Long): Boolean = (nowMs / 30_000).let { step -> (step - 1..step + 1).any { codeAt(key, it) == code } }
