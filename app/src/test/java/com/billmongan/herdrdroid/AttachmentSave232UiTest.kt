package com.billmongan.herdrdroid

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class AttachmentSave232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test fun pendingDownloadSurvivesRecreation() = save(recreate = true)
    @Test fun providerWritesRunOffTheUiThread() = save(recreate = false)

    @Test fun largeDownloadPicksADocumentWithoutLoadingPreviewBytes() {
        val picker = DocumentPicker()
        val destination = Uri.parse("content://attachment-test/large")
        var saved: Pair<String, Uri>? = null
        val path = "/folder/large.bin"
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                com.billmongan.herdrdroid.ui.ProvideAttachments(
                    load = { error("A remote download must not ask for a byte array") },
                    destination = { file -> { uri -> saved = file to uri } },
                ) {
                    com.billmongan.herdrdroid.ui.FileCard(com.billmongan.herdrdroid.transcript.ImageItem(
                        "large", path = path, name = "large.bin", mime = "application/octet-stream", kb = 204800))
                }
            }
        }
        rule.onNodeWithText("Download").performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.runOnIdle { picker.complete(destination) }
        rule.runOnIdle { org.junit.Assert.assertEquals(path to destination, saved) }
    }

    private fun save(recreate: Boolean) {
        val destination = Uri.parse("content://attachment-test/save")
        val bytes = ByteArray(2 * 1024 * 1024) { it.toByte() }
        val writer = java.util.concurrent.atomic.AtomicReference<Thread>()
        val output = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                writer.set(Thread.currentThread())
                super.write(b, off, len)
            }
        }
        shadowOf(app.contentResolver).registerOutputStream(destination, output)
        val picker = DocumentPicker()
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        lateinit var host: com.billmongan.herdrdroid.ui.AttachmentHost
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                com.billmongan.herdrdroid.ui.ProvideAttachments({ Result.success(bytes) }) {
                    host = checkNotNull(com.billmongan.herdrdroid.ui.LocalAttachments.current)
                }
            }
        }
        rule.runOnIdle { host.save(bytes, "sample.bin", "application/octet-stream") }
        if (recreate) restoration.emulateSavedInstanceStateRestore()
        rule.runOnIdle { picker.complete(destination) }
        rule.waitUntil(5_000) { output.size() == bytes.size }
        org.junit.Assert.assertArrayEquals(bytes, output.toByteArray())
        if (!recreate) org.junit.Assert.assertNotSame(android.os.Looper.getMainLooper().thread, writer.get())
    }

    private class DocumentPicker : ActivityResultRegistryOwner {
        private var pendingRequest: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                pendingRequest = requestCode
            }
        }

        fun complete(destination: Uri) {
            val request = checkNotNull(pendingRequest) { "Save did not launch the document picker" }
            assertTrue(activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(destination)))
        }
    }
}
