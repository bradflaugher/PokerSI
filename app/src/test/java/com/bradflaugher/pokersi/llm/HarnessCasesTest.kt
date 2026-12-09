package com.bradflaugher.pokersi.llm

import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Bridges the JVM code and the desktop harness (tools/llm-harness). Both
 * tests do nothing unless POKERSI_HARNESS_CASES names a directory:
 *  - [dumpCases] writes every fixture's prompt and grammar there;
 *  - [checkReplies] parses the replies the harness wrote to `out/` with
 *    the real [LlmReply] parser and prints the decisions.
 */
class HarnessCasesTest {
    private val dir = System.getenv("POKERSI_HARNESS_CASES")?.let(::File)

    private fun personaFor(index: Int): Persona = Personas.handWritten[index % Personas.handWritten.size]

    @Test
    fun dumpCases() {
        assumeTrue(dir != null)
        dir!!.mkdirs()
        Fixtures.all.entries.forEachIndexed { i, (name, context) ->
            val seatName = context.seats.first { it.seat == context.seat }.name
            val persona = personaFor(i).copy(name = seatName)
            val plan = TalkPlan.make(context, persona, com.bradflaugher.pokersi.engine.TableTalk(), kotlin.random.Random(i + 1), alwaysSpeak = true)
            val quietMessages = PokerPrompt.build(context, persona, plan.copy(speak = false, catchphraseOk = false))
            File(dir, "$name.system.txt").writeText(quietMessages[0].content)
            File(dir, "$name.user.txt").writeText(quietMessages[1].content)
            File(dir, "$name.gbnf").writeText(PokerGrammar.forContext(context, speak = false))
            File(dir, "$name.talk.txt").writeText(PokerPrompt.talkFollowUp(persona, plan))
            File(dir, "$name.talk.gbnf").writeText(PokerGrammar.talk())
        }
    }

    @Test
    fun checkReplies() {
        val out = dir?.let { File(it, System.getenv("POKERSI_HARNESS_OUT") ?: "out") }
        assumeTrue(out != null && out.isDirectory)
        for ((name, context) in Fixtures.all) {
            val file = File(out, "$name.reply.txt")
            if (!file.exists()) continue
            for (line in file.readLines().filter { it.isNotBlank() }) {
                val reply = LlmReply.parse(line, context.legal, context.holeCards.size)
                println("$name: ${reply.decision} | ${reply.say}")
                assertNotNull("$name: no decision in $line", reply.decision)
            }
        }
    }
}
