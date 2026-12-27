package com.billmongan.herdrdroid.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.view.WindowManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.OLDER_BESIDE
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.questions.CodeSetup
import com.billmongan.herdrdroid.questions.CodeState
import com.billmongan.herdrdroid.questions.CodeStep
import com.billmongan.herdrdroid.questions.authenticatorLink
import com.billmongan.herdrdroid.questions.keyGroups
import com.billmongan.herdrdroid.store.Server
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Asks for a fingerprint, a face or the phone's screen lock. [failed] gets the reason unless the user backed out. */
internal fun phoneLock(activity: FragmentActivity, title: String, subtitle: String, failed: (String) -> Unit, done: (Boolean) -> Unit) {
    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(true)
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            // Backing out of the prompt is not an error worth a banner.
            val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON || errorCode == BiometricPrompt.ERROR_CANCELED
            if (!cancelled) failed(errString.toString())
            done(false)
        }
    })
    // The saved secrets' keys (1.3.1) open only after a strong biometric or the screen lock, so the
    // prompt asks for one of those (Android 11 and later; before that, any fingerprint or the lock).
    val kinds = (if (android.os.Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG else BIOMETRIC_WEAK) or DEVICE_CREDENTIAL
    prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(subtitle).setAllowedAuthenticators(kinds).build())
}

/** What opens the phone's lock: the reason when it can't, and whether it was opened. */
internal typealias PhoneLock = (Context, (String) -> Unit, (Boolean) -> Unit) -> Unit
private val THIS_PHONE: PhoneLock = { context, failed, done ->
    (context.host() as? FragmentActivity)?.let { phoneLock(it, "Approval code", "Confirm that it is you", failed, done) } ?: done(false)
}

private tailrec fun Context.host(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.host(); else -> null }

/** Copies the key for a minute. The clipboard can't be read from the background, so then it is cleared unseen. */
internal fun copyKey(vm: AppViewModel, context: Context, key: String) {
    val clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java) ?: return
    val label = "Authenticator key"
    if (runCatching { clipboard.setPrimaryClip(loginClip(label, key, sensitive = true)) }.isFailure) return
    vm.viewModelScope.launch {
        delay(KEY_COPY_MS)
        runCatching {
            val now = clipboard.primaryClipDescription?.label
            if (now != null && now != label) return@runCatching
            if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", ""))
        }
    }
}
internal const val KEY_COPY_MS = 60_000L

/**
 * Plugins, under Approval code: each server's code and "Run as me". [having]: the servers with the plugin. A server where
 * a code tool was found, or where "Run as me" is on, has its lines without it, so nothing that works there is lost.
 */
@Composable
internal fun ApprovalCodeSettings(vm: AppViewModel, having: List<Server> = vm.servers, lock: PhoneLock = THIS_PHONE) {
    val code = vm.waiting.code
    val live = vm.servers.filter { vm.serverLive(it.id) }.map { it.id }
    LaunchedEffect(live) { vm.servers.forEach { code.refresh(it.id) } }
    val shown = vm.servers.filter { s ->
        val found = code.status[s.id]
        having.any { it.id == s.id } || s.id in vm.runAsMeServers || found != null && found.tool.isNotEmpty()
    }
    // 2.3.5: what an unreachable server has is not known, so it says that instead of going missing.
    val away = vm.servers.filter { it !in shown && it.id !in live }
    if (shown.isNotEmpty() || away.isNotEmpty()) Column {
        Text("Approval code", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.padding(top = 12.dp))
        Text("A server can ask for a 6-digit code from your authenticator app before it takes an approval.", color = Palette.Muted, fontSize = 13.sp)
        vm.servers.forEach { s ->
            if (s in shown) androidx.compose.runtime.key(s.id) { ServerApprovalCode(vm, s) }
            else if (s in away) Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("approval-code-away-${s.id}")) {
                Text(s.label, color = Palette.Ink, fontSize = 15.sp)
                Text("Not connected.", color = Palette.Muted, fontSize = 14.sp)
            }
        }
    }
    code.setup?.let { InTurn(vm.pluginChecks.turns) { ApprovalCodeDialog(vm, it, lock) } }
}

/** One server's lines, complete in themselves, so they can move under another plugin. */
@Composable
internal fun ServerApprovalCode(vm: AppViewModel, s: Server) {
    val code = vm.waiting.code
    val state = code.status[s.id]?.state ?: CodeState.ASKING
    val missing = state == CodeState.NO_TOOL || state == CodeState.NO_QUEUE
    val plain = code.status[s.id]?.plain == true
    val waits = code.status[s.id]?.waits == true
    val on = s.id in vm.runAsMeServers
    val usable = on || !missing
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("approval-code-${s.id}")) {
        Text(s.label, color = Palette.Ink, fontSize = 15.sp)
        // 2.3.6 fix round 3 (M2): a switched-off plugin is not a missing one. Say so and give the
        // way back from this card.
        val codeOff = (vm.pluginChecks.state(s.id, AppPlugin.APPROVAL_CODE) as? PluginState.Installed)?.enabled == false
        if (codeOff) {
            Text("The Approval code plugin is turned off.", color = Palette.OrangeInk, fontSize = 14.sp,
                modifier = Modifier.testTag("approval-code-off"))
            Button(onClick = { vm.pluginChecks.run(s.id, AppPlugin.APPROVAL_CODE, PluginAct.ENABLE) },
                modifier = Modifier.testTag("approval-code-turn-on")) { Text("Turn on") }
        }
        Text(if (missing) "A code here needs the Approval code plugin." else state.words,
            color = if (state == CodeState.SET) Palette.Ink else Palette.Muted, fontSize = 14.sp, modifier = Modifier.polite())
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, enabled = usable, role = Role.Switch) { vm.changeRunAsMe(s.id, it) }.testTag("run-as-me-switch"),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Run as me", color = if (usable) Palette.Ink else Palette.Muted, fontSize = 15.sp)
                Text("A command card can run its command with your own login, after a code from your authenticator app.", color = Palette.Muted, fontSize = 13.sp)
            }
            Switch(checked = on, enabled = usable, onCheckedChange = null)
        }
        if (waits) {
            Text("The new code tool is here and has no key yet. The server's older tool is used until then.", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("code-waits"))
            Button(onClick = { code.begin(s) }, modifier = Modifier.testTag("code-set-up-new")) { Text("Set up the new tool") }
        }
        if (plain) Text((if (waits) "" else "This server has an older code tool of its own, and the app leaves it as it is. Update puts the app's tool beside it. " + (if (state == CodeState.NONE) "Or set up its code in a terminal on the server." else "A new code for the older tool is made in a terminal on the server.")) +
            " Run as me gives the code to that tool as an argument, so for a moment it is in the server's process list. It works only once.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("code-plain"))
        // The queue plugin looks for the tool by its name in the usual folders, so it finds the older one.
        val mine = vm.pluginChecks.state(s.id, AppPlugin.APPROVAL_CODE) as? PluginState.Installed
        val queue = vm.pluginChecks.state(s.id, AppPlugin.APPROVAL_QUEUE) as? PluginState.Installed
        if (queue != null && !queue.theirs && mine != null && (mine.theirs && mine.newer != null || mine.less == OLDER_BESIDE))
            Text("The Approval queue plugin here finds the older code tool and can't read it, so it takes no answers. Nothing is approved by mistake.", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("code-queue-limit"))
        if (on && state != CodeState.LOCKED && state != CodeState.SET && state != CodeState.ASKING && state != CodeState.AWAY)
            Text("Run as me needs the code tool on this server and a code that is set up.", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("run-as-me-needs"))
        if (state == CodeState.SET && !plain && !waits) Text("Lost the phone with your authenticator? Make a new code in a terminal on the server.", color = Palette.Muted, fontSize = 13.sp)
        if (state == CodeState.NONE && !plain) {
            val holders = code.holders(s)
            val here = holders.filter { code.answered(it.id) }
            if (holders.isEmpty()) Button(onClick = { code.begin(s) }, modifier = Modifier.testTag("code-create")) { Text("Create") }
            else {
                Button(onClick = { code.begin(s, pick = holders.singleOrNull()) }, enabled = here.isNotEmpty(), modifier = Modifier.testTag("code-use")) {
                    Text("Use the code from ${holders.singleOrNull()?.label ?: "another server"} (recommended)")
                }
                (holders - here.toSet()).takeIf { it.isNotEmpty() }?.let { away ->
                    Text("Connect ${away.joinToString(", ") { it.label }} first to use the code from there.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("code-connect"))
                }
                TextButton(onClick = { code.begin(s) }, modifier = Modifier.testTag("code-create")) { Text("Create") }
            }
        }
        if (state == CodeState.SET && vm.servers.size > 1)
            TextButton(onClick = { code.share(s) }, modifier = Modifier.testTag("code-share")) { Text("Copy this code to another server") }
        if (state == CodeState.SET && !plain && !waits) TextButton(onClick = { code.begin(s) }, modifier = Modifier.testTag("code-replace")) { Text("Replace") }
    }
}

/**
 * One setup: what it does, the phone's lock, the key, and the first code. The window and the screen behind it are kept
 * out of screenshots and the recents view while it is open. The typed code is in memory only ([ApprovalCode.typed]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApprovalCodeDialog(vm: AppViewModel, setup: CodeSetup, lock: PhoneLock) {
    val context = LocalContext.current
    val code = vm.waiting.code
    var problem by remember(setup) { mutableStateOf(setup.error) }
    KeepOffScreenshots()
    val ready = code.typed.length == 6
    val usable = code.sources.filter { it.note == null }
    val sameServer = setup.from?.id == setup.server.id
    val copyFirst = setup.step == CodeStep.START && setup.from == null && !setup.replace && usable.isNotEmpty()
    val keyboard = LocalSoftwareKeyboardController.current
    // The keyboard goes first, so the dialog does not move while the code is copied.
    fun start() {
        keyboard?.hide()
        lock(context, { problem = it }) { ok -> if (ok) { if (setup.from != null) code.copy(code.typed) else code.create(code.typed) } }
    }
    fun confirm() { if (ready) { val c = code.typed; code.typed = ""; code.confirm(c) } }
    val field: @Composable (String, () -> Unit) -> Unit = { label, done ->
        CodeField(label, code.typed, "code-setup-field", { code.typed = it }, done)
    }
    FieldDialog(
        onDismissRequest = { if (setup.step != CodeStep.KEY) code.close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.semantics { contentDescription = "Approval code" },
        title = { Text(if (setup.step == CodeStep.CHOOSE) "Copy this code to another server" else if (setup.step == CodeStep.DONE) "Code set up" else if (setup.replace) "Replace the code" else setup.from?.let { if (it.id == setup.server.id) "Use the older tool's code" else "Use the code from ${it.label}" } ?: "Set up a code") },
        text = {
            // The wait and its result take the same room, so one follows the other in place.
            val calm = if (setup.step == CodeStep.WORKING || setup.step == CodeStep.DONE) with(LocalDensity.current) { 88.sp.toDp() } else 0.dp
            Column(Modifier.heightIn(min = calm), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (setup.step) {
                    CodeStep.CHOOSE -> {
                        Text("Which server gets the code of ${setup.server.label}? One entry in your authenticator app then works for both.")
                        if (code.looking) Text("Looking at your other servers…", Modifier.polite(), color = Palette.Muted, fontSize = 13.sp)
                        for (t in code.targets) androidx.compose.runtime.key(t.server.id) {
                            if (t.note == null) Button(onClick = { code.shareWith(t.server) }, modifier = Modifier.testTag("code-to-${t.server.id}")) { Text(t.server.label) }
                            else Text("${t.server.label}: ${t.note}", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("code-not-to-${t.server.id}"))
                            if (t.install) TextButton(onClick = { code.installOn(t.server) }, modifier = Modifier.testTag("code-install-${t.server.id}")) { Text("Install the plugin on ${t.server.label}") }
                        }
                    }
                    CodeStep.START -> if (setup.from != null) {
                        if (sameServer) Text("The new code tool on ${setup.server.label} gets the key of the older one, so the entry in your authenticator app stays as it is.")
                        else Text("${setup.server.label} gets the key of ${setup.from.label}, so the entry in your authenticator app works for both.")
                        if (!sameServer) Text("If somebody steals the key from one of them, it opens both. A code that you used on one still works on the other until it runs out.")
                        if (setup.file) {
                            Text("${setup.from.label} has a code tool of its own, so the app reads the key from its file there, once. The path is kept on this phone, and the key is not.")
                            OutlinedTextField(code.path, { code.path = it.filterNot(Char::isISOControl) }, label = { Text("Key file on ${setup.from.label}") },
                                placeholder = { Text("~/…") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("code-key-file"))
                        }
                        field("Current 6-digit code of ${setup.from.label}") { if (ready) start() }
                    } else {
                        if (code.looking) Text("Looking for a code on your other servers…", Modifier.polite(), color = Palette.Muted, fontSize = 13.sp)
                        if (copyFirst) {
                            Text("Your authenticator app already has a code for ${usable.first().server.label}. ${setup.server.label} can use the same one.")
                            usable.forEachIndexed { i, s -> androidx.compose.runtime.key(s.server.id) {
                                val from: @Composable () -> Unit = { Text((if (s.server.id == setup.server.id) "Use the older tool's code" else "Use the code from ${s.server.label}") + if (i == 0) " (recommended)" else "") }
                                val tag = Modifier.testTag("code-from-${s.server.id}")
                                if (i == 0) Button(onClick = { code.use(s.server) }, modifier = tag) { from() } else TextButton(onClick = { code.use(s.server) }, modifier = tag) { from() }
                            } }
                            Text("Or create a new code.")
                        }
                        Text("${setup.server.label} makes a new key. You add it to your authenticator app, then type one code.")
                        Text(if (setup.replace) "The old key works until the new code is accepted." else "Nothing is active until that code is accepted.")
                        if (setup.replace) field("Current 6-digit code") { if (ready) start() }
                        for (s in code.sources) if (s.note != null) Text(s.note, color = Palette.Muted, fontSize = 13.sp)
                        if (!setup.replace && code.away.isNotEmpty()) {
                            Text("Connect ${code.away.joinToString(", ") { it.label }} first to use a code from there. Then look again.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("code-away"))
                            TextButton(onClick = { code.begin(setup.server) }, modifier = Modifier.testTag("code-look-again")) { Text("Look again") }
                        }
                    }
                    CodeStep.WORKING -> Text(if (setup.from != null && !sameServer) "Copying the code to ${setup.server.label}…" else "Asking the server…", Modifier.polite())
                    CodeStep.KEY -> if (setup.from != null) {
                        Text("${setup.server.label} has the key now. Wait for the next code in your authenticator app and type it. The key works there after that.")
                        field("Next 6-digit code", ::confirm)
                    } else {
                        val link = remember(setup.key) { authenticatorLink(setup.key, setup.server.label) }
                        Text("Scan this with your authenticator app, or add the key by hand. It is shown only now.")
                        QrCode(link, Modifier.size(208.dp).align(Alignment.CenterHorizontally))
                        Text(keyGroups(setup.key), fontFamily = FontFamily.Monospace, fontSize = 16.sp, modifier = Modifier.testTag("code-key"))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                problem = if (runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link))) }.isSuccess) null
                                    else "No app on this phone opens the key. Copy it instead."
                            }, modifier = Modifier.testTag("code-open")) { Text("Open authenticator") }
                            TextButton(onClick = { copyKey(vm, context, setup.key) }, modifier = Modifier.testTag("code-copy")) { Text("Copy for a minute") }
                        }
                        field("6-digit code", ::confirm)
                    }
                    CodeStep.DONE -> Text("${setup.server.label} takes codes from your authenticator now. " +
                        (setup.from?.let { "They are the same as ${if (sameServer) "before" else "for ${it.label}"}." } ?: "The key can't be shown again."), Modifier.polite())
                }
                problem?.let { Text(it, color = Palette.OrangeInk, fontSize = 14.sp, modifier = Modifier.polite().testTag("code-problem")) }
            }
        },
        confirmButton = {
            when (setup.step) {
                // The copy is the first choice then, so this one is the quiet button.
                CodeStep.START -> if (copyFirst) TextButton(onClick = ::start, modifier = Modifier.testTag("code-make")) { Text("Create a new code") }
                else Button(enabled = !setup.replace && setup.from == null || ready, onClick = ::start, modifier = Modifier.testTag("code-make")) {
                    Text(if (setup.replace) "Replace" else if (setup.from != null) "Copy" else "Create a new code")
                }
                CodeStep.KEY -> Button(enabled = ready, onClick = ::confirm, modifier = Modifier.testTag("code-confirm")) { Text("Turn on") }
                CodeStep.DONE -> Button(onClick = code::close, modifier = Modifier.testTag("code-done")) { Text("Done") }
                CodeStep.WORKING, CodeStep.CHOOSE -> {}
            }
        },
        dismissButton = { if (setup.step != CodeStep.DONE) TextButton(onClick = code::close, enabled = !code.confirming, modifier = Modifier.testTag("code-stop")) { Text("Cancel") } },
    )
}

/** Where a 6-digit code is typed. The caller keeps it in memory only. */
@Composable
internal fun CodeField(label: String, typed: String, tag: String, onTyped: (String) -> Unit, onDone: () -> Unit) {
    val (value, change) = atEnd(typed) { onTyped(it.filter { c -> c in '0'..'9' }.take(6)) }
    OutlinedTextField(value, change, label = { Text(label) }, singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword,
            imeAction = androidx.compose.ui.text.input.ImeAction.Done),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone() }),
        modifier = Modifier.fillMaxWidth().testTag(tag))
}

/** Black on white in both themes, with the quiet edge that scanners need. */
@Composable
private fun QrCode(text: String, modifier: Modifier) {
    val dots = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0) }
    Canvas(modifier.background(Color.White).semantics { contentDescription = "QR code with the key for your authenticator app" }.testTag("code-qr")) {
        val step = size.minDimension / dots.width
        for (y in 0 until dots.height) for (x in 0 until dots.width) if (dots[x, y])
            // A hair wider, so that no light line shows between two dots.
            drawRect(Color.Black, Offset(x * step, y * step), Size(step + 0.5f, step + 0.5f))
    }
}

/** While this is shown, the app's window is kept out of screenshots and the recents view. */
@Composable
internal fun KeepOffScreenshots() {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val window = context.host()?.window
        val had = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (window != null && !had) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (window != null && !had) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
