package com.maxkendall.speakercast.screenshots

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.maxkendall.speakercast.audio.Quality
import com.maxkendall.speakercast.cast.CastStatus
import com.maxkendall.speakercast.sonos.Speaker
import com.maxkendall.speakercast.ui.CaptureDisclosureDialog
import com.maxkendall.speakercast.ui.SpeakercastTheme
import com.maxkendall.speakercast.ui.MainScreen
import com.maxkendall.speakercast.ui.UiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the real [MainScreen] with fake state as 1080x2400 PNGs for the Play Store listing.
 * Not part of the normal unit-test run: use `./gradlew storeScreenshots`.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class StoreScreenshotsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val speakers = listOf(
        Speaker("RINCON_BEDROOM", "Bedroom", "192.168.1.44", listOf("RINCON_BEDROOM"), "Era 100"),
        Speaker("RINCON_KITCHEN", "Kitchen", "192.168.1.43", listOf("RINCON_KITCHEN"), "One"),
        Speaker("RINCON_LIVING", "Living Room", "192.168.1.42", listOf("RINCON_LIVING"), "Beam"),
    )
    private val livingRoom = speakers[2]

    private val ready = UiState(
        status = CastStatus.Idle(),
        speakers = speakers,
        selected = livingRoom,
        quality = Quality.LOSSLESS,
        volume = 24,
        wifiConnected = true,
    )
    private val casting = ready.copy(status = CastStatus.Casting("Living Room"), volume = 32)

    @Composable
    private fun Screen(state: UiState) {
        MainScreen(
            state = state,
            message = null,
            onMessageShown = {},
            onMessageAction = {},
            onCastClick = {},
            onSelectSpeaker = {},
            onQualityChange = {},
            onVolumeChange = {},
            onRescan = {},
            onAddByAddress = {},
            onPreferWavChange = {},
            onCopyLog = {},
            batteryOptimised = true,
            onOpenBatterySettings = {},
            onDismissError = {},
            versionName = "1.0.0",
            onOpenLink = {},
        )
    }

    private fun show(content: @Composable () -> Unit) {
        // Fixed brand colours: wallpaper-based dynamic colour has no meaning in a screenshot.
        compose.setContent { SpeakercastTheme(dynamicColor = false, content = content) }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val dir = File(System.getProperty("speakercast.screenshotDir") ?: "build/outputs/store-screenshots")
        dir.mkdirs()
        val file = File(dir, "$name.png")
        captureScreenRoboImage(file.path)
        // Google Play wants 24-bit PNGs without an alpha channel.
        val bitmap = BitmapFactory.decodeFile(file.path)
        bitmap.setHasAlpha(false)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun s01_ready() {
        show { Screen(ready) }
        save("01-ready")
    }

    @Test
    fun s02_casting() {
        show { Screen(casting) }
        save("02-casting")
    }

    @Test
    fun s03_disclosure() {
        show {
            Screen(ready)
            CaptureDisclosureDialog(onContinue = {}, onDismiss = {})
        }
        save("03-disclosure")
    }

    @Test
    fun s04_about() {
        show { Screen(ready) }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("About").performClick()
        save("04-about")
    }

    @Test
    fun s05_castingDark() {
        RuntimeEnvironment.setQualifiers("+night")
        show { Screen(casting) }
        save("05-casting-dark")
    }

    @Test
    fun s06_quality() {
        show { Screen(ready.copy(quality = Quality.COMPATIBLE)) }
        save("06-quality-compatible")
    }

    @Test
    fun s07_howItWorks() {
        show { Screen(ready) }
        compose.onNodeWithContentDescription("How it works").performClick()
        save("07-how-it-works")
    }
}

/** 360x800dp at 3x = 1080x2400 px. */
private const val PHONE = "w360dp-h800dp-xxhdpi"
