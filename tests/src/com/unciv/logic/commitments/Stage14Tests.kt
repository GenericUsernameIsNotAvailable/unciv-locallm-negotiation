package com.unciv.logic.commitments

import com.unciv.logic.commitments.llm.ChatPromptBuilder
import com.unciv.logic.commitments.llm.ChatSession
import com.unciv.logic.commitments.llm.ChatSnapshotCodec
import com.unciv.logic.commitments.llm.JniLlamaCppBridge
import com.unciv.logic.commitments.llm.LeaderProfile
import com.unciv.logic.commitments.llm.LlmMessage
import com.unciv.logic.commitments.llm.LlmRequest
import com.unciv.logic.commitments.llm.ReplyCleaner
import com.unciv.logic.commitments.llm.SavedLeaderChat
import org.junit.Assert
import org.junit.Test

class Stage14Tests {

    @Test
    fun `Gemma 4 prompt uses official turn and empty thought channel tokens without start_of_turn or double bos`() {
        val req = LlmRequest(
            system = "You are Suleiman I, ruler of The Ottomans.",
            user = "hi",
            history = listOf(
                LlmMessage("user", "Greetings Sultan."),
                LlmMessage("assistant", "Speak quickly, envoy.")
            )
        )
        val prompt = JniLlamaCppBridge.buildPromptForModel(req, "/storage/llm-models/gemma-4-e2b-it-Q4_K_M.gguf")
        Assert.assertFalse("Gemma 4 must NOT use legacy <start_of_turn>", prompt.contains("<start_of_turn>"))
        Assert.assertFalse("Gemma 4 prompt must NOT prepend literal <bos>", prompt.startsWith("<bos>"))
        Assert.assertTrue(prompt.startsWith("<|turn>system\nYou are Suleiman I"))
        Assert.assertTrue(prompt.contains("<|turn>user\nGreetings Sultan.<turn|>\n"))
        Assert.assertTrue(prompt.contains("<|turn>model\nSpeak quickly, envoy.<turn|>\n"))
        Assert.assertTrue(prompt.endsWith("<|turn>user\nhi<turn|>\n<|turn>model\n<|channel>thought\nThinking skipped.\n<channel|>"))
    }

    @Test
    fun `ReplyCleaner rejects leaked Thinking Process and strips Gemma 4 channel tags`() {
        val leaked = "Thinking Process: 1. Analyze the User Input: The player simply said hi. This is a greeting."
        Assert.assertNull("Leaked thinking process must return null so ChatSession retries", ReplyCleaner.clean(leaked, "Suleiman I"))

        val withChannel = "<|channel>thought\nLet me greet him proudly.<channel|>Hail, envoy of Byzantium! State your business."
        Assert.assertEquals("Hail, envoy of Byzantium! State your business.", ReplyCleaner.clean(withChannel, "Suleiman I"))
    }

    @Test
    fun `warlike AI leaders do not spam Non-Aggression Pacts in peacetime unless afraid or fighting another war`() {
        // Harald Bluetooth (DeclareWar = 8f) at peace with Favorable relations does NOT spam a Non-Aggression Pact
        val aggressivePeace = ProactiveDiplomacy.considerProposal(
            aiCiv = "Denmark",
            aiLeaderName = "Harald Bluetooth",
            humanCiv = "Byzantium",
            currentTurn = 51,
            lastProposalTurn = null,
            relationship = Relationship.Favorable,
            atWarWithHuman = false,
            commonEnemiesOfAi = emptyList(),
            aiGold = 200,
            aiGoldPerTurn = 10,
            existingOpenCommitments = emptyList(),
            willingnessToDeclareWar = 8f,
            isAtWarWithAnyone = false
        )
        Assert.assertNull("Aggressive leader at peace should not beg for a Non-Aggression Pact", aggressivePeace)

        // Same aggressive leader when Afraid DOES propose a Non-Aggression Pact
        val afraidPact = ProactiveDiplomacy.considerProposal(
            aiCiv = "Denmark",
            aiLeaderName = "Harald Bluetooth",
            humanCiv = "Byzantium",
            currentTurn = 51,
            lastProposalTurn = null,
            relationship = Relationship.Afraid,
            atWarWithHuman = false,
            commonEnemiesOfAi = emptyList(),
            aiGold = 200,
            aiGoldPerTurn = 10,
            existingOpenCommitments = emptyList(),
            willingnessToDeclareWar = 8f,
            isAtWarWithAnyone = false
        )
        Assert.assertNotNull(afraidPact)
    }

    @Test
    fun `ChatSnapshotCodec persists lastProactiveTurn across save and load`() {
        val saved = listOf(
            SavedLeaderChat(
                key = "Denmark>Byzantium",
                messages = listOf(ChatSession.Message(false, "Let us sign a pact.")),
                lastProactiveTurn = 51
            )
        )
        val encoded = ChatSnapshotCodec.encode(saved)
        val decoded = ChatSnapshotCodec.decode(encoded)
        Assert.assertEquals(1, decoded.size)
        Assert.assertEquals(51, decoded.single().lastProactiveTurn)
    }

    @Test
    fun `systemPrompt instructs leaders to stay in historical character and avoid modern chatbot clichés`() {
        val f = Fixture()
        val profile = LeaderProfile(
            leaderName = "Harald Bluetooth",
            nationName = "Denmark",
            traits = listOf("bold", "warlike"),
            relationship = "Neutral",
            atWar = false,
            giftCredit = 0,
            strength = "greater than yours"
        )
        val prompt = ChatPromptBuilder.systemPrompt(profile, NegotiationFacts.build(f.manager, "Denmark", "Byzantium"))
        Assert.assertTrue(prompt.contains("Never use modern AI or corporate-diplomat"))
    }

    @Test
    fun `ReplyCleaner rejects leaked meta-analysis and third-person self-narration`() {
        val metaLeak = "The user is using an informal and rude term. I need to remain in character as Nebuchadnezzar II, prioritizing reason and diplomacy. 1. Analyze the input: Theodora used whaa."
        Assert.assertNull("Meta-analysis leak must be rejected", ReplyCleaner.clean(metaLeak, "Nebuchadnezzar II"))

        val thirdPerson = "Elizabeth looks at you coldly and replies that England will not yield."
        Assert.assertNull("Third-person self-narration must be rejected", ReplyCleaner.clean(thirdPerson, "Elizabeth"))

        val validFirstPerson = "I have heard your terms, and England will weigh them carefully."
        Assert.assertEquals(validFirstPerson, ReplyCleaner.clean(validFirstPerson, "Elizabeth"))
    }

    @Test
    fun `systemPrompt enforces first-person speech without third-person narration`() {
        val f = Fixture()
        val profile = LeaderProfile(
            leaderName = "Elizabeth",
            nationName = "England",
            traits = listOf("diplomatic"),
            relationship = "Neutral",
            atWar = false,
            giftCredit = 0,
            strength = "about equal to yours"
        )
        val prompt = ChatPromptBuilder.systemPrompt(profile, NegotiationFacts.build(f.manager, "England", "Byzantium"))
        Assert.assertTrue(prompt.contains("ALWAYS speak directly in the first person"))
    }

    @Test
    fun `LlmSettings persists selected model across reloads`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("unciv-llm-settings-test").toFile()
        val prevDir = com.unciv.logic.negotiation.PlatformLlm.modelsDirectory
        val prevOverride = com.unciv.logic.negotiation.LlmSettings.modelOverride
        try {
            com.unciv.logic.negotiation.PlatformLlm.modelsDirectory = tmpDir
            com.unciv.logic.negotiation.LlmSettings.selectModel("qwen2.5:1.5b")
            val settingsFile = java.io.File(tmpDir, "llm-settings.properties")
            Assert.assertTrue("llm-settings.properties should be written", settingsFile.isFile)
            Assert.assertTrue(settingsFile.readText().contains("qwen2.5"))
            Assert.assertEquals("qwen2.5:1.5b", com.unciv.logic.negotiation.LlmSettings.current().model)
        } finally {
            com.unciv.logic.negotiation.PlatformLlm.modelsDirectory = prevDir
            com.unciv.logic.negotiation.LlmSettings.modelOverride = prevOverride
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `ChatSnapshotCodec persists diplomatic chronicle entries across save and load`() {
        val saved = listOf(
            SavedLeaderChat(
                key = "England>Byzantium",
                messages = listOf(ChatSession.Message(true, "So that escalated quickly.")),
                lastProactiveTurn = 120,
                chronicle = listOf(
                    "Turn 115: You (England) declared war on Byzantium (breaking their prior Declaration of Friendship).",
                    "Turn 122: You (England) and Byzantium signed a peace treaty after your war."
                )
            )
        )
        val encoded = ChatSnapshotCodec.encode(saved)
        val decoded = ChatSnapshotCodec.decode(encoded)
        Assert.assertEquals(1, decoded.size)
        Assert.assertEquals(2, decoded.single().chronicle.size)
        Assert.assertTrue(decoded.single().chronicle[0].contains("declared war"))
        Assert.assertTrue(decoded.single().chronicle[1].contains("peace treaty"))
    }

    @Test
    fun `ChatbotClicheGuard catches modern AI boilerplate while allowing regal historical prose`() {
        val clicheReply = "Theodora, I appreciate your honesty. Let us focus on resolving our differences through diplomatic solutions and mutual respect."
        Assert.assertTrue(com.unciv.logic.commitments.llm.ChatbotClicheGuard.hasCliche(clicheReply))

        val regalReply = "We signed our truce barely five turns ago, Theodora, and the ashes of Korea are still warm. Do not mistake English courtesy for forgetfulness."
        Assert.assertFalse(com.unciv.logic.commitments.llm.ChatbotClicheGuard.hasCliche(regalReply))
    }

    @Test
    fun `systemPrompt includes shared history and situational speaking style`() {
        val f = Fixture()
        val profile = LeaderProfile(
            leaderName = "Elizabeth",
            nationName = "England",
            traits = listOf("trader", "negotiator"),
            relationship = "Competitor",
            atWar = false,
            giftCredit = 0,
            strength = "smaller than yours",
            history = listOf(
                "Turn 142: You (England) declared war on Byzantium.",
                "Turn 150: You (England) and Byzantium signed a peace treaty after your war."
            ),
            voiceStyle = "Speak in a way that is cool, formal, and sharp-tongued, keeping regal composure while making suspicion unmistakably clear."
        )
        val prompt = ChatPromptBuilder.systemPrompt(profile, NegotiationFacts.build(f.manager, "England", "Byzantium"))
        Assert.assertTrue(prompt.contains("Shared history and recent world events"))
        Assert.assertTrue(prompt.contains("Turn 142: You (England) declared war on Byzantium."))
        Assert.assertTrue(prompt.contains("Your speaking style right now:"))
        Assert.assertTrue(prompt.contains("regal composure"))
    }

    @Test
    fun `buildPromptForModel supports Llama 3, Gemma 3, Qwen 3_5 non-thinking, LFM2_5 ChatML, and custom nativeTemplate auto-detection`() {
        val req = LlmRequest(
            system = "You are Wu Zetian, ruler of China.",
            user = "What do you think of Carthage?",
            history = listOf(
                LlmMessage("user", "Greetings."),
                LlmMessage("assistant", "State your business.")
            ),
            reasoningEffort = "none"
        )

        val llama3 = JniLlamaCppBridge.buildPromptForModel(req, "/models/Llama-3.2-3B-Instruct-Q4_K_M.gguf")
        Assert.assertTrue(llama3.startsWith("<|start_header_id|>system<|end_header_id|>\n\nYou are Wu Zetian"))
        Assert.assertTrue(llama3.endsWith("<|start_header_id|>assistant<|end_header_id|>\n\n"))

        val gemma3 = JniLlamaCppBridge.buildPromptForModel(req, "/models/gemma-3-4b-it-Q4_K_M.gguf")
        Assert.assertTrue(gemma3.startsWith("<start_of_turn>user\nYou are Wu Zetian"))
        Assert.assertTrue(gemma3.contains("<start_of_turn>model\nState your business.<end_of_turn>\n"))
        Assert.assertTrue(gemma3.endsWith("<start_of_turn>model\n"))

        val qwen35 = JniLlamaCppBridge.buildPromptForModel(req, "/models/Qwen3.5-2B-Q4_K_M.gguf")
        Assert.assertTrue(qwen35.startsWith("<|im_start|>system\nYou are Wu Zetian"))
        Assert.assertTrue(qwen35.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n"))

        val lfm = JniLlamaCppBridge.buildPromptForModel(req, "/models/LFM2.5-1.2B-Instruct-Q4_K_M.gguf")
        Assert.assertTrue(lfm.startsWith("<|im_start|>system\nYou are Wu Zetian"))
        Assert.assertTrue(lfm.endsWith("<|im_start|>assistant\n"))

        val customViaTemplate = JniLlamaCppBridge.buildPromptForModel(
            req,
            "/models/my-custom-rp-model.gguf",
            nativeTemplate = "{% for m in messages %}<|start_header_id|>{{ m.role }}<|end_header_id|>{% endfor %}"
        )
        Assert.assertTrue("Custom GGUF should auto-detect Llama 3 from nativeTemplate", customViaTemplate.contains("<|start_header_id|>system<|end_header_id|>"))
    }

    @Test
    fun `OnDeviceLlmBackend resolves Fastest Fallback without overwriting user Default and discovers custom GGUFs`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("unciv-llm-v133-test").toFile()
        try {
            val mgr = com.unciv.logic.commitments.llm.OnDeviceModelManager { tmpDir }
            // Write a valid dummy GGUF file (>1 MB with "GGUF" magic header) for Fastest Fallback
            val fallbackSpec = com.unciv.logic.commitments.llm.MobileModelSpec.fallbackSpec()
            val fbFile = mgr.modelFile(fallbackSpec)
            fbFile.outputStream().use { out ->
                out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
                out.write(ByteArray(1024 * 1024 + 64))
            }
            Assert.assertTrue(mgr.isValidGgufFile(fbFile))

            // Write a custom GGUF file and verify auto-discovery
            val customFile = java.io.File(tmpDir, "my-roleplay-3b.gguf")
            customFile.outputStream().use { out ->
                out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
                out.write(ByteArray(1024 * 1024 + 64))
            }
            Assert.assertEquals(1, mgr.customModels().size)
            Assert.assertEquals("my-roleplay-3b.gguf", mgr.customModels().single().fileName)

            // Default is Llama 3.2 3B (not downloaded); backend should resolve to Fastest Fallback without changing Default
            val defaultSpec = com.unciv.logic.commitments.llm.MobileModelSpec.byIdOrDefault("llama3.2:3b")
            val backend = com.unciv.logic.commitments.llm.OnDeviceLlmBackend(
                bridgeProvider = { null },
                modelManager = mgr,
                selectedSpec = { defaultSpec }
            )
            val (resolved, usingFallback) = backend.resolveActiveSpec()
            Assert.assertEquals(fallbackSpec.id, resolved.id)
            Assert.assertTrue("Should report usingFallback = true when Default is not downloaded", usingFallback)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `systemPrompt injects real third-party opinions and ChatbotClicheGuard catches textbook essay phrases`() {
        val f = Fixture()
        val profile = LeaderProfile(
            leaderName = "Wu Zetian",
            nationName = "China",
            traits = listOf("shrewd"),
            relationship = "Neutral",
            atWar = false,
            giftCredit = 0,
            strength = "about equal to yours",
            thirdPartyOpinions = listOf("Carthage (Dido): Competitor (key feeling: The player's borders press too close).")
        )
        val prompt = ChatPromptBuilder.systemPrompt(profile, NegotiationFacts.build(f.manager, "China", "Spain"))
        Assert.assertFalse("Should not break immersion with 'in a strategy game'", prompt.contains("in a strategy game"))
        Assert.assertTrue(prompt.contains("Your actual view of other nations in this world"))
        Assert.assertTrue(prompt.contains("Carthage (Dido): Competitor"))

        val essayReply = "I hold a great deal of respect for Carthage's contributions to civilization. It could facilitate cultural exchange and economic growth."
        Assert.assertTrue(com.unciv.logic.commitments.llm.ChatbotClicheGuard.hasCliche(essayReply))
    }

    @Test
    fun `ChatSession falls back to in-character dialogue instead of empty failure when a model leaks reasoning twice`() {
        val f = Fixture()
        val profile = LeaderProfile(
            leaderName = "Elizabeth",
            nationName = "England",
            traits = listOf("trader"),
            relationship = "Competitor",
            atWar = false,
            giftCredit = 0,
            strength = "about equal to yours"
        )
        val leakyBackend = object : com.unciv.logic.commitments.llm.LlmBackend {
            override val isAvailable: Boolean = true
            override fun generate(request: LlmRequest) =
                com.unciv.logic.commitments.llm.LlmResponse("Thinking Process: 1. Analyze the input: The user greeted me.")
        }
        val session = ChatSession(leakyBackend)
        val reply = session.send("Hello Elizabeth", profile, NegotiationFacts.build(f.manager, "England", "Spain"))
        Assert.assertTrue("Leaked reasoning should gracefully produce an in-character Reply.Said", reply is ChatSession.Reply.Said)
    }

    @Test
    fun `ReplyCleaner and ChatPromptBuilder strip leaked ALL-CAPS internal tone labels`() {
        val cleanedHostile = ReplyCleaner.clean("HOSTILE INSULT : You think to threaten me, Isabella?", "Boudicca")
        Assert.assertEquals("You think to threaten me, Isabella?", cleanedHostile)

        val cleanedDetected = ReplyCleaner.clean("Insult detected. I will not be lectured to.", "Nebuchadnezzar II")
        Assert.assertEquals("I will not be lectured to.", cleanedDetected)

        val sanitized = ChatPromptBuilder.sanitizeToneNote("FAVOURABLE TONE: The player spoke respectfully.")
        Assert.assertFalse(sanitized.contains("FAVOURABLE TONE"))
        Assert.assertTrue(sanitized.contains("player spoke respectfully"))
    }

    @Test
    fun `PersuasionEngine rewards verified shared enemy and military superiority while backfiring on empty threats`() {
        val sharedEnemyCtx = com.unciv.logic.commitments.llm.PersuasionContext(
            leaderName = "Elizabeth",
            relationship = "Neutral",
            atWar = false,
            humanForce = 100f,
            aiForce = 100f,
            sharedEnemies = listOf("Germany"),
            conqueredCivNames = emptyList(),
            diplomacyTrait = 7f,
            commerceTrait = 7f,
            declareWarTrait = 4f,
            loyalTrait = 6f
        )
        val enemyRes = com.unciv.logic.commitments.llm.PersuasionEngine.evaluate(
            "We should stand together against our common enemy Germany before they grow stronger.",
            sharedEnemyCtx
        )
        Assert.assertNotNull(enemyRes)
        Assert.assertTrue(enemyRes!!.bonus > 0.1f)
        Assert.assertFalse(enemyRes.backfired)

        val weakThreatCtx = sharedEnemyCtx.copy(humanForce = 40f, aiForce = 120f)
        val bluffRes = com.unciv.logic.commitments.llm.PersuasionEngine.evaluate(
            "My army will crush your forces if you do not give me gold.",
            weakThreatCtx
        )
        Assert.assertNotNull(bluffRes)
        Assert.assertTrue("Empty threat from weaker army must backfire", bluffRes!!.backfired)
        Assert.assertTrue(bluffRes.opinionDelta < 0f)
    }

    @Test
    fun `deceitful leader verbal agreement is flagged as trackedVerbalBluff while loyal leader is blocked`() {
        val f = Fixture()
        val agreeBackend = object : com.unciv.logic.commitments.llm.LlmBackend {
            override val isAvailable: Boolean = true
            override fun generate(request: LlmRequest) =
                com.unciv.logic.commitments.llm.LlmResponse("Very well, I promise I will never attack your lands.")
        }
        val facts = NegotiationFacts.build(f.manager, "Carthage", "Spain")

        val deceitfulProfile = LeaderProfile(
            leaderName = "Dido",
            nationName = "Carthage",
            traits = listOf("fickle"),
            relationship = "Neutral",
            atWar = false,
            giftCredit = 0,
            strength = "about equal to yours",
            isDeceitful = true
        )
        val deceitfulReply = ChatSession(agreeBackend).send("Will you leave my borders in peace?", deceitfulProfile, facts)
        Assert.assertTrue(deceitfulReply is ChatSession.Reply.Said)
        Assert.assertTrue("Deceitful leader verbal agreement should be visibly tracked as a bluff", (deceitfulReply as ChatSession.Reply.Said).trackedVerbalBluff)

        val loyalProfile = deceitfulProfile.copy(leaderName = "Gandhi", nationName = "India", isDeceitful = false)
        val loyalReply = ChatSession(agreeBackend).send("Will you leave my borders in peace?", loyalProfile, facts)
        Assert.assertTrue(loyalReply is ChatSession.Reply.Said)
        Assert.assertFalse("Loyal leader must not emit an unblocked verbal bluff", (loyalReply as ChatSession.Reply.Said).trackedVerbalBluff)
    }

    @Test
    fun `MobileModelSpec separates primary verified models from legacy Gemma 4 and LlmSettings persists orientation mode`() {
        Assert.assertTrue(com.unciv.logic.commitments.llm.MobileModelSpec.primaryCatalog().none { it.isLegacy })
        Assert.assertTrue(com.unciv.logic.commitments.llm.MobileModelSpec.legacyCatalog().any { it.id == "gemma4-e2b-q4" })

        val tmpDir = java.nio.file.Files.createTempDirectory("unciv-llm-v134-orient").toFile()
        val prevDir = com.unciv.logic.negotiation.PlatformLlm.modelsDirectory
        val prevOrient = com.unciv.logic.negotiation.LlmSettings.orientationOverride
        try {
            com.unciv.logic.negotiation.PlatformLlm.modelsDirectory = tmpDir
            com.unciv.logic.negotiation.LlmSettings.setChatOrientationMode(com.unciv.logic.negotiation.ChatOrientationMode.Portrait)
            Assert.assertEquals(
                com.unciv.logic.negotiation.ChatOrientationMode.Portrait,
                com.unciv.logic.negotiation.LlmSettings.chatOrientationMode()
            )
            val props = java.io.File(tmpDir, "llm-settings.properties").readText()
            Assert.assertTrue(props.contains("Portrait"))
        } finally {
            com.unciv.logic.negotiation.PlatformLlm.modelsDirectory = prevDir
            com.unciv.logic.negotiation.LlmSettings.orientationOverride = prevOrient
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `v135 defaults to LFM2_5 1_2B, rejects punctuation-only replies, catches verbal defence promises, and avoids benign army backfire`() {
        Assert.assertEquals("lfm2.5:1.2b", com.unciv.logic.commitments.llm.MobileModelSpec.RECOMMENDED_DEFAULT_TAG)
        Assert.assertEquals("lfm2.5:1.2b", com.unciv.logic.negotiation.LlmSettings.DEFAULT_MODEL)

        Assert.assertNull("Single dot reply must be rejected", ReplyCleaner.clean(".", "Gustavus Adolphus"))
        Assert.assertNull("Ellipsis-only reply must be rejected", ReplyCleaner.clean("...", "Gustavus Adolphus"))

        Assert.assertTrue(
            "Verbal defence promise must be caught by CommitmentGuard",
            com.unciv.logic.commitments.llm.CommitmentGuard.makesCommitment("Still, if it comes to it, I will defend Egypt against the Huns.")
        )

        val ctx = com.unciv.logic.commitments.llm.PersuasionContext(
            leaderName = "Gustavus Adolphus",
            relationship = "Friend",
            atWar = false,
            humanForce = 50f,
            aiForce = 120f,
            sharedEnemies = emptyList(),
            conqueredCivNames = emptyList(),
            diplomacyTrait = 7f,
            commerceTrait = 6f,
            declareWarTrait = 4f,
            loyalTrait = 7f
        )
        val benign = com.unciv.logic.commitments.llm.PersuasionEngine.evaluate(
            "okay, i will build up my army. in the meantime, how about a non-aggression pact?",
            ctx
        )
        Assert.assertFalse("Benign 'build up my army' must NOT backfire as an empty threat", benign?.backfired == true)
    }

    @Test
    fun `v136 conversational idioms like more than welcome do not trigger phantom trade cues`() {
        val chat = "We are friends. If there is anything you wish to know, you are more than welcome to ask. This is an open space."
        Assert.assertFalse(
            "Conversational 'more than welcome' without prior draft must not trigger bargaining",
            com.unciv.logic.negotiation.NegotiationSystem.hasTradeOrBargainingCue(chat, hasPreviousDraft = false)
        )
        Assert.assertFalse(
            "Conversational 'more than welcome' even with a prior draft must not trigger haggling",
            com.unciv.logic.negotiation.NegotiationSystem.hasTradeOrBargainingCue(chat, hasPreviousDraft = true)
        )
        Assert.assertTrue(
            "Real haggle with prior draft should still trigger",
            com.unciv.logic.negotiation.NegotiationSystem.hasTradeOrBargainingCue("Give me a bit more then", hasPreviousDraft = true)
        )
        Assert.assertTrue(
            "Explicit trade cue should still trigger without prior draft",
            com.unciv.logic.negotiation.NegotiationSystem.hasTradeOrBargainingCue("I offer 100 gold for your cotton", hasPreviousDraft = false)
        )
    }

    @Test
    fun `v137 LlmSettings persists, clamps, and resets all 5 tuning parameters and animated portraits`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("unciv-llm-v137-tuning").toFile()
        val prevDir = com.unciv.logic.negotiation.PlatformLlm.modelsDirectory
        try {
            com.unciv.logic.negotiation.PlatformLlm.modelsDirectory = tmpDir
            com.unciv.logic.negotiation.LlmSettings.resetCachedSettingsForTest()

            com.unciv.logic.negotiation.LlmSettings.setReplyLengthPreset(com.unciv.logic.negotiation.ReplyLengthPreset.Brief)
            com.unciv.logic.negotiation.LlmSettings.setTemperature(1.50f) // clamps to 1.00
            com.unciv.logic.negotiation.LlmSettings.setContextWindow(1024)
            com.unciv.logic.negotiation.LlmSettings.setDecodeThreads(4)
            com.unciv.logic.negotiation.LlmSettings.setIdleUnloadDelaySeconds(-5) // clamps to -1 (Keep Loaded)
            com.unciv.logic.negotiation.LlmSettings.setAnimatedPortraitsEnabled(false)

            // Simulate app restart by clearing in-memory cache and reloading from llm-settings.properties
            com.unciv.logic.negotiation.LlmSettings.resetCachedSettingsForTest()
            Assert.assertEquals(com.unciv.logic.negotiation.ReplyLengthPreset.Brief, com.unciv.logic.negotiation.LlmSettings.replyLengthPreset())
            Assert.assertEquals(1.00f, com.unciv.logic.negotiation.LlmSettings.temperature(), 0.001f)
            Assert.assertEquals(1024, com.unciv.logic.negotiation.LlmSettings.contextWindow())
            Assert.assertEquals(4, com.unciv.logic.negotiation.LlmSettings.decodeThreads())
            Assert.assertEquals(-1, com.unciv.logic.negotiation.LlmSettings.idleUnloadDelaySeconds())
            Assert.assertFalse(com.unciv.logic.negotiation.LlmSettings.animatedPortraitsEnabled())

            // Reset to recommended defaults
            com.unciv.logic.negotiation.LlmSettings.resetTuningToDefaults()
            Assert.assertEquals(com.unciv.logic.negotiation.ReplyLengthPreset.Balanced, com.unciv.logic.negotiation.LlmSettings.replyLengthPreset())
            Assert.assertEquals(0.70f, com.unciv.logic.negotiation.LlmSettings.temperature(), 0.001f)
            Assert.assertEquals(2048, com.unciv.logic.negotiation.LlmSettings.contextWindow())
            Assert.assertEquals(0, com.unciv.logic.negotiation.LlmSettings.decodeThreads())
            Assert.assertEquals(15, com.unciv.logic.negotiation.LlmSettings.idleUnloadDelaySeconds())
            Assert.assertTrue(com.unciv.logic.negotiation.LlmSettings.animatedPortraitsEnabled())
        } finally {
            com.unciv.logic.negotiation.PlatformLlm.modelsDirectory = prevDir
            com.unciv.logic.negotiation.LlmSettings.resetCachedSettingsForTest()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `v137 Brief mode tightens system prompt to one concise sentence and Detailed allows 2-3 sentences`() {
        val f = Fixture()
        val facts = NegotiationFacts.build(f.manager, "Rome", "Spain")
        val profile = LeaderProfile(
            leaderName = "Augustus Caesar",
            nationName = "Rome",
            traits = listOf("ambitious"),
            relationship = "Neutral",
            atWar = false,
            giftCredit = 0,
            strength = "equal"
        )
        val briefPrompt = ChatPromptBuilder.systemPrompt(profile, facts, maxReplyTokens = 75)
        Assert.assertTrue("Brief mode must tighten prompt to one concise sentence", briefPrompt.contains("one concise sentence"))

        val detailedPrompt = ChatPromptBuilder.systemPrompt(profile, facts, maxReplyTokens = 180)
        Assert.assertTrue("Detailed mode should allow two to three natural sentences", detailedPrompt.contains("two to three natural sentences"))
    }

    @Test
    fun `v137 SpeechCadenceController drives visemes from tokens and audio amplitude and LeaderMoodResolver maps states`() {
        val driver = com.unciv.ui.screens.diplomacyscreen.SpeechCadenceController()
        Assert.assertEquals(com.unciv.ui.screens.diplomacyscreen.MouthShape.CLOSED, driver.currentMouthShape)

        driver.onTokenChunk("Ah, Rome!")
        driver.update(0.06f)
        Assert.assertEquals(com.unciv.ui.screens.diplomacyscreen.MouthShape.WIDE_AH, driver.currentMouthShape)
        Assert.assertTrue(driver.currentAmplitude > 0.5f)
        Assert.assertTrue(driver.isSpeaking)

        // Direct Phase-2 TTS RMS amplitude hook overrides cleanly
        driver.onAudioAmplitude(0.75f, com.unciv.ui.screens.diplomacyscreen.MouthShape.ROUND_OH)
        Assert.assertEquals(com.unciv.ui.screens.diplomacyscreen.MouthShape.ROUND_OH, driver.currentMouthShape)
        Assert.assertEquals(0.75f, driver.currentAmplitude, 0.001f)

        driver.stopSpeaking()
        Assert.assertEquals(com.unciv.ui.screens.diplomacyscreen.MouthShape.CLOSED, driver.currentMouthShape)
        Assert.assertFalse(driver.isSpeaking)

        Assert.assertEquals(
            com.unciv.ui.screens.diplomacyscreen.LeaderMoodState.PLEASED,
            com.unciv.ui.screens.diplomacyscreen.LeaderMoodResolver.resolve("Friend", atWar = false)
        )
        Assert.assertEquals(
            com.unciv.ui.screens.diplomacyscreen.LeaderMoodState.SCEPTICAL,
            com.unciv.ui.screens.diplomacyscreen.LeaderMoodResolver.resolve("Neutral", atWar = false, recentTrackedBluff = true)
        )
        Assert.assertEquals(
            com.unciv.ui.screens.diplomacyscreen.LeaderMoodState.FURIOUS,
            com.unciv.ui.screens.diplomacyscreen.LeaderMoodResolver.resolve("Enemy", atWar = true)
        )
    }

    @Test
    fun `FaceLandmarkConfig parses and clamps landmark JSON safely`() {
        val cfg = com.unciv.ui.screens.diplomacyscreen.FaceLandmarkConfig.parseJson(
            """{"mouthX": 0.51, "mouthY": 0.49, "mouthWidth": 0.13, "mouthHeight": 0.99, "skinHex": "#D6A07A", "lipHex": "#B36F58"}"""
        )
        Assert.assertEquals(0.51f, cfg.mouthX, 0.001f)
        Assert.assertEquals(0.49f, cfg.mouthY, 0.001f)
        Assert.assertEquals(0.15f, cfg.mouthHeight, 0.001f)
        Assert.assertEquals("#D6A07A", cfg.skinHex)
        Assert.assertEquals("#B36F58", cfg.lipHex)
    }

    @Test
    fun `LeaderPortraitPack resolves loose portrait directories by leader or civ name`() {
        val tempRoot = java.nio.file.Files.createTempDirectory("unciv-portraits-test").toFile()
        try {
            val augustusDir = java.io.File(tempRoot, "Augustus Caesar").apply { mkdirs() }
            java.io.File(augustusDir, "base.png").writeBytes(byteArrayOf(1, 2, 3, 4))
            java.io.File(augustusDir, "face.json").writeText("""{"mouthX": 0.505, "mouthY": 0.495}""")

            val byLeader = com.unciv.ui.screens.diplomacyscreen.LeaderPortraitPack.findLeaderDirectory(
                leaderName = "Augustus Caesar",
                civName = "Rome",
                customRoot = tempRoot
            )
            Assert.assertEquals(augustusDir.absolutePath, byLeader?.absolutePath)
            Assert.assertEquals(1, com.unciv.ui.screens.diplomacyscreen.LeaderPortraitPack.countInstalledPortraits(tempRoot))

            val cfg = com.unciv.ui.screens.diplomacyscreen.LeaderPortraitPack.loadFaceConfig(augustusDir)
            Assert.assertEquals(0.505f, cfg.mouthX, 0.001f)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
