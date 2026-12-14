package com.bradflaugher.pokersi.llm

import com.bradflaugher.pokersi.debug.AiLog
import com.bradflaugher.pokersi.debug.AiLogKind
import com.bradflaugher.pokersi.engine.AgentReply
import com.bradflaugher.pokersi.engine.BotLines
import com.bradflaugher.pokersi.engine.Decision
import com.bradflaugher.pokersi.engine.DecisionContext
import com.bradflaugher.pokersi.engine.PlayerAgent
import com.bradflaugher.pokersi.engine.TableTalk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The table talk: what the prompt shows, the hints, and how the agent keeps lines fresh. */
class TableTalkPromptTest {
    private val cowboy = Persona(
        "Calamity Kate", "Rode into town on a very slow horse.", "an old-west cowboy: says howdy and yeehaw",
        "Saddle up, partner.", 0.5f, 0.5f, 0.2f, seed = 7,
    )
    private val context = Fixtures.flopTopPairCheckedTo.let { c ->
        // Seat 2 is our cowboy here.
        c.copy(seats = c.seats.map { if (it.seat == c.seat) it.copy(name = cowboy.name) else it })
    }

    @After
    fun tearDown() {
        AiLog.enabled = false
    }

    private fun talkWith(vararg lines: Pair<String, String>) = TableTalk().apply { lines.forEach { (who, text) -> record(who, text) } }

    @Test
    fun theCatchphraseIsNotInEveryPrompt() {
        val system = PokerPrompt.build(context, cowboy)[0].content
        assertFalse(system.contains(cowboy.catchphrase))
        val talk = TableTalk()
        val random = Random(1)
        var last: String? = null
        val withCatchphrase = (1..400).count {
            val plan = TalkPlan.make(context, cowboy, talk, random, last)
            last = plan.kind
            val user = PokerPrompt.build(context, cowboy, plan)[1].content
            assertEquals(plan.catchphraseOk, user.contains(cowboy.catchphrase))
            plan.catchphraseOk
        }
        assertTrue("offered now and then: $withCatchphrase/400", withCatchphrase in 1..80)
        // Once said, it isn't offered again.
        talk.record(cowboy.name, cowboy.catchphrase)
        assertTrue((1..100).none { TalkPlan.make(context, cowboy, talk, random).catchphraseOk })
    }

    @Test
    fun promptShowsRecentTalkOwnLinesAndAHint() {
        val talk = talkWith(
            "Calamity Kate" to "Yeehaw, deal 'em!",
            "Miss Quill" to "Shhh! I'm raising.",
            "Calamity Kate" to "My horse could bluff better.",
        )
        val plan = TalkPlan.make(context, cowboy, talk, Random(3), alwaysSpeak = true)
        val user = PokerPrompt.build(context, cowboy, plan)[1].content
        assertTrue(user.contains("Table talk:\n- Miss Quill: \"Shhh! I'm raising.\""))
        assertTrue(user.contains("You already said \"Yeehaw, deal 'em!\", \"My horse could bluff better.\". Don't repeat yourself."))
        assertTrue(user.contains("For \"say\", as an old-west cowboy: ${plan.hint}"))
        // The hand and the advice stay last.
        assertTrue(user.indexOf("For \"say\"") < user.indexOf("Advice:"))
        // Talk isn't repeated in the hand's history.
        val chatty = context.copy(history = context.history + "Miss Quill says \"Shhh! I'm raising.\"")
        assertFalse(PokerPrompt.build(chatty, cowboy, null)[1].content.contains("says \""))
    }

    @Test
    fun charactersTalkOnSomeTurnsNotAll() {
        val quiet = TableTalk()
        val random = Random(11)
        val talking = (1..1000).count { TalkPlan.make(context, cowboy, quiet, random).speak }
        assertTrue("about ${TalkPlan.SPEAK_OTHERWISE}: $talking/1000", talking in 370..530)
        // Spoken to in this hand since our last move: more often.
        val talkedAt = context.copy(history = context.history + "Miss Quill says \"Shhh! I'm raising.\"")
        val answering = (1..1000).count { TalkPlan.make(talkedAt, cowboy, quiet, random).speak }
        assertTrue("about ${TalkPlan.SPEAK_ANSWER}: $answering/1000", answering in 670..830)
        // Once we've acted since, the boost is used up, however recent the line in TableTalk.
        val answered = talkedAt.copy(history = talkedAt.history + "${cowboy.name} checks")
        val after = (1..1000).count { TalkPlan.make(answered, cowboy, talkWith("Miss Quill" to "Shhh! I'm raising."), random).speak }
        assertTrue("back to about ${TalkPlan.SPEAK_OTHERWISE}: $after/1000", after in 370..530)
        assertTrue((1..50).all { TalkPlan.make(context, cowboy, quiet, random, alwaysSpeak = true).speak })
        // Facing a bet (whatever happened since): the pressure rate.
        val facing = context.copy(legal = context.legal.copy(canCheck = false, toCall = context.bigBlind * 3))
        val pressed = (1..1000).count { TalkPlan.make(facing, cowboy, quiet, random).speak }
        assertTrue("about ${TalkPlan.SPEAK_PRESSURE}: $pressed/1000", pressed in 520..680)
    }

    @Test
    fun aQuietTurnLeavesTheTalkOutOfThePromptAndTheReply() {
        val talk = talkWith("Miss Quill" to "Shhh! I'm raising.")
        val plan = (1..200).map { TalkPlan.make(context, cowboy, talk, Random(it)) }.first { !it.speak }
        val user = PokerPrompt.build(context, cowboy, plan)[1].content
        assertTrue(user.contains("Stay quiet this turn"))
        assertFalse("no table talk to read", user.contains("Table talk:"))
        assertFalse(user.contains("For \"say\""))
        assertFalse("never offers the catchphrase on a quiet turn", plan.catchphraseOk)
        val grammar = PokerGrammar.forContext(context, speak = false)
        assertFalse("the reply can't talk", grammar.lines().first().contains("say"))
        assertTrue(PokerGrammar.forContext(context).lines().first().contains("say"))
        // The system prompt is the same either way.
        assertEquals(PokerPrompt.build(context, cowboy, plan)[0], PokerPrompt.build(context, cowboy, plan.copy(speak = true))[0])
    }

    @Test
    fun withTableTalkOffEveryTurnIsQuiet() = runBlocking {
        val backend = ScriptedBackend("""{"action": "check", "amount": 0}""")
        val agent = LlmAgent(backend, cowboy, houseBot, talkWith("Miss Quill" to "hi"), alwaysTalks = true, talks = { false })
        repeat(5) {
            val reply = agent.decide(context)
            assertEquals(null, reply.say)
        }
        assertTrue(backend.prompts.all { it[1].content.contains("Stay quiet this turn") })
    }

    @Test
    fun aQuietReplyDecidesAndSaysNothing() = runBlocking {
        val backend = ScriptedBackend("""{"action": "check", "amount": 0}""")
        // A random that always rolls high: every turn is quiet.
        val agent = LlmAgent(backend, cowboy, houseBot, talkWith("Miss Quill" to "hi"), random = object : Random() {
            override fun nextBits(bitCount: Int) = (1 shl bitCount) - 1
        })
        val bubble = mutableListOf<String>()
        val reply = agent.decide(context) { bubble += it }
        assertEquals(Decision.Check, reply.decision)
        assertEquals(null, reply.say)
        assertTrue(bubble.isEmpty())
        assertTrue(backend.prompts.single()[1].content.contains("Stay quiet this turn"))
    }

    @Test
    fun aQuietTurnStaysQuietWhenTheHouseBotTakesOver() = runBlocking {
        val broken = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String = "not json at all"
        }
        val agent = LlmAgent(broken, cowboy, houseBot, talkWith("Miss Quill" to "hi"), random = object : Random() {
            override fun nextBits(bitCount: Int) = (1 shl bitCount) - 1
        })
        val bubble = mutableListOf<String>()
        val reply = agent.decide(context) { bubble += it }
        assertEquals(Decision.Check, reply.decision)
        assertEquals("the House Bot's \"House!\" is dropped", null, reply.say)
        assertTrue(bubble.isEmpty())
    }

    @Test
    fun hintsReactToTheTableAndVary() {
        assertEquals("Dusty Boots checks", TalkPlan.lastAction(context, cowboy.name))
        val talk = talkWith("Miss Quill" to "Shhh! I'm raising.")
        val random = Random(5)
        var last: String? = null
        val plans = (1..60).map { TalkPlan.make(context, cowboy, talk, random, last).also { p -> last = p.kind } }
        val hints = plans.map { it.hint }
        assertTrue(hints.any { it == "React to this: Dusty Boots checks." })
        assertTrue(hints.any { it.startsWith("Answer Miss Quill, who said \"Shhh! I'm raising.\"") })
        assertTrue(hints.any { it.contains("Tease") || it.contains("Ask") })
        assertTrue(hints.any { it.contains("board (Kd 7c 2h)") })
        assertTrue("many different hints", hints.toSet().size >= 8)
        assertTrue("never the same kind twice running", plans.zipWithNext().none { (a, b) -> a.kind == b.kind })
    }

    /** A model that returns [replies] in order (repeating the last), streaming each a word at a time. */
    private class ScriptedBackend(private vararg val replies: String) : LlmBackend {
        override val isReady = true
        var prompts = mutableListOf<List<ChatMessage>>()
        var grammars = mutableListOf<String?>()
        val reply: String get() = replies.first()
        override suspend fun generate(
            messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
            onText: (String) -> Boolean,
        ): String {
            val call = prompts.size
            prompts += messages
            grammars += grammar
            val out = replies[minOf(call, replies.lastIndex)]
            var i = 0
            while (i < out.length) {
                i = out.indexOf(' ', i + 1).let { if (it < 0) out.length else it }
                if (!onText(out.substring(0, i))) break
            }
            return out
        }
    }

    private val houseBot = object : PlayerAgent {
        override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit) = AgentReply(Decision.Check, "House!")
    }

    @Test
    fun aRepeatedLineNeverReachesTheBubble() = runBlocking {
        val talk = talkWith("Calamity Kate" to "Saddle up, partner.")
        val backend = ScriptedBackend("""{"action": "check", "amount": 0}""", """{"say": "Saddle up, partner."}""")
        val agent = LlmAgent(backend, cowboy, houseBot, talk, random = Random(2), alwaysTalks = true)
        val bubble = mutableListOf<String>()
        val reply = agent.decide(context) { bubble += it }
        assertEquals(Decision.Check, reply.decision)
        assertEquals("decide never waits for table talk", null, reply.say)
        assertEquals("only the decision call ran", 1, backend.prompts.size)
        val say = agent.talk(onChatter = { bubble += it })
        assertTrue("streamed: $bubble", bubble.none { "saddle" in it.lowercase() })
        // Swapped for a fresh House Bot line for the decision, or silence.
        assertTrue(say == null || say in BotLines.lines.getValue(com.bradflaugher.pokersi.engine.TalkMoment.CHECK))
        assertEquals(say, bubble.lastOrNull())
    }

    @Test
    fun thePromptSaysNotToMentionTheCards() = runBlocking {
        val backend = ScriptedBackend("""{"action": "check", "amount": 0}""", """{"say": "Yeehaw!"}""")
        val agent = LlmAgent(backend, cowboy, houseBot, TableTalk(), alwaysTalks = true)
        agent.decide(context)
        assertEquals(1, backend.prompts.size)
        agent.talk()
        assertEquals(2, backend.prompts.size)
        assertTrue(backend.prompts[1].last().content.contains("Keep your cards secret."))
    }

    @Test
    fun aSayCutOffByTheTokenLimitKeepsItsWholeWords() = runBlocking {
        val backend = ScriptedBackend("""{"action": "check", "amount": 0}""", """{"say": "Howdy, Miss Quill, my fri""")
        val bubble = mutableListOf<String>()
        val agent = LlmAgent(backend, cowboy, houseBot, TableTalk(), alwaysTalks = true)
        agent.decide(context)
        val say = agent.talk(onChatter = { bubble += it })
        assertEquals("Howdy, Miss Quill, my", say)
        assertTrue("streamed: $bubble", bubble.none { it.endsWith("fri") })
        // Punctuation ends a word, so a cut-off line ending in it is kept whole.
        val punct = ScriptedBackend("""{"action": "check", "amount": 0}""", """{"say": "Howdy, partner!""")
        val punctAgent = LlmAgent(punct, cowboy, houseBot, TableTalk(), alwaysTalks = true)
        punctAgent.decide(context)
        assertEquals("Howdy, partner!", punctAgent.talk())
        val paren = ScriptedBackend("""{"action": "check", "amount": 0}""", """{"say": "Howdy, (partner)""")
        val parenAgent = LlmAgent(paren, cowboy, houseBot, TableTalk(), alwaysTalks = true)
        parenAgent.decide(context)
        assertEquals("Howdy, (partner)", parenAgent.talk())
    }

    @Test
    fun anEmptySayWhileStreamingIsNotAFailure() = runBlocking {
        // A token that ends right after the opening quote: the say so far is "".
        var calls = 0
        val backend = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String {
                calls++
                if (calls == 1) return """{"action": "check", "amount": 0}"""
                val reply = """{"say": "Howdy there!"}"""
                onText(reply.substringBefore("Howdy"))
                onText(reply)
                return reply
            }
        }
        val agent = LlmAgent(backend, cowboy, houseBot, TableTalk(), alwaysTalks = true)
        val reply = agent.decide(context)
        assertEquals(Decision.Check, reply.decision)
        assertEquals("the model decided, not the House Bot", "Howdy there!", agent.talk())
    }

    @Test
    fun aFreshLineStreamsAndIsKept() = runBlocking {
        val talk = talkWith("Miss Quill" to "Shhh! I'm raising.")
        val backend = ScriptedBackend(
            """{"action": "check", "amount": 0}""",
            """{"say": "Howdy, Miss Quill, my horse says hush."}""",
        )
        val agent = LlmAgent(backend, cowboy, houseBot, talk, alwaysTalks = true)
        val bubble = mutableListOf<String>()
        val reply = agent.decide(context) { bubble += it }
        assertEquals(Decision.Check, reply.decision)
        assertEquals(null, reply.say)
        assertTrue("nothing streamed during decide", bubble.isEmpty())
        val say = agent.talk(onChatter = { bubble += it })
        assertEquals("Howdy, Miss Quill, my horse says hush.", say)
        assertTrue("it streamed", bubble.size > 2)
        // The agent doesn't record; the table does once the line is said.
        assertEquals(1, talk.recent(10).size)
        // Decision first (quiet), then a multi-turn follow-up that reuses the decision prefix.
        assertEquals(2, backend.prompts.size)
        assertTrue(backend.prompts[0][1].content.contains("Stay quiet this turn"))
        assertEquals(listOf("system", "user", "assistant", "user"), backend.prompts[1].map { it.role })
        assertEquals(backend.prompts[0][0], backend.prompts[1][0])
        assertEquals(backend.prompts[0][1], backend.prompts[1][1])
        assertTrue(backend.prompts[1].last().content.contains("Miss Quill: \"Shhh! I'm raising.\""))
        // Calling talk() a second time without a new decision is a no-op.
        assertEquals(null, agent.talk())
    }

    @Test
    fun theConsoleRecordsOnlyWhenEnabled() = runBlocking {
        AiLog.enabled = false
        val backend = ScriptedBackend("""{"action": "raise", "amount": 99999}""", """{"say": "Yeehaw!"}""")
        val agent1 = LlmAgent(backend, cowboy, houseBot, alwaysTalks = true)
        agent1.decide(context)
        agent1.talk()
        assertTrue(AiLog.entries.value.isEmpty())

        AiLog.enabled = true
        val backend2 = ScriptedBackend("""{"action": "raise", "amount": 99999}""", """{"say": "Yeehaw!"}""")
        val agent2 = LlmAgent(backend2, cowboy, houseBot, alwaysTalks = true)
        agent2.decide(context)
        agent2.talk()
        val kinds = AiLog.entries.value.map { it.kind }
        assertEquals(
            listOf(AiLogKind.PROMPT, AiLogKind.GRAMMAR, AiLogKind.REPLY, AiLogKind.DECISION, AiLogKind.PROMPT, AiLogKind.GRAMMAR, AiLogKind.REPLY),
            kinds,
        )
        val entries = AiLog.entries.value
        assertTrue(entries[0].body.contains("[system]") && entries[0].body.contains("[user]"))
        assertEquals(backend2.reply, entries[2].body)
        // Coerced: the console shows what the model asked for.
        assertTrue(entries[3].title, entries[3].title.startsWith("RAISE 1060 (model said RAISE 99999)"))
        AiLog.enabled = false
        assertTrue("switching off forgets", AiLog.entries.value.isEmpty())
    }

    @Test
    fun aFailedGenerationFallsBackAndSaysWhy() = runBlocking {
        AiLog.enabled = true
        val broken = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String = error("boom")
        }
        val reply = LlmAgent(broken, cowboy, houseBot, alwaysTalks = true).decide(context)
        assertEquals(AgentReply(Decision.Check, "House!"), reply)
        val error = AiLog.entries.value.last { it.kind == AiLogKind.ERROR }
        assertTrue(error.title, error.title.contains("House Bot decides (error: boom)"))
        assertNotEquals(0, AiLog.entries.value.size)
    }

    @Test
    fun aTalkFailureKeepsTheModelsDecisionAndStreamedWords() = runBlocking {
        val line = "Howdy there, my horse Biscuit says hush"
        var calls = 0
        val diesOnTalk = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String {
                calls++
                if (calls == 1) return """{"action": "raise", "amount": 120}"""
                onText("""{"say": "$line""")
                error("boom")
            }
        }
        var fallbackCalled = false
        val chatty = object : PlayerAgent {
            override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply {
                fallbackCalled = true
                onChatter("House!")
                return AgentReply(Decision.Check, "House!")
            }
        }
        val bubble = mutableListOf<String>()
        val agent = LlmAgent(diesOnTalk, cowboy, chatty, TableTalk(), alwaysTalks = true)
        val reply = agent.decide(context) { bubble += it }
        assertFalse("House Bot must not override a completed decision", fallbackCalled)
        assertEquals(Decision.RaiseTo(120), reply.decision)
        val say = agent.talk(onChatter = { bubble += it })
        // Up to its last whole word: the stream died, so "hush" may have been cut off.
        val kept = line.substringBeforeLast(' ')
        assertEquals("the model's line is kept", kept, say)
        assertTrue("streamed: $bubble", bubble.none { it == "House!" })
        assertEquals(kept, bubble.last())
    }

    @Test
    fun aTalkTimeoutKeepsTheModelsDecisionQuietly() = runBlocking {
        AiLog.enabled = true
        var calls = 0
        val slowTalk = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String {
                calls++
                if (calls == 1) return """{"action": "raise", "amount": 200}"""
                kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.delay(100) }
                return ""
            }
        }
        var fallbackCalled = false
        val fallback = object : PlayerAgent {
            override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply {
                fallbackCalled = true
                return AgentReply(Decision.Check, "House!")
            }
        }
        val agent = LlmAgent(slowTalk, cowboy, fallback, TableTalk(), alwaysTalks = true, talkTimeoutMs = 50)
        val reply = agent.decide(context)
        assertFalse("House Bot must not run when only talk timed out", fallbackCalled)
        assertEquals(Decision.RaiseTo(200), reply.decision)
        assertEquals(null, agent.talk())
        assertTrue("talk budget stop is not logged as an error", AiLog.entries.value.none { it.kind == AiLogKind.ERROR })
    }

    @Test
    fun fixedAmountActionStopsEarlyWithoutGeneratingTheAmount() = runBlocking {
        var stoppedEarly = false
        val streaming = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String {
                val pieces = listOf("{", "\"action\"", ": ", "\"check\"", ", ", "\"amount\"", ": ", "0", "}")
                val sb = StringBuilder()
                for (p in pieces) {
                    sb.append(p)
                    if (!onText(sb.toString())) {
                        stoppedEarly = sb.toString() == """{"action": "check""""
                        break
                    }
                }
                return sb.toString()
            }
        }
        val agent = LlmAgent(streaming, cowboy, houseBot, TableTalk(), alwaysTalks = true)
        val reply = agent.decide(context)
        assertEquals(Decision.Check, reply.decision)
        assertTrue("stopped as soon as the fixed action word closed", stoppedEarly)
    }

    @Test
    fun standaloneTalkGeneratesBanterWithoutDecisionOrHoleCards() = runBlocking {
        val backend = ScriptedBackend("""{"say": "My horse smells a bluff brewing!"}""")
        val agent = LlmAgent(backend, cowboy, houseBot, TableTalk())
        val bubble = mutableListOf<String>()
        val say = agent.talk(context) { bubble += it }
        assertEquals("My horse smells a bluff brewing!", say)
        assertTrue("streamed standalone banter", bubble.isNotEmpty())
        assertEquals(1, backend.prompts.size)
        // Reuses the exact same system prompt as decisions for KV-cache prefix reuse.
        assertEquals(PokerPrompt.build(context, cowboy)[0], backend.prompts[0][0])
        val joined = backend.prompts[0].joinToString("\n") { it.content }
        for (card in context.holeCards) {
            assertFalse("standalone banter prompt must never expose hole card $card", joined.contains(card.toString()))
        }
    }

    @Test
    fun idleTalkStillRunsAfterAQuietDecisionWhenTableTalkIsOn() = runBlocking {
        val backend = ScriptedBackend("""{"action": "check", "amount": 0}""", """{"say": "Yeehaw, your turn!"}""")
        val alwaysHigh = object : Random() {
            override fun nextBits(bitCount: Int) = (1 shl bitCount) - 1
        }
        val agent = LlmAgent(backend, cowboy, houseBot, TableTalk(), random = alwaysHigh, talks = { true })
        val reply = agent.decide(context)
        assertEquals(Decision.Check, reply.decision)
        assertEquals(null, reply.say)
        assertEquals("Yeehaw, your turn!", agent.talk())
    }

    @Test
    fun stalePendingTalkFromEarlierHandFallsBackToFreshStandaloneBanter() = runBlocking {
        val talk = TableTalk()
        val backend = ScriptedBackend("""{"action": "check", "amount": 0}""", """{"say": "Fresh hand, fresh luck!"}""")
        val agent = LlmAgent(backend, cowboy, houseBot, talk, alwaysTalks = true)
        agent.decide(context)
        // Later, in a new hand, someone else spoke before this seat was picked for idle banter.
        talk.record("Miss Quill", "Shhh, new hand!")
        val nextHand = context.copy(handNumber = context.handNumber + 1, history = listOf("Hand #${context.handNumber + 1}"))
        val say = agent.talk(nextHand)
        assertEquals("Fresh hand, fresh luck!", say)
        val talkPrompt = backend.prompts[1]
        assertEquals("used standalone banter instead of stale multi-turn cache", listOf("system", "user"), talkPrompt.map { it.role })
        assertTrue("sees latest table talk", talkPrompt[1].content.contains("Miss Quill: \"Shhh, new hand!\""))
        assertTrue("uses the new hand number", talkPrompt[1].content.contains("Hand #${nextHand.handNumber}"))
    }

    @Test
    fun aDecisionSalvagedBeforeTimeoutIsKept() = runBlocking {
        val lateTimeout = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String {
                onText("""{"action": "raise", "amount": 150}""")
                kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.delay(100) }
                return ""
            }
        }
        val reply = LlmAgent(lateTimeout, cowboy, houseBot, TableTalk(), alwaysTalks = false, talks = { false }).decide(context)
        assertEquals(Decision.RaiseTo(150), reply.decision)
        assertEquals(null, reply.say)
    }

    @Test
    fun aPartialRaiseDecisionStreamedBeforeTimeoutIsSalvagedAndCoerced() = runBlocking {
        val partialTimeout = object : LlmBackend {
            override val isReady = true
            override suspend fun generate(
                messages: List<ChatMessage>, grammar: String?, maxTokens: Int, temperature: Float, seed: Int, timeoutMs: Long,
                onText: (String) -> Boolean,
            ): String {
                onText("""{"action": "raise", "amount": 11""")
                kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.delay(100) }
                return ""
            }
        }
        val reply = LlmAgent(partialTimeout, cowboy, houseBot, TableTalk(), alwaysTalks = false, talks = { false }).decide(context)
        assertEquals(Decision.RaiseTo(context.legal.minRaiseTo!!), reply.decision)
        assertEquals(null, reply.say)
    }

    @Test
    fun tableOpeningUsesCannedGreetingInsteadOfLlmBanter() = runBlocking {
        val backend = ScriptedBackend("""{"say": "What a play!"}""")
        val talk = TableTalk()
        val greeter = cowboy.copy(greeting = "Howdy, partner! Pull up a saddle.")
        val opening = context.copy(
            handNumber = 1,
            street = "Pre-flop",
            board = emptyList(),
            history = listOf("Hand #1: Texas Hold'em", "You posts the small blind 5", "Calamity Kate posts the big blind 10"),
        )
        val agent = LlmAgent(backend, greeter, houseBot, talk)
        val bubble = mutableListOf<String>()
        val first = agent.talk(opening) { bubble += it }
        assertEquals("Howdy, partner! Pull up a saddle.", first)
        assertEquals(listOf("Howdy, partner! Pull up a saddle."), bubble)
        assertEquals("did not invoke LLM before anyone acted on Hand #1", 0, backend.prompts.size)

        // If the persona's greeting was already said, fall back to a fresh canned table greeting.
        talk.record(greeter.name, first!!)
        val second = agent.talk(opening)
        assertTrue("picked a fresh canned greeting: $second", second in BotLines.lines.getValue(com.bradflaugher.pokersi.engine.TalkMoment.GREETING))
        assertEquals(0, backend.prompts.size)
    }

    @Test
    fun openingHandHintsAvoidBlindsAsBetsLuckComplaintsAndCatchphrases() {
        val opening = context.copy(
            handNumber = 1,
            street = "Pre-flop",
            board = emptyList(),
            bigBlind = 10,
            seats = context.seats.map {
                when (it.seat) {
                    0 -> it.copy(betThisRound = 5, folded = false, allIn = false)
                    1 -> it.copy(betThisRound = 10, folded = false, allIn = false)
                    else -> it.copy(betThisRound = 0, folded = false, allIn = false)
                }
            },
            history = listOf("Hand #1: Texas Hold'em", "You posts the small blind 5", "Dusty Boots posts the big blind 10"),
        )
        val talk = TableTalk()
        val random = Random(9)
        var last: String? = null
        val plans = (1..200).map { TalkPlan.make(opening, cowboy, talk, random, last, alwaysSpeak = true).also { p -> last = p.kind } }
        assertTrue("blinds are not voluntary bets", plans.none { it.hint.contains("about that bet") })
        assertTrue("no complaining about luck on Hand #1", plans.none { it.hint.contains("luck tonight") })
        assertTrue("no action catchphrase before anyone acts on Hand #1", plans.none { it.catchphraseOk })
        // Standalone prompt on a quiet new hand (e.g. Hand #2 before action) tells the model nobody acted yet.
        val hand2Opening = opening.copy(handNumber = 2)
        val prompt = PokerPrompt.standaloneTalk(hand2Opening, cowboy, plans.first())[1].content
        assertTrue("tells model no one acted yet", prompt.contains("No one has acted yet this hand."))
    }
}
