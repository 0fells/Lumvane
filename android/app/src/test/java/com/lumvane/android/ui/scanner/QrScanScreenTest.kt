package com.lumvane.android.ui.scanner

import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w411dp-h891dp-xxhdpi")
class QrScanScreenTest {
    @get:Rule(order = 0)
    val camera = TestRule { base, _ -> object : Statement() {
        override fun evaluate() {
            shadowOf(RuntimeEnvironment.getApplication().packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
            base.evaluate()
        }
    } }
    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<QrScanActivity>()

    @Test fun imageImportRemainsAvailableWithoutCamera() {
        compose.onNodeWithText("Choose QR image").assertIsDisplayed()
        compose.onNodeWithText("No camera is available. Choose an image containing a QR code.").assertIsDisplayed()
        System.getenv("LUMVANE_QR_PREVIEW")?.let { System.setProperty("roborazzi.test.record", "true"); compose.onRoot().captureRoboImage(it) }
    }
}
