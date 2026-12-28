package com.billmongan.herdrdroid.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PluginPowerTest {
    @get:Rule val rule = createComposeRule()

    @Test fun workerStatesAndLargeText() {
        val state = mutableStateOf("running")
        var retries = 0
        rule.setContent {
            val mode = state.value
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (mode == "large") 1.8f else 1f)) {
                Surface {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text("Coordinator recommendations")
                        Text("Test server")
                        PluginPower("sample", mode != "off", mode == "starting", true, mode == "running",
                            if (mode == "failed" || mode == "large") "Worker did not respond." else null,
                            retry = { retries++ }, change = {})
                    }
                }
            }
        }
        for ((mode, text) in listOf("running" to "On and running", "off" to "Off", "starting" to "On, starting",
                "failed" to "Try again", "large" to "Try again")) {
            rule.runOnIdle { state.value = mode }
            rule.onNodeWithText(text).assertIsDisplayed()
            val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            if (directory != null) {
                val file = File(directory, "plugin-power-$mode.png")
                file.parentFile?.mkdirs()
                rule.waitForIdle()
                val image = rule.onRoot().captureToImage().asAndroidBitmap()
                file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                image.recycle()
            }
            if (mode == "failed") rule.onNodeWithText(text).performClick()
        }
        assertEquals(1, retries)
    }
}
