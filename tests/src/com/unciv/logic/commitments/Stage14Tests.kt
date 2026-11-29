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
        Assert.assertTrue(prompt.endsWith("<|turn>user\nhi<turn|>\n<|turn>model\n<|channel>thought\n<channel|>"))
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
}
