package com.bradflaugher.pokersi.game

import com.bradflaugher.pokersi.engine.AgentReply
import com.bradflaugher.pokersi.engine.DecisionContext
import com.bradflaugher.pokersi.engine.PlayerAgent
import com.bradflaugher.pokersi.engine.TableTalk
import com.bradflaugher.pokersi.llm.EngineState
import com.bradflaugher.pokersi.llm.LlamaEngine
import com.bradflaugher.pokersi.llm.LlmAgent
import com.bradflaugher.pokersi.llm.Persona
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.Locale
import kotlin.random.Random

/**
 * Opponents played by the loaded model. Whether a model is loaded is checked
 * at every decision, not when the table is set up, so loading or unloading a
 * model mid-game takes effect on the next decision. With no model, the House
 * Bot fallback plays.
 */
class LlmBrains(private val engine: LlamaEngine, scope: CoroutineScope) : OpponentBrains {
    override val label: StateFlow<String> = engine.state
        .map(::labelFor)
        .stateIn(scope, SharingStarted.Eagerly, labelFor(engine.state.value))

    override val starting: StateFlow<Boolean> get() = engine.starting

    override fun onForeground() = engine.onForeground()

    override fun onBackground() = engine.onBackground()

    override fun agentFor(seat: Int, opponent: OpponentProfile, fallback: PlayerAgent, talk: TableTalk, talks: () -> Boolean): PlayerAgent {
        // Seeded afresh at every table, so a familiar face doesn't replay the same talk.
        val llm = LlmAgent(engine, opponent.toPersona(), fallback, talk, random = Random(opponent.avatarSeed xor System.nanoTime()), talks = talks)
        return object : PlayerAgent {
            override suspend fun decide(context: DecisionContext, onChatter: (String) -> Unit): AgentReply =
                if (engine.awaitReady()) llm.decide(context, onChatter) else fallback.decide(context, onChatter)

            override suspend fun talk(context: DecisionContext?, onChatter: (String) -> Unit): String? =
                if (engine.isReady) llm.talk(context, onChatter) else null
        }
    }

    private fun labelFor(state: EngineState): String = when (state) {
        is EngineState.Ready -> state.name.uppercase(Locale.US)
        is EngineState.Loading -> "LOADING ${state.name.uppercase(Locale.US)}…"
        else -> HOUSE_LABEL
    }

    companion object {
        const val HOUSE_LABEL = "HOUSE BOT"
    }
}

/** The LLM persona for a table profile: the House Bot style's numbers become the persona's traits. */
fun OpponentProfile.toPersona(): Persona = Persona(
    name = name,
    bio = bio,
    voice = voice.ifEmpty { "a quirky, cheerful poker player" },
    catchphrase = catchphrase,
    tightness = style.tightness.toFloat(),
    aggression = style.aggression.toFloat(),
    bluffiness = (style.bluffing / 0.35).coerceIn(0.0, 1.0).toFloat(),
    seed = avatarSeed,
    greeting = greeting,
)
