package com.billmongan.herdrdroid.ui

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.fragment.app.FragmentActivity
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.questions.PhoneFallback
import com.billmongan.herdrdroid.questions.PhoneSetup
import com.billmongan.herdrdroid.store.Server
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PhoneSetupView(vm: AppViewModel, s: Server, activity: FragmentActivity?, ready: Boolean) {
    if (vm.locked) return
    val pair = vm.phones.pair(s.id)
    val scope = rememberCoroutineScope()
    var busy by remember(s.id) { mutableStateOf(false) }
    var message by remember(s.id) { mutableStateOf("") }
    var dialog by remember(s.id, pair) { mutableStateOf(false) }

    fun start(action: suspend PhoneSetup.() -> String) {
        if (busy || vm.locked || pair != vm.phones.pair(s.id)) return
        busy = true
        message = ""
        dialog = false
        scope.launch {
            try {
                message = PhoneSetup.forServer(vm, s, activity).action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhoneFallback) {
                message = e.message.orEmpty()
            } catch (_: Exception) {
                message = "Could not check this phone. You can still use the 6-digit code."
            } finally { busy = false }
        }
    }

    val status = when {
        pair == null -> "Off"
        pair.created == 0L -> "Waiting for confirmation"
        else -> "On since " + DateFormat.getDateInstance().format(Date(pair.created * 1000))
    }
    Text("Phone approvals · $status", color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.testTag("phone-state-${s.id}"))
    Text("Tap for routine approvals or use a fingerprint for an override. You can always use the 6-digit code.",
        color = Palette.Muted, fontSize = 13.sp)
    if (busy) Text("Checking this phone…", Modifier.polite(), color = Palette.Muted)
    else if (pair == null) {
        if (ready) TextButton(onClick = {
            if (Build.VERSION.SDK_INT >= 28 && activity != null &&
                BiometricManager.from(activity).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS)
                dialog = true
            else message = "A strong biometric check is unavailable. Use the 6-digit code."
        }, modifier = Modifier.testTag("phone-add-${s.id}")) { Text("Set up phone approvals") }
        else Text("Connect and set up an approval code first.", color = Palette.Muted, fontSize = 13.sp)
    } else {
        if (pair.created == 0L) TextButton(onClick = { start { recover(pair); "Phone approvals are on." } },
            modifier = Modifier.testTag("phone-recover-${s.id}")) { Text("Check setup") }
        else TextButton(onClick = { start { test(pair); "Both phone keys work on ${s.label}." } },
            modifier = Modifier.testTag("phone-test-${s.id}")) { Text("Test") }
        TextButton(onClick = { dialog = true }, modifier = Modifier.testTag("phone-remove-${s.id}")) { Text("Remove") }
    }
    if (message.isNotEmpty()) Text(message, Modifier.polite(), color = Palette.Ink, fontSize = 14.sp)
    if (!dialog) return

    KeepOffScreenshots()
    var name by remember { mutableStateOf(Build.MODEL.take(64).ifBlank { "Phone" }) }
    var digits by remember { mutableStateOf("") }
    val complete = digits.length == 6 && name.isNotBlank()
    fun submit() {
        if (pair != null) start {
            if (remove(pair)) "Removed this phone from ${s.label}."
            else "The keys are gone from this phone. To finish removal on ${s.label}, use phone-remove over SSH for phone ${pair.phone} and tool ${pair.tool}."
        } else if (complete) {
            val code = digits
            digits = ""
            start { add(name.trim(), code); "Phone approvals are on." }
        }
    }
    FieldDialog(
        onDismissRequest = { dialog = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (pair == null) "Set up phone approvals on ${s.label}" else "Remove this phone from ${s.label}?") },
        text = {
            if (pair == null) Column {
                OutlinedTextField(name, { name = it.take(64) }, label = { Text("Phone name") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                CodeField("Current 6-digit code", digits, "phone-code", { digits = it }, ::submit)
                Text("Confirm with your fingerprint to finish setup.")
            } else Text("This deletes both phone keys, even if the server is offline. Your authenticator code still works.")
        },
        confirmButton = { Button(onClick = ::submit, enabled = pair != null || complete) {
            Text(if (pair == null) "Set up" else "Remove")
        } },
        dismissButton = { TextButton(onClick = { dialog = false }) { Text("Cancel") } }
    )
}
