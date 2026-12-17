package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.audio.BitPerfectStatus
import com.example.audio.ReplayGainDecision
import com.example.audio.ReplayGainTagSource
import com.example.audio.SignalPathState
import com.example.data.prefs.PureBitPreferences
import com.example.data.prefs.ReplayGainMode
import com.example.ui.screens.ReplayGainNormalizationSection
import com.example.ui.screens.SignalPathBottomSheet
import com.example.ui.theme.PureBitTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplayGainUiAndPrefsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun preferences_persistAndClampReplayGainSettings() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PureBitPreferences(context)

        prefs.setReplayGainMode(ReplayGainMode.AUTO_SMART)
        prefs.setReplayGainPreampDb(9.5f) // clamped to +6.0 dB max
        prefs.setReplayGainPreventClipping(false)

        val saved = prefs.settingsFlow.first()
        assertEquals(ReplayGainMode.AUTO_SMART, saved.replayGainMode)
        assertEquals(6.0f, saved.replayGainPreampDb, 0.001f)
        assertFalse(saved.replayGainPreventClipping)

        prefs.setReplayGainPreampDb(-12.0f) // clamped to -6.0 dB min
        prefs.setReplayGainPreventClipping(true)
        val updated = prefs.settingsFlow.first()
        assertEquals(-6.0f, updated.replayGainPreampDb, 0.001f)
        assertTrue(updated.replayGainPreventClipping)
    }

    @Test
    fun audioEngineReplayGainCard_displaysActiveBadgeAndTriggersActions() {
        var selectedMode: ReplayGainMode? = null
        var preampResetValue: Float? = null
        var clippingToggled: Boolean? = null

        val activeDecision = ReplayGainDecision(
            mode = ReplayGainMode.AUTO_SMART,
            tagSource = ReplayGainTagSource.ALBUM,
            isApplied = true,
            isBypassedForBitPerfect = false,
            rawTagGainDb = -5.4,
            preampDb = 1.5,
            appliedGainDb = -3.9,
            linearMultiplier = 0.638f,
            signalStageLabel = "Album Gain · -3.9 dB (-5.4 dB + +1.5 dB preamp)"
        )

        composeTestRule.setContent {
            PureBitTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ReplayGainNormalizationSection(
                        mode = ReplayGainMode.AUTO_SMART,
                        preampDb = 1.5f,
                        preventClipping = true,
                        isBitPerfectLocked = false,
                        decision = activeDecision,
                        onSelectMode = { selectedMode = it },
                        onTogglePreventClipping = { clippingToggled = it },
                        onChangePreampDb = { preampResetValue = it }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("replaygain_status_badge").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("ACTIVE · -3.9 DB").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("replaygain_usb_bypass_banner").assertDoesNotExist()
        composeTestRule.onNodeWithText("+1.5 dB").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("replaygain_mode_track").performScrollTo().performClick()
        assertEquals(ReplayGainMode.TRACK, selectedMode)

        composeTestRule.onNodeWithTag("toggle_replaygain_prevent_clipping").performScrollTo().performClick()
        assertEquals(false, clippingToggled)

        composeTestRule.onNodeWithTag("replaygain_preamp_reset").performScrollTo().performClick()
        assertEquals(0.0f, preampResetValue ?: -1f, 0.001f)
    }

    @Test
    fun audioEngineReplayGainCard_andSignalPathSheet_surfaceBitPerfectUsbBypass() {
        val bypassDecision = ReplayGainDecision(
            mode = ReplayGainMode.TRACK,
            tagSource = ReplayGainTagSource.TRACK,
            isApplied = false,
            isBypassedForBitPerfect = true,
            rawTagGainDb = -7.2,
            appliedGainDb = 0.0,
            linearMultiplier = 1.0f,
            signalStageLabel = "Bypassed · Bit-Perfect USB Lock (Track Gain -7.2 dB skipped)"
        )

        composeTestRule.setContent {
            PureBitTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ReplayGainNormalizationSection(
                        mode = ReplayGainMode.TRACK,
                        preampDb = 0.0f,
                        preventClipping = true,
                        isBitPerfectLocked = true,
                        decision = bypassDecision,
                        onSelectMode = {},
                        onTogglePreventClipping = {},
                        onChangePreampDb = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("USB BYPASS").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("replaygain_usb_bypass_banner").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun signalPathBottomSheet_rendersReplayGainDspStage() {
        val signalPath = SignalPathState(
            sourceFormatLabel = "FLAC · 24-bit · 96 kHz",
            decoderFormatLabel = "24-bit PCM · 96 kHz · 2ch Stereo",
            audioTrackFormatLabel = "AudioTrack PCM · 24-bit PCM · 96 kHz",
            outputDeviceName = "Wired Headphones",
            outputDeviceType = "3.5mm Headphones",
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            replayGainDecision = ReplayGainDecision(
                mode = ReplayGainMode.TRACK,
                tagSource = ReplayGainTagSource.TRACK,
                isApplied = true,
                appliedGainDb = -6.8,
                linearMultiplier = 0.457f,
                signalStageLabel = "Track Gain · -6.8 dB"
            )
        )

        composeTestRule.setContent {
            PureBitTheme {
                SignalPathBottomSheet(
                    signalPath = signalPath,
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("signal_path_replaygain_stage").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("03 · REPLAYGAIN DSP").assertIsDisplayed()
        composeTestRule.onNodeWithText("Track Gain · -6.8 dB").assertIsDisplayed()
    }
}
