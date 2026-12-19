package com.bradflaugher.pokersi.llm

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import com.bradflaugher.pokersi.debug.AiLog
import com.bradflaugher.pokersi.debug.AiLogKind
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** What the engine is doing, for the UI. */
sealed interface EngineState {
    /** Built with `-PskipNative` or the native library is missing: House Bot only. */
    data object Unavailable : EngineState
    data object NoModel : EngineState
    data class Loading(val modelId: String, val name: String) : EngineState
    data class Ready(val modelId: String, val name: String, val description: String) : EngineState
    data class Failed(val message: String) : EngineState
}

/** Thrown by [LlamaEngine.generate] when no model is loaded. */
class NoModelException : IllegalStateException("No model loaded")

/**
 * Whether a model fits in this phone's memory. llama.cpp maps the weights,
 * but every token touches all of them, so in practice they must stay
 * resident, plus the KV cache and compute buffers. Loading something far
 * bigger than RAM gets the app killed by the low-memory killer instead of
 * failing cleanly, so the engine refuses it up front.
 */
object MemoryCheck {
    /** Rough RAM a loaded model needs: weights, a 2K-token KV cache and compute buffers. */
    fun estimateBytes(modelBytes: Long): Long = modelBytes + modelBytes / 5 + (256L shl 20)

    /** Why [modelBytes] can't be loaded on a phone with [totalMem] RAM, [availMem] of it free; null when it fits. */
    fun problem(name: String, modelBytes: Long, totalMem: Long, availMem: Long): String? {
        if (modelBytes <= 0 || totalMem <= 0) return null
        val need = estimateBytes(modelBytes)
        return when {
            need > totalMem * 0.7 ->
                "$name is too big for this phone: it needs about ${gb(need)} of memory and the phone has ${gb(totalMem)}. Try a smaller model."
            need > availMem + totalMem / 4 ->
                "Not enough free memory for $name right now (needs about ${gb(need)}, ${gb(availMem)} free). Close some apps and try again."
            else -> null
        }
    }

    private fun gb(bytes: Long): String = String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
}

/**
 * The app's one llama.cpp instance: owns at most one loaded model and runs
 * every native call on a single dedicated thread, so calls never overlap
 * (a load or unload waits for a generation in flight, which it cancels
 * first). Use [get] for the shared instance. The last loaded model is
 * remembered and loaded again on the next start, off the main thread.
 */
class LlamaEngine private constructor(context: Context) : LlmBackend {
    private val app = context.applicationContext
    private val prefs by lazy { app.getSharedPreferences("llama_engine", Context.MODE_PRIVATE) }

    // Big stack: llama.cpp's Jinja template renderer is recursive.
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(null, r, "llama", 16L shl 20).apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // NoModel until the library check on the llama thread says otherwise (loading
    // the native libraries is too slow for the main thread).
    private val _state = MutableStateFlow<EngineState>(EngineState.NoModel)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _starting = MutableStateFlow(true)

    /**
     * True from process start until the engine has settled: the native libraries are
     * loaded and the model remembered from last time is loaded (or failed, or there is
     * none). The boot screen waits for it, but not for long.
     */
    val starting: StateFlow<Boolean> = _starting.asStateFlow()

    /** True while an automatic foreground or post-error reload is queued or running. */
    private val _recovering = MutableStateFlow(false)

    /** Lifecycle and error-driven reload policy (uses elapsedRealtime so Doze sleep counts). */
    private val recovery = EngineRecovery()
    private fun clockMs(): Long = SystemClock.elapsedRealtime()

    /** Model expected to be loaded in this session (cleared only by explicit [unload] or permanent failure). */
    @Volatile private var activeModel: LocalModel? = null
    /** Model IDs that have already loaded cleanly in this process (a later native failure is transient). */
    private val loadedModelIds = mutableSetOf<String>()

    private enum class LoadOutcome { Loaded, TransientFailure, PermanentFailure }

    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                releaseForBackgroundMemory("memory trim $level")
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            releaseForBackgroundMemory("low memory")
        }
    }

    /** Sets [state] and notes the change in the debug console. */
    private fun setState(next: EngineState) {
        _state.value = next
        AiLog.add(if (next is EngineState.Failed) AiLogKind.ERROR else AiLogKind.ENGINE, ENGINE, {
            when (next) {
                EngineState.Unavailable -> "native library not built: House Bot only"
                EngineState.NoModel -> "no model loaded"
                is EngineState.Loading -> "loading ${next.name}"
                is EngineState.Ready -> "ready: ${next.name}"
                is EngineState.Failed -> "load failed: ${next.message}"
            }
        }, { (next as? EngineState.Ready)?.description.orEmpty() })
    }

    /**
     * Native handle. Written only on [dispatcher], and only under [handleLock]
     * so that [cancelGeneration] (any thread) never signals a freed engine.
     */
    @Volatile private var handle = 0L
    private val handleLock = Any()
    private val nextGenId = AtomicLong(0L)
    /** ID of the generation currently executing inside native code, or 0 when idle. Guarded by [handleLock]. */
    private var activeGenId = 0L
    /** ID of the most recent generation for which [cancelGeneration] signalled native cancel. Guarded by [handleLock]. */
    private var cancelledGenId = 0L
    private var descriptor: ParcelFileDescriptor? = null

    /** True once the native library check has run. Read/written on [dispatcher] only. */
    private var initialized = false

    /** True once the native library is known to be loaded. Read on [dispatcher]. */
    private var available = false

    override val isReady: Boolean get() = state.value is EngineState.Ready && handle != 0L && !_recovering.value

    override suspend fun awaitReady(maxWaitMs: Long): Boolean {
        if (isReady) return true
        if (!_recovering.value && state.value !is EngineState.Loading) return false
        withTimeoutOrNull(maxWaitMs) {
            combine(state, _recovering) { s, rec -> !rec && s !is EngineState.Loading }.first { it }
        }
        return isReady
    }

    /** Threads for inference: the big cores, roughly. */
    private val threads: Int = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 4)

    init {
        app.registerComponentCallbacks(memoryCallbacks)
        scope.launch(dispatcher) {
            // Native init and the remembered model load start at once, behind the boot screen
            // (which waits a moment for [starting] to clear), at background priority so the
            // menu's animations stay smooth if it shows first; then normal priority again.
            val current = Thread.currentThread()
            val prevPriority = current.priority
            current.priority = Thread.MIN_PRIORITY + 1
            try {
                if (!ensureInitializedOnThread()) return@launch
                if (handle != 0L) return@launch // An explicit load() already succeeded.
                val crashed = prefs.getString(KEY_LOADING, null)
                if (crashed != null) {
                    // The last load never finished: the process died in it (out of memory,
                    // or a file llama.cpp chokes on). Don't crash again on every start.
                    activeModel = null
                    forget()
                    setState(EngineState.Failed(
                        "$crashed didn't finish loading last time (the phone may have run out of memory), so it wasn't loaded again.",
                    ))
                    return@launch
                }
                val remembered = rememberedModel() ?: return@launch
                activeModel = remembered
                if (loadOnThread(remembered) == LoadOutcome.PermanentFailure) {
                    activeModel = null
                    forget()
                }
            } finally {
                current.priority = prevPriority
                _starting.value = false
            }
        }
    }

    /** Called when the app leaves the foreground: stops active work and starts the background timer. */
    fun onBackground() {
        recovery.onBackground(clockMs())
        cancelGeneration()
    }

    /**
     * Called when the app returns to the foreground: proactively reloads the model if it was
     * released under memory pressure, left unloaded after an error, or sat idle in the background
     * long enough for Android to evict mmap pages or throttle the worker threadpool.
     */
    fun onForeground() {
        val now = clockMs()
        if (_starting.value) {
            recovery.markForeground(now)
            return
        }
        val target = activeModel
        val reason = recovery.onForeground(now, hasLoadedHandle = handle != 0L, hasExpectedModel = target != null) ?: return
        if (target == null) {
            recovery.onRecoveryAborted()
            return
        }
        startRecoveryReload(target, reason)
    }

    private fun releaseForBackgroundMemory(detail: String) {
        if (activeModel == null || handle == 0L) return
        if (!recovery.onBackgroundMemoryTrim()) return
        cancelGeneration()
        scope.launch(dispatcher) {
            if (recovery.isInForeground() || activeModel == null || handle == 0L) return@launch
            AiLog.note(AiLogKind.ENGINE, ENGINE, "releasing model in background ($detail)")
            freeCurrent()
            if (available) setState(EngineState.NoModel)
        }
    }

    private fun maybeRecover(kind: EngineRecovery.FailureKind) {
        val target = activeModel ?: return
        val reason = recovery.onGenerationFailure(clockMs(), kind, hasExpectedModel = true) ?: return
        startRecoveryReload(target, reason)
    }

    private fun startRecoveryReload(target: LocalModel, reason: String) {
        _recovering.value = true
        AiLog.note(AiLogKind.ENGINE, ENGINE, "reloading ${target.name} ($reason)")
        cancelGeneration()
        scope.launch(dispatcher) {
            try {
                // Respect an explicit unload() or model switch that happened while this reload was queued.
                val current = activeModel
                if (current == null || current.id != target.id) {
                    recovery.onRecoveryAborted()
                    return@launch
                }
                if (loadOnThread(current) == LoadOutcome.PermanentFailure) {
                    activeModel = null
                }
            } finally {
                if (recovery.isRecovering()) recovery.onRecoveryAborted()
                _recovering.value = false
            }
        }
    }

    /** Initializes native backends once on [dispatcher]; safe to call from both startup and explicit [load]. */
    private fun ensureInitializedOnThread(): Boolean {
        if (initialized) return available
        initialized = true
        available = LlamaNative.available
        if (!available) {
            setState(EngineState.Unavailable)
            return false
        }
        LlamaNative.init(app.applicationInfo.nativeLibraryDir)
        return true
    }

    /**
     * Loads [model] (unloading any current one) and remembers it for the next
     * start. Returns false, with [state] set to [EngineState.Failed], when it
     * can't be loaded.
     */
    suspend fun load(model: LocalModel): Boolean {
        if (model.location == null) return false
        activeModel = model
        cancelGeneration()
        return withContext(dispatcher) {
            val outcome = loadOnThread(model)
            if (outcome == LoadOutcome.PermanentFailure && activeModel?.id == model.id) {
                activeModel = null
            }
            outcome == LoadOutcome.Loaded
        }
    }

    /** On [dispatcher] only. */
    private fun loadOnThread(model: LocalModel): LoadOutcome {
        recovery.onLoadStarted()
        if (!ensureInitializedOnThread()) {
            recovery.onLoadFinished(false)
            return LoadOutcome.PermanentFailure
        }
        val location = model.location ?: run {
            recovery.onLoadFinished(false)
            return LoadOutcome.PermanentFailure
        }
        freeCurrent()
        setState(EngineState.Loading(model.id, model.name))
        val (path, size) = try {
            when (location) {
                is ModelLocation.FilePath -> {
                    if (!location.file.isFile) throw FileNotFoundException("the file is gone")
                    location.file.path to location.file.length()
                }
                is ModelLocation.Document -> {
                    val pfd = app.contentResolver.openFileDescriptor(location.uri, "r")
                        ?: throw FileNotFoundException("no access")
                    descriptor = pfd
                    "fd:${pfd.fd}" to pfd.statSize
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "open failed", e)
            closeDescriptor()
            setState(EngineState.Failed("Can't open ${model.name}: ${e.message}"))
            recovery.onLoadFinished(false)
            // Missing files and revoked SAF grants are permanent; transient provider I/O errors
            // (e.g. a document provider restarting after boot/wake) should keep the model remembered.
            val permanent = e is FileNotFoundException || e is SecurityException
            return if (permanent) LoadOutcome.PermanentFailure else LoadOutcome.TransientFailure
        }
        val memory = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        MemoryCheck.problem(model.name, size, memory.totalMem, memory.availMem)?.let { why ->
            closeDescriptor()
            setState(EngineState.Failed(why))
            recovery.onLoadFinished(false)
            return LoadOutcome.TransientFailure
        }
        // Marks the load in progress until it returns (see init).
        prefs.edit(commit = true) { putString(KEY_LOADING, model.name) }
        val h = try {
            LlamaNative.loadModel(path, threads, CONTEXT_SIZE)
        } finally {
            prefs.edit(commit = true) { remove(KEY_LOADING) }
        }
        return if (h == 0L) {
            closeDescriptor()
            setState(EngineState.Failed("${model.name} didn't load. The file may be damaged or too big for this phone."))
            recovery.onLoadFinished(false)
            // If this exact model already loaded cleanly in this session, a later native load failure
            // is transient memory pressure rather than a corrupt file — keep auto-recovery armed.
            if (model.id in loadedModelIds) LoadOutcome.TransientFailure else LoadOutcome.PermanentFailure
        } else {
            synchronized(handleLock) { handle = h }
            loadedModelIds += model.id
            activeModel = model
            remember(model)
            setState(EngineState.Ready(model.id, model.name, LlamaNative.describe(h)))
            recovery.onLoadFinished(true)
            LoadOutcome.Loaded
        }
    }

    /** Unloads the model and forgets it, so it isn't loaded on the next start. */
    suspend fun unload() {
        activeModel = null
        recovery.onExplicitUnload()
        _recovering.value = false
        cancelGeneration()
        withContext(dispatcher) {
            freeCurrent()
            forget()
            if (available) setState(EngineState.NoModel)
        }
    }

    /**
     * Generates a reply to [messages], constrained by [grammar] (GBNF, or
     * null for free text). [onText] gets the whole reply so far after each
     * token, on the inference thread, and returns false to stop early.
     * Cancelling the calling coroutine stops
     * generation promptly; after [timeoutMs] it throws
     * [kotlinx.coroutines.TimeoutCancellationException].
     */
    override suspend fun generate(
        messages: List<ChatMessage>,
        grammar: String?,
        maxTokens: Int,
        temperature: Float,
        seed: Int,
        timeoutMs: Long,
        onText: (String) -> Boolean,
    ): String {
        val genId = nextGenId.incrementAndGet()
        val tokensEmitted = AtomicInteger(0)
        // The native call runs as its own job on the single inference thread, so a
        // timeout or cancellation returns to the caller at once instead of waiting
        // for native to unwind. Cancellation is scoped to [genId] under [handleLock],
        // so a late cancel from an interrupted idle-talk call can never cancel the
        // next bot's decision after it starts on [dispatcher].
        val work = scope.async(dispatcher) {
            val job = currentCoroutineContext()
            job.ensureActive()
            val h = synchronized(handleLock) {
                if (!job.isActive) throw CancellationException()
                val current = handle
                if (current != 0L) activeGenId = genId
                current
            }
            if (h == 0L) {
                maybeRecover(EngineRecovery.FailureKind.HANDLE_MISSING)
                throw NoModelException()
            }
            var stoppedEarly = false
            try {
                val text = StringBuilder()
                val result = LlamaNative.generate(
                    h,
                    messages.map { it.role }.toTypedArray(),
                    messages.map { it.content }.toTypedArray(),
                    grammar,
                    maxTokens,
                    temperature,
                    seed,
                ) { piece ->
                    tokensEmitted.incrementAndGet()
                    text.append(piece)
                    // Checked every token: a cancel that raced the native flag reset still stops it.
                    val keepGoing = job.isActive && onText(text.toString())
                    if (!keepGoing && job.isActive) stoppedEarly = true
                    keepGoing
                }
                val wasCancelled = synchronized(handleLock) { cancelledGenId == genId }
                if (job.isActive && !wasCancelled) {
                    if (result.isNotEmpty() || stoppedEarly) {
                        recovery.onGenerationSuccess()
                    } else {
                        maybeRecover(EngineRecovery.FailureKind.EMPTY_REPLY)
                    }
                }
                result
            } finally {
                synchronized(handleLock) {
                    if (activeGenId == genId) activeGenId = 0L
                }
            }
        }
        return try {
            withTimeout(timeoutMs) { work.await() }
        } catch (e: TimeoutCancellationException) {
            work.cancel()
            cancelGeneration(genId)
            scheduleCancelRetry(genId)
            val kind = if (tokensEmitted.get() == 0) {
                EngineRecovery.FailureKind.TIMEOUT_NO_TOKENS
            } else {
                EngineRecovery.FailureKind.TIMEOUT_PARTIAL
            }
            maybeRecover(kind)
            throw e
        } catch (e: CancellationException) {
            work.cancel()
            cancelGeneration(genId)
            scheduleCancelRetry(genId)
            throw e
        } catch (e: NoModelException) {
            throw e
        } catch (e: Exception) {
            maybeRecover(EngineRecovery.FailureKind.NATIVE_ERROR)
            throw e
        }
    }

    /**
     * Re-signals native cancel once after a brief beat if [genId] is still running,
     * closing the narrow window where an initial cancel arrives just before C++ resets
     * `engine->cancelled` at the top of `pokersi::generate`.
     */
    private fun scheduleCancelRetry(genId: Long) {
        scope.launch {
            delay(50L)
            cancelGeneration(genId)
        }
    }

    /** Signals native cancel; when [expectedGenId] is set, only cancels if that exact call is still in native code. */
    private fun cancelGeneration(expectedGenId: Long? = null) {
        synchronized(handleLock) {
            if (expectedGenId != null && activeGenId != expectedGenId) return
            if (activeGenId != 0L) cancelledGenId = activeGenId
            handle.takeIf { it != 0L }?.let {
                AiLog.note(AiLogKind.ENGINE, ENGINE, "cancel signalled")
                LlamaNative.cancel(it)
            }
        }
    }

    /** On [dispatcher] only. */
    private fun freeCurrent() {
        val h = synchronized(handleLock) { handle.also { handle = 0L } }
        if (h != 0L) LlamaNative.freeModel(h)
        closeDescriptor()
    }

    private fun closeDescriptor() {
        try {
            descriptor?.close()
        } catch (_: Exception) {
        }
        descriptor = null
    }

    private fun forget() = prefs.edit { clear() }

    private fun remember(model: LocalModel) {
        val location = model.location ?: return
        prefs.edit {
            putString(KEY_ID, model.id)
            putString(KEY_NAME, model.name)
            putString(KEY_FILE, model.fileName)
            when (location) {
                is ModelLocation.FilePath -> putString(KEY_PATH, location.file.path).remove(KEY_URI)
                is ModelLocation.Document -> putString(KEY_URI, location.uri.toString()).remove(KEY_PATH)
            }
        }
    }

    private fun rememberedModel(): LocalModel? {
        val id = prefs.getString(KEY_ID, null) ?: return null
        val location = prefs.getString(KEY_PATH, null)?.let { ModelLocation.FilePath(File(it)) }
            ?: prefs.getString(KEY_URI, null)?.toUri()?.let { ModelLocation.Document(it) }
            ?: return null
        // A model since dropped from the catalog is listed as the player's own file, by location.
        val catalog = ModelCatalog.byId(id)
        return LocalModel(
            id = if (catalog != null) id else location.customId,
            name = prefs.getString(KEY_NAME, null) ?: id,
            fileName = prefs.getString(KEY_FILE, null) ?: "",
            sizeBytes = 0,
            location = location,
            catalog = catalog,
        )
    }

    companion object {
        private const val TAG = "LlamaEngine"
        private const val ENGINE = "ENGINE"
        const val CONTEXT_SIZE = 2048
        private const val KEY_ID = "id"
        private const val KEY_NAME = "name"
        private const val KEY_FILE = "file"
        private const val KEY_PATH = "path"
        private const val KEY_URI = "uri"
        private const val KEY_LOADING = "loading"

        // Holds only the application context.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: LlamaEngine? = null

        /** The app-wide engine. */
        fun get(context: Context): LlamaEngine =
            instance ?: synchronized(this) { instance ?: LlamaEngine(context).also { instance = it } }
    }
}
