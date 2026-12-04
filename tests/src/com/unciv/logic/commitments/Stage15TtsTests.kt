package com.unciv.logic.commitments

import com.unciv.logic.commitments.tts.DeviceMemorySnapshot
import com.unciv.logic.commitments.tts.DiplomacyVoiceEvent
import com.unciv.logic.commitments.tts.LeaderVoiceDirector
import com.unciv.logic.commitments.tts.PlatformHardwareProfile
import com.unciv.logic.commitments.tts.TtsBackendType
import com.unciv.logic.commitments.tts.TtsExpressionLevel
import com.unciv.logic.commitments.tts.TtsHardwareClassifier
import com.unciv.logic.commitments.tts.TtsHardwareTier
import com.unciv.logic.commitments.tts.TtsModelManager
import com.unciv.logic.commitments.tts.TtsModelSpec
import com.unciv.logic.commitments.tts.TtsSafetyGuard
import com.unciv.logic.commitments.tts.TtsSettings
import com.unciv.logic.commitments.tts.TtsTextSanitiser
import com.unciv.logic.negotiation.PlatformLlm
import com.unciv.ui.screens.diplomacyscreen.LeaderMoodState
import org.junit.Assert
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Stage15TtsTests {

    @Test
    fun `hardware tier classifier maps 4GB 6GB 8GB 12GB mobile and Desktop profiles accurately`() {
        val desktop = TtsHardwareClassifier.classify(DeviceMemorySnapshot(isDesktop = true, totalRamMb = 16_384, availableRamMb = 9_000, cpuCores = 12, hasGpuOffload = true))
        Assert.assertEquals(TtsHardwareTier.Desktop, desktop.tier)
        Assert.assertTrue(desktop.localTtsAllowedByDefault)
        Assert.assertFalse(desktop.useSwapMode)
        Assert.assertTrue(desktop.allowSentencePipelining)
        Assert.assertEquals("Q8_0", desktop.defaultQuantisation)

        val flagship = TtsHardwareClassifier.classify(DeviceMemorySnapshot(isDesktop = false, totalRamMb = 12_288, availableRamMb = 5_200, cpuCores = 8))
        Assert.assertEquals(TtsHardwareTier.FlagshipMobile, flagship.tier)
        Assert.assertTrue(flagship.localTtsAllowedByDefault)
        Assert.assertFalse(flagship.useSwapMode)
        Assert.assertTrue(flagship.allowSentencePipelining)
        Assert.assertEquals(2048, flagship.recommendedMaxLlmContext)
        Assert.assertEquals("Q4_K_M", flagship.defaultQuantisation)

        val midRange = TtsHardwareClassifier.classify(DeviceMemorySnapshot(isDesktop = false, totalRamMb = 8_192, availableRamMb = 3_100, cpuCores = 8))
        Assert.assertEquals(TtsHardwareTier.MidRangeMobile, midRange.tier)
        Assert.assertTrue(midRange.localTtsAllowedByDefault)
        Assert.assertTrue(midRange.useSwapMode)
        Assert.assertFalse(midRange.allowSentencePipelining)
        Assert.assertEquals(1024, midRange.recommendedMaxLlmContext)
        Assert.assertTrue(midRange.suggestBriefReplies)

        val mobile6Gb = TtsHardwareClassifier.classify(DeviceMemorySnapshot(isDesktop = false, totalRamMb = 6_144, availableRamMb = 2_200, cpuCores = 8))
        Assert.assertEquals(TtsHardwareTier.ConstrainedMobile, mobile6Gb.tier)
        Assert.assertFalse(mobile6Gb.localTtsAllowedByDefault)

        val mobile4Gb = TtsHardwareClassifier.classify(DeviceMemorySnapshot(isDesktop = false, totalRamMb = 4_096, availableRamMb = 1_400, cpuCores = 6))
        Assert.assertEquals(TtsHardwareTier.ConstrainedMobile, mobile4Gb.tier)
        Assert.assertFalse(mobile4Gb.localTtsAllowedByDefault)
    }

    @Test
    fun `TtsSafetyGuard enforces Swap-Mode RAM threshold, onTrimMemory pause, and consecutive timeout advice`() {
        TtsSafetyGuard.clearSessionPause()
        var unloaded = false
        TtsSafetyGuard.emergencyUnloadCallback = { unloaded = true }

        val midRangeRec = TtsHardwareClassifier.classify(DeviceMemorySnapshot(isDesktop = false, totalRamMb = 8_192, availableRamMb = 3_000, cpuCores = 8))
        Assert.assertTrue(TtsSafetyGuard.shouldUnloadLlmBeforeTts(midRangeRec, availableRamMb = 1_500L))
        Assert.assertFalse(TtsSafetyGuard.shouldUnloadLlmBeforeTts(midRangeRec, availableRamMb = 2_400L))

        val t1 = TtsSafetyGuard.recordSynthesisTimeout(12_000L)
        Assert.assertEquals(1, TtsSafetyGuard.consecutiveTimeoutCount())
        Assert.assertTrue(t1.contains("skipped"))

        val t2 = TtsSafetyGuard.recordSynthesisTimeout(12_000L)
        Assert.assertEquals(2, TtsSafetyGuard.consecutiveTimeoutCount())
        Assert.assertTrue(t2.contains("Brief (75)"))

        TtsSafetyGuard.recordSynthesisSuccess()
        Assert.assertEquals(0, TtsSafetyGuard.consecutiveTimeoutCount())

        TtsSafetyGuard.onTrimMemory(TtsSafetyGuard.TRIM_MEMORY_RUNNING_CRITICAL)
        Assert.assertTrue(unloaded)
        Assert.assertTrue(TtsSafetyGuard.isPausedForMemory)
        Assert.assertEquals("Voice paused to preserve device memory", TtsSafetyGuard.statusNotice)

        TtsSafetyGuard.clearSessionPause()
    }

    @Test
    fun `TtsTextSanitiser strips markdown and emojis, expands abbreviations, merges short fragments, and caps under 500 chars`() {
        val raw = "**Wait!** *narrows eyes* We offer 10 GPT and a NAP for your CS friend!!! ???"
        val chunks = TtsTextSanitiser.chunkForSynthesis(raw)
        Assert.assertEquals(1, chunks.size)
        val out = chunks.first()
        Assert.assertFalse(out.contains("**"))
        Assert.assertFalse(out.contains("narrows eyes"))
        Assert.assertFalse(out.contains("!!!"))
        Assert.assertTrue(out.contains("gold per turn"))
        Assert.assertTrue(out.contains("non-aggression pact"))
        Assert.assertTrue(out.contains("city-state"))
        Assert.assertTrue("Short 'Wait!' fragment must merge with the next sentence", out.startsWith("Wait! We offer"))

        val longText = "Rome stands eternal across the Mediterranean hills and valleys. ".repeat(15)
        val longChunks = TtsTextSanitiser.chunkForSynthesis(longText)
        Assert.assertTrue(longChunks.size >= 2)
        Assert.assertTrue(longChunks.all { it.length <= TtsTextSanitiser.MAX_CHUNK_CHARS })
    }

    @Test
    fun `LeaderVoiceDirector resolves archetypes and rate-limits paralinguistic cues to max 1 per turn`() {
        val elizabeth = LeaderVoiceDirector.resolveProfile("England", "Elizabeth", declareWarTrait = 4f, diplomacyTrait = 7f)
        Assert.assertEquals("Regal Female", elizabeth.archetype)

        val attila = LeaderVoiceDirector.resolveProfile("The Huns", "Attila the Hun", declareWarTrait = 9f, diplomacyTrait = 2f)
        Assert.assertEquals("Stern General", attila.archetype)

        val offText = LeaderVoiceDirector.directText("[sigh] Very well, take your gold.", LeaderMoodState.SCEPTICAL, DiplomacyVoiceEvent.ReluctantConcession, TtsExpressionLevel.Off, true)
        Assert.assertEquals("Very well, take your gold.", offText)

        val directed = LeaderVoiceDirector.directText("You dare break our pact!", LeaderMoodState.FURIOUS, DiplomacyVoiceEvent.BetrayedOrWar, TtsExpressionLevel.Subtle, true)
        Assert.assertTrue(directed.startsWith("[gasp]"))

        val deduped = LeaderVoiceDirector.directText("[chuckle] Foolish move. [sigh] Leave my court.", LeaderMoodState.SCEPTICAL, DiplomacyVoiceEvent.PersuasionFailed, TtsExpressionLevel.Dramatic, true)
        Assert.assertTrue(deduped.contains("[chuckle]"))
        Assert.assertFalse("Never emit more than 1 paralinguistic cue per turn", deduped.contains("[sigh]"))
    }

    @Test
    fun `TtsSettings persists across reload, includes optional PocketTTS, and discovers custom local TTS models`() {
        val tmpDir = Files.createTempDirectory("unciv-tts-v140-test").toFile()
        val prevDir = PlatformLlm.modelsDirectory
        val prevSnap = PlatformHardwareProfile.snapshotProvider
        try {
            PlatformLlm.modelsDirectory = tmpDir
            PlatformHardwareProfile.snapshotProvider = { DeviceMemorySnapshot(isDesktop = false, totalRamMb = 6_144, availableRamMb = 2_100, cpuCores = 8) }
            TtsSettings.resetCachedSettingsForTest()
            TtsSafetyGuard.clearSessionPause()

            // Default is opt-in OFF
            Assert.assertFalse(TtsSettings.isEnabled())
            // PocketTTS is present in catalogue as optional mobile lightweight model (not default)
            val pocket = TtsModelSpec.byIdOrDefault(TtsModelSpec.POCKET_TTS_MODEL_ID)
            Assert.assertTrue(pocket.isLightweightMobile)
            Assert.assertNotEquals(TtsModelSpec.DEFAULT_MODEL_ID, pocket.id)

            // On 6 GB phone: Chatterbox blocked by default, PocketTTS permitted
            val chatterbox = TtsModelSpec.byIdOrDefault(TtsModelSpec.DEFAULT_MODEL_ID)
            Assert.assertFalse(TtsSettings.isLocalTtsPermitted(chatterbox))
            Assert.assertTrue(TtsSettings.isLocalTtsPermitted(pocket))

            // Persist custom settings and reload
            TtsSettings.setEnabled(true)
            TtsSettings.setBackend(TtsBackendType.HttpServer)
            TtsSettings.setServerUrl("http://192.168.1.50:8080/")
            TtsSettings.setHttpVoiceName("leo")
            TtsSettings.setExpressionLevel(TtsExpressionLevel.Dramatic)
            TtsSettings.setVolume(0.65f)
            TtsSettings.setExperimentalOverride(true)

            TtsSettings.resetCachedSettingsForTest()
            Assert.assertTrue(TtsSettings.isEnabled())
            Assert.assertEquals(TtsBackendType.HttpServer, TtsSettings.backend())
            Assert.assertEquals("http://192.168.1.50:8080", TtsSettings.serverUrl())
            Assert.assertEquals("leo", TtsSettings.httpVoiceName())
            Assert.assertEquals(TtsExpressionLevel.Dramatic, TtsSettings.expressionLevel())
            Assert.assertEquals(0.65f, TtsSettings.volume(), 0.001f)
            Assert.assertTrue(TtsSettings.isLocalTtsPermitted(chatterbox))

            // Custom local TTS discovery
            val mgr = TtsModelManager { tmpDir }
            val customFile = File(mgr.ttsModelsDir(), "my-custom-pocket-tts.gguf")
            customFile.writeBytes(ByteArray(1_100_000))
            val discovered = mgr.customModels()
            Assert.assertEquals(1, discovered.size)
            Assert.assertTrue(discovered.first().isCustom)

            TtsSettings.resetToDefaults()
            Assert.assertFalse(TtsSettings.isEnabled())
        } finally {
            PlatformLlm.modelsDirectory = prevDir
            PlatformHardwareProfile.snapshotProvider = prevSnap
            TtsSettings.resetCachedSettingsForTest()
            TtsSafetyGuard.clearSessionPause()
            tmpDir.deleteRecursively()
        }
    }
}
