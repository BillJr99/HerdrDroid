package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.PhoneReport

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IssueDraft
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.ISSUES_URL
import com.billmongan.herdrdroid.diag.IssueState
import com.billmongan.herdrdroid.diag.issueBody
import com.billmongan.herdrdroid.diag.issueLink
import com.billmongan.herdrdroid.diag.issueNumber
import com.billmongan.herdrdroid.diag.issueTitle
import com.billmongan.herdrdroid.diag.secretLine
import com.billmongan.herdrdroid.postIssue

internal fun openWeb(context: Context, url: String): Boolean =
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isSuccess

/** The page that is open, if one is. */
@Composable
internal fun IssuePageHost(vm: AppViewModel) {
    val draft = vm.issues.draft ?: return
    val report = draft.reportId?.let { id -> remember(id, vm.failureReports.version) { vm.failureReports.get(id) } }
    val stored = report?.issue ?: draft.crash?.let { CrashReport.issue(it) }
    key(draft) {
        IssuePage(
            draft,
            state = vm.issues.states[draft.id] ?: stored?.let { if (it.isEmpty()) IssueState.Uncertain else IssueState.Posted(it) },
            server = vm.current?.label,
            onPost = { title, body -> vm.postIssue(draft, title, body) },
            onClose = { vm.issues.draft = null },
            actions = { title, body ->
                ReportActions(vm, draft.sourceServer) {
                    PhoneReport("issue", "$title\n\n$body", draft.sourceServer, draft.sourcePane,
                        fromPane = draft.crash == null, publicAtCapture = draft.reportId == null || report?.open == true)
                }
            },
        )
    }
}

/** The exact title and body that would be public, and the only button that sends them. */
@Composable
internal fun IssuePage(draft: IssueDraft, state: IssueState?, server: String?, onPost: (String, String) -> Unit, onClose: () -> Unit, actions: (@Composable (String, String) -> Unit)? = null) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var browser by remember { mutableStateOf<String?>(null) }
    val rows = draft.rows
    val body = remember(rows, draft.removed) { issueBody(rows, draft.removed) }
    val title = remember(draft.title) { issueTitle(draft.title, draft.known).text }
    val secret = remember(body) { secretLine(body.included) }
    val secretTitle = remember(title) { secretLine(listOf(title)) != null }
    val posted = state as? IssueState.Posted
    val sending = state == IssueState.Posting
    val canPost = posted == null && !sending && secret == null && !secretTitle && title.isNotBlank() && body.included.isNotEmpty()
    FieldDialog(
        onDismissRequest = onClose,
        title = { Text("This will be posted publicly on GitHub") },
        text = {
            val say = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            when (state) {
                is IssueState.Posted -> Column {
                    Text("Issue #${issueNumber(state.url) ?: "?"} posted", color = Palette.Ink, modifier = say.testTag("issue-state"))
                    OutlinedButton(onClick = { openWeb(context, state.url) }) { Text("Open") }
                }
                IssueState.Posting -> Text("Posting…", color = Palette.Ink, modifier = say.testTag("issue-state"))
                IssueState.Uncertain -> Column {
                    Text("It may have been posted. Check GitHub before you post again.", color = Palette.OrangeInk, modifier = say.testTag("issue-state"))
                    OutlinedButton(onClick = { openWeb(context, ISSUES_URL) }) { Text("See the issues") }
                }
                is IssueState.NotPosted -> Column {
                    Text("Not posted. ${state.why}", color = Palette.OrangeInk, modifier = say.testTag("issue-state"))
                    OutlinedButton(onClick = {
                        val (link, whole) = issueLink(title, body.text)
                        if (!whole) clipboard.setText(AnnotatedString(body.text))
                        browser = when {
                            !openWeb(context, link) -> "No browser could be opened."
                            whole -> "Press Submit in the browser to post it."
                            else -> "The report is too long for a link. Its text is copied: paste it into the form, then press Submit."
                        }
                    }, enabled = secret == null && !secretTitle) { Text("Open GitHub in the browser") }
                    browser?.let { Text(it, color = Palette.Ink, fontSize = 13.sp, modifier = say) }
                }
                null -> Text(
                    "Only Post issue publishes to GitHub. " +
                        if (server == null) "No server is open, so you can finish in the browser."
                        else "It is posted with gh on $server, under the GitHub account signed in there.",
                    color = Palette.Muted, fontSize = 13.sp)
            }
            if (!secretTitle && secret == null) actions?.invoke(title, body.text)
            val taken = draft.taken()
            Text(
                "${if (taken == 0) "No private details found" else if (taken == 1) "1 private detail taken out" else "$taken private details taken out"}. " +
                    "The check can miss some, so read it all.",
                color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("issue-taken"))
            if (secret != null || secretTitle) Text(
                "Not ready to post: ${if (secretTitle) "the title" else "the line that starts \"${body.included[secret!!].trim().take(30)}\""} " +
                    "still looks like it holds a secret. " +
                    if (secretTitle) "Change the title." else "Tap that line to take it out.",
                color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("issue-secret"))
            OutlinedTextField(draft.title, { draft.title = it }, label = { Text("Title") }, enabled = !sending && posted == null,
                maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("issue-title"))
            if (title != draft.title) {
                Text("The title is posted as:", color = Palette.Muted, fontSize = 13.sp)
                Text(title, color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("issue-title-posted"))
            }
            if (draft.canAddScreen) {
                OutlinedButton(onClick = { draft.withScreen = !draft.withScreen }, enabled = !sending && posted == null) {
                    Text(if (draft.withScreen) "Leave the screen out" else "Add the screen text")
                }
                Text("Screen text may still hold private words.", color = Palette.Muted, fontSize = 13.sp)
            }
            Text("Tap a line to take it out.", color = Palette.Muted, fontSize = 13.sp)
            Column(Modifier.fillMaxWidth()) {
                @Composable
                fun fixed(text: String, tag: String) =
                    Text(text, color = Palette.Ink, fontFamily = Fonts.Mono, fontSize = 12.sp, modifier = Modifier.testTag(tag))
                fixed(body.fence, "issue-fence-open")
                body.shown.forEach { i ->
                    val here = i !in draft.removed
                    key(i) {
                        Text(
                            rows[i], color = if (here) Palette.Ink else Palette.Muted, fontFamily = Fonts.Mono, fontSize = 12.sp,
                            textDecoration = if (here) null else TextDecoration.LineThrough,
                            modifier = Modifier.fillMaxWidth()
                                .toggleable(value = here, enabled = !sending && posted == null, role = Role.Checkbox) {
                                    draft.removed = if (here) draft.removed + i else draft.removed - i
                                }
                                .semantics { stateDescription = if (here) "In the report" else "Taken out" }
                                .padding(vertical = 4.dp).testTag("issue-line-$i"),
                        )
                    }
                }
                body.cut?.let { fixed(it, "issue-cut") }
                fixed(body.fence, "issue-fence-close")
            }
        },
        confirmButton = {
            if (posted == null) TextButton(onClick = { onPost(title, body.text) }, enabled = canPost, modifier = Modifier.testTag("issue-post")) { Text("Post issue") }
        },
        dismissButton = { TextButton(onClick = onClose, modifier = Modifier.testTag("issue-cancel")) { Text(if (posted != null || sending) "Close" else "Cancel") } },
    )
}
