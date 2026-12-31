package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.LoginFlow
import com.billmongan.herdrdroid.herdr.LoginPrompt

/**
 * 2.2.13: a harness's sign-in on its pane. The link opens in the phone's browser; a device code is shown
 * large to type into the website; a code the website gives is pasted into the field and sent with Enter to this
 * pane only. The pasted code is a credential: it lives only in this field (not saved with the screen's state),
 * is cleared once it was sent, and is never logged or put in a message.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LoginCard(
    prompt: LoginPrompt,
    agentName: String,
    onOpenLink: (String) -> Unit,
    /** [sensitive] is true for a device code and for a link that carries one. */
    onCopy: (label: String, text: String, sensitive: Boolean) -> Unit,
    /** Sends the code and Enter; reports how it ended. The card clears its field unless nothing was typed. */
    onSendCode: (code: String, done: (AppViewModel.LoginResult) -> Unit) -> Unit,
    onRunLogin: () -> Unit,
    onCancel: () -> Unit,
    notice: String? = null,
) {
    // Typed text and notes belong to one authorization: a replacement flow (a new link) starts with an empty field.
    val identity = listOf(prompt.harness, prompt.flow, prompt.authKey, prompt.deviceCode, prompt.atShell)
    var code by remember(identity) { mutableStateOf("") }
    var shown by remember(identity) { mutableStateOf(false) }
    var problem by remember(identity) { mutableStateOf<String?>(null) }
    var submitting by remember(identity) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.5.dp, Palette.Blue),
        modifier = Modifier.fillMaxWidth().testTag("login-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(when (prompt.flow) {
                LoginFlow.SIGNED_OUT -> "$agentName needs you to sign in"
                LoginFlow.TOKEN_EXPIRED -> "$agentName needs you to sign in again"
                else -> "Sign in to $agentName"
            }, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            when (prompt.flow) {
                LoginFlow.SIGNED_OUT -> Text(
                    "The login ended or expired. Start a new sign-in here, then open its link.",
                    color = Palette.Muted, fontSize = 13.sp)
                LoginFlow.TOKEN_EXPIRED -> Text(
                    if (prompt.atShell) "Codex has quit. Start the device sign-in here: the link and one-time code then show on this card."
                    else "Codex could not refresh its sign-in. Its own /logout quits Codex, so quit it, then run the device sign-in in the shell: the link and one-time code then show on this card.",
                    color = Palette.Muted, fontSize = 13.sp)
                LoginFlow.DEVICE_CODE -> Text("Open the link, then type this code on the website.", color = Palette.Muted, fontSize = 13.sp)
                LoginFlow.PASTE_BACK -> Text(if (prompt.displayOnly) "Open the link to sign in. Wait for the pane before pasting a code."
                    else "Open the link, sign in, then paste the code the website shows.", color = Palette.Muted, fontSize = 13.sp)
                LoginFlow.LINK_ONLY -> Text("Open the link to sign in. The sign-in finishes on the computer.", color = Palette.Muted, fontSize = 13.sp)
            }
            prompt.url?.let { url ->
                Text("Link to ${prompt.host.orEmpty()}", color = Palette.Muted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { onOpenLink(url) }, modifier = Modifier.testTag("login-link")) { Text("Open sign-in link") }
                    OutlinedButton(onClick = { onCopy("Sign-in link", url, prompt.linkIsSensitive) }, modifier = Modifier.testTag("login-copy-link")) { Text("Copy link") }
                }
            }
            prompt.deviceCode?.let { device ->
                Text(device, color = Palette.Ink, fontSize = 30.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp, fontFamily = Fonts.Mono, modifier = Modifier.testTag("login-device-code"))
                OutlinedButton(onClick = { onCopy("Device code", device, true) }, modifier = Modifier.testTag("login-copy-code")) { Text("Copy code") }
            }
            if (prompt.flow == LoginFlow.PASTE_BACK && !prompt.displayOnly) {
                OutlinedTextField(
                    enabled = !submitting, value = code, onValueChange = { code = it; problem = null },
                    label = { Text("Paste code") }, singleLine = true,
                    visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("login-code-field"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (submitting) return@Button
                            submitting = true
                            shown = false
                            onSendCode(code) { result ->
                                submitting = false
                                when (result) {
                                    // Typed, or maybe typed: the code leaves this screen either way.
                                    AppViewModel.LoginResult.SENT, AppViewModel.LoginResult.MAYBE_SENT -> { code = ""; problem = null }
                                    AppViewModel.LoginResult.BUSY -> problem = "The pane is busy. Try again in a moment."
                                    AppViewModel.LoginResult.NOT_SENT -> problem = "Nothing was sent: the sign-in screen changed or could not be checked."
                                }
                            }
                        },
                        enabled = !submitting && com.billmongan.herdrdroid.herdr.loginCodeIsSendable(code),
                        modifier = Modifier.testTag("login-send-code"),
                    ) { Text(if (submitting) "Sending…" else "Send") }
                    TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide code" else "Show code") }
                }
            }
            if (prompt.flow == LoginFlow.SIGNED_OUT || prompt.flow == LoginFlow.TOKEN_EXPIRED) prompt.loginCommand?.let { command ->
                val label = if (prompt.flow == LoginFlow.TOKEN_EXPIRED && !prompt.atShell) "Quit Codex ($command)" else "Run $command"
                Button(onClick = onRunLogin, modifier = Modifier.fillMaxWidth().testTag("login-run-command")) { Text(label) }
            }
            (problem ?: notice)?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("login-notice")); ReportButton(it) }
            // No Cancel where no key is verified for this screen (a synthetic screen, or a message with nothing to cancel).
            if (prompt.cancelKey != null) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("login-cancel")) { Text("Cancel sign-in") }
            }
        }
    }
}

/**
 * 2.2.13: the sign-in card for the open pane, read from the same screen text as its other cards and shown only
 * while its screen can be read. Busy panes offer only the link and device code. It sends only through the guarded sign-in path.
 */
@Composable
internal fun PaneLoginCard(
    vm: AppViewModel, paneId: String, agent: String?, agentName: String, screenText: String,
    status: com.billmongan.herdrdroid.herdr.Status,
) {
    if (vm.paneReadProblem != null) return
    val working = status == com.billmongan.herdrdroid.herdr.Status.WORKING
    val prompt = remember(screenText, agent, working) {
        com.billmongan.herdrdroid.herdr.loginForCard(agent, screenText, working)
    } ?: return
    PaneLoginForm(vm, paneId, agentName, prompt)
}

/** Only a live paste-back flow replaces the normal Terminal composer. */
internal fun terminalLogin(agent: String?, text: String, working: Boolean): LoginPrompt? =
    com.billmongan.herdrdroid.herdr.loginForCard(agent, text, working)?.takeIf { it.flow == LoginFlow.PASTE_BACK }

@Composable
internal fun PaneLoginForm(vm: AppViewModel, paneId: String, agentName: String, prompt: LoginPrompt) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var notice by remember(prompt.harness, prompt.flow, prompt.authKey, prompt.deviceCode) { mutableStateOf<String?>(null) }
    fun finished(result: AppViewModel.LoginResult) {
        notice = when (result) {
            AppViewModel.LoginResult.SENT -> null
            AppViewModel.LoginResult.MAYBE_SENT -> "It may have gone through. Check the terminal before trying again."
            AppViewModel.LoginResult.BUSY -> "The pane is busy. Try again in a moment."
            AppViewModel.LoginResult.NOT_SENT -> "Nothing was sent: the sign-in screen changed or could not be checked."
        }
    }
    LoginCard(
        prompt = prompt, agentName = agentName,
        onOpenLink = { url ->
            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
        },
        onCopy = { label, text, sensitive ->
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
            runCatching { clipboard?.setPrimaryClip(loginClip(label, text, sensitive)) }
        },
        onSendCode = { code, done ->
            vm.runLoginAction(paneId, Herdr.LoginAction.CODE, prompt, code) { result ->
                when (result) {
                    AppViewModel.LoginResult.SENT -> notice = "Code sent. Waiting for the sign-in screen to update."
                    AppViewModel.LoginResult.MAYBE_SENT -> notice = "Check the sign-in screen before sending again."
                    else -> finished(result)
                }
                done(result)
            }
        },
        onRunLogin = { vm.runLoginAction(paneId, Herdr.LoginAction.COMMAND, prompt, null, ::finished) },
        onCancel = { vm.runLoginAction(paneId, Herdr.LoginAction.CANCEL, prompt, null, ::finished) },
        notice = notice,
    )
}

/**
 * The clip a sign-in copy puts on the clipboard. A device code, and a sign-in link that carries one, are kept out of
 * the clipboard preview where the system supports it (Android 13 and later).
 */
internal fun loginClip(label: String, text: String, sensitive: Boolean, sdk: Int = android.os.Build.VERSION.SDK_INT): android.content.ClipData {
    val clip = android.content.ClipData.newPlainText(label, text)
    if (sensitive && sdk >= 33)
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    return clip
}
