// PokerSI's llama.cpp glue, free of JNI so the desktop harness
// (tools/llm-harness) runs exactly the code the app does.
//
// One Engine per loaded model: the model, one context, and the model's chat
// templates. Every generate() call starts from an empty KV cache (each poker
// decision is a fresh, self-contained prompt), formats the messages with the
// model's own chat template (thinking off), and samples with an optional GBNF
// grammar so the reply is always machine-readable.
//
// Calls on one Engine must not overlap. cancel() is the exception and may be
// called from any thread.
//
// Define POKERSI_LOGI/LOGW/LOGE before including to route the logs.

#pragma once

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <functional>
#include <memory>
#include <string>
#include <utility>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"
#include "common.h"
#include "chat.h"

#ifndef POKERSI_LOGI
#define POKERSI_LOGI(...) (std::fprintf(stderr, __VA_ARGS__), std::fputc('\n', stderr))
#define POKERSI_LOGW(...) (std::fprintf(stderr, __VA_ARGS__), std::fputc('\n', stderr))
#define POKERSI_LOGE(...) (std::fprintf(stderr, __VA_ARGS__), std::fputc('\n', stderr))
#endif

namespace pokersi {

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    ggml_threadpool *tp_gen = nullptr;
    ggml_threadpool *tp_batch = nullptr;
    decltype(ggml_threadpool_free) *tp_free = nullptr;
    common_chat_templates_ptr templates;
    std::vector<llama_token> cached_tokens;  // tokens currently in sequence 0 of the KV cache
    std::atomic<bool> cancelled{false};
};

/** Timings of the last generate() call, for the harness and logs. */
struct GenerateStats {
    int prompt_tokens = 0;
    int prompt_cached = 0;  // prompt tokens reused from the KV cache
    int generated_tokens = 0;
    double prompt_ms = 0;
    double generate_ms = 0;
    int grammar_resamples = 0;  // tokens where the free pick broke the grammar
};

// Java's modified UTF-8 can't take every byte sequence a model emits (a piece
// may end mid-character). Keep only complete, valid UTF-8 sequences.
inline std::string valid_utf8_prefix(const std::string &s) {
    size_t i = 0, last_good = 0;
    while (i < s.size()) {
        unsigned char c = s[i];
        size_t len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 0;
        if (len == 0) { i++; last_good = i; continue; }  // stray byte: skip it
        if (i + len > s.size()) break;
        i += len;
        last_good = i;
    }
    return s.substr(0, last_good);
}

inline common_chat_templates_ptr init_templates(llama_model *model) {
    try {
        return common_chat_templates_init(model, "");
    } catch (const std::exception &e) {
        POKERSI_LOGW("model chat template unusable (%s), falling back to ChatML", e.what());
    }
    try {
        return common_chat_templates_init(model, "chatml");
    } catch (const std::exception &e) {
        POKERSI_LOGE("ChatML template failed too (%s)", e.what());
    }
    return nullptr;
}

/** [path] is a filesystem path or "fd:N". Returns null on failure. */
inline Engine *load(const std::string &path, int n_threads, int n_ctx) {
    const int n_threads_batch = std::max(1, n_threads);
    // Single-token decode is memory-bandwidth bound on mobile: 2 persistent
    // threads stay on the fastest big/prime cores, avoid dragging in throttled
    // little cores, and cut barrier contention and heat in half.
    const int n_threads_gen = std::max(1, std::min(n_threads_batch, 2));

    auto try_load = [&](bool use_extra_bufts) -> std::pair<llama_model *, llama_context *> {
        llama_model_params mparams = llama_model_default_params();
        mparams.load_mode = LLAMA_LOAD_MODE_MMAP;  // also works for "fd:N" in the android fork
        mparams.n_gpu_layers = 0;
        mparams.use_extra_bufts = use_extra_bufts;
#ifdef __ANDROID__
        // Pin explicitly to the CPU backend so dynamic backend discovery never
        // probes or reserves non-CPU buffers on Android devices.
        ggml_backend_dev_t cpu_devices[2] = {ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU), nullptr};
        if (cpu_devices[0] != nullptr) {
            mparams.devices = cpu_devices;
        }
#endif
        llama_model *m = llama_model_load_from_file(path.c_str(), mparams);
        if (m == nullptr) return {nullptr, nullptr};

        const int n_ctx_train = llama_model_n_ctx_train(m);
        const int effective_ctx = (n_ctx_train > 0)
            ? std::min(std::max(n_ctx, 1), n_ctx_train)
            : std::max(n_ctx, 1);
        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = static_cast<uint32_t>(effective_ctx);
        cparams.n_batch = static_cast<uint32_t>(std::min(effective_ctx, 1024));
        cparams.n_ubatch = static_cast<uint32_t>(std::min<uint32_t>(cparams.n_batch, 512));
        cparams.n_threads = n_threads_gen;
        cparams.n_threads_batch = n_threads_batch;
        llama_context *c = llama_init_from_model(m, cparams);
        if (c == nullptr) {
            llama_model_free(m);
            return {nullptr, nullptr};
        }
        return {m, c};
    };

    bool used_repack = true;
    std::pair<llama_model *, llama_context *> loaded = try_load(true);
    if (loaded.first == nullptr || loaded.second == nullptr) {
        // Extra buffer repacking copies quantized weights into anonymous heap RAM;
        // if memory is tight, retry once with pure mmap.
        POKERSI_LOGW("load with extra buffers failed for %s; retrying with mmap only", path.c_str());
        used_repack = false;
        loaded = try_load(false);
    }
    llama_model *model = loaded.first;
    llama_context *ctx = loaded.second;
    if (model == nullptr || ctx == nullptr) {
        POKERSI_LOGE("could not load model/context for %s", path.c_str());
        return nullptr;
    }
    auto *engine = new Engine();
    engine->model = model;
    engine->ctx = ctx;
    engine->templates = init_templates(model);

    // Attach persistent poll=0 threadpools so llama_decode never spawns/joins
    // disposable pthreads per token or busy-spins at barriers (poll=50 causes
    // severe big.LITTLE barrier livelock and thermal spikes on Android).
    if (auto *cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)) {
        auto *reg = ggml_backend_dev_backend_reg(cpu_dev);
        auto *tp_new = reinterpret_cast<decltype(ggml_threadpool_new) *>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new"));
        auto *tp_free = reinterpret_cast<decltype(ggml_threadpool_free) *>(
            ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free"));
        if (tp_new != nullptr && tp_free != nullptr) {
            engine->tp_free = tp_free;
            ggml_threadpool_params p_gen = ggml_threadpool_params_default(n_threads_gen);
            p_gen.poll = 0;
            p_gen.paused = false;
            engine->tp_gen = tp_new(&p_gen);
            if (n_threads_batch == n_threads_gen) {
                engine->tp_batch = engine->tp_gen;
            } else {
                ggml_threadpool_params p_batch = ggml_threadpool_params_default(n_threads_batch);
                p_batch.poll = 0;
                p_batch.paused = false;
                engine->tp_batch = tp_new(&p_batch);
            }
            if (engine->tp_gen != nullptr && engine->tp_batch != nullptr) {
                llama_attach_threadpool(ctx, engine->tp_gen, engine->tp_batch);
            } else {
                if (engine->tp_batch != nullptr && engine->tp_batch != engine->tp_gen) tp_free(engine->tp_batch);
                if (engine->tp_gen != nullptr) tp_free(engine->tp_gen);
                engine->tp_gen = nullptr;
                engine->tp_batch = nullptr;
            }
        }
    }

    // cancel() must also stop a llama_decode that is already running: on a slow
    // phone one prompt batch can take many seconds. ggml checks this between
    // graph nodes and llama_decode then returns an error.
    llama_set_abort_callback(
        ctx, [](void *data) { return static_cast<Engine *>(data)->cancelled.load(); }, engine);
    POKERSI_LOGI("loaded %s (ctx=%u, threads: gen=%d, batch=%d, poll=0, repack=%d)",
                 path.c_str(), llama_n_ctx(ctx), n_threads_gen, n_threads_batch, used_repack ? 1 : 0);
    return engine;
}

inline void free_engine(Engine *engine) {
    if (engine == nullptr) return;
    engine->templates.reset();
    if (engine->ctx) {
        if (engine->tp_gen != nullptr || engine->tp_batch != nullptr) {
            llama_detach_threadpool(engine->ctx);
            if (engine->tp_free != nullptr) {
                if (engine->tp_batch != nullptr && engine->tp_batch != engine->tp_gen) {
                    engine->tp_free(engine->tp_batch);
                }
                if (engine->tp_gen != nullptr) {
                    engine->tp_free(engine->tp_gen);
                }
            }
            engine->tp_gen = nullptr;
            engine->tp_batch = nullptr;
        }
        llama_free(engine->ctx);
    }
    if (engine->model) llama_model_free(engine->model);
    delete engine;
}

inline std::string describe(Engine *engine) {
    if (engine == nullptr || engine->model == nullptr) return {};
    char buf[256];
    llama_model_desc(engine->model, buf, sizeof(buf));
    return buf;
}

inline std::string apply_template(Engine *engine, const std::vector<common_chat_msg> &messages) {
    if (engine->templates) {
        common_chat_templates_inputs inputs;
        inputs.messages = messages;
        inputs.add_generation_prompt = true;
        inputs.enable_thinking = false;
        inputs.use_jinja = true;
        try {
            return common_chat_templates_apply(engine->templates.get(), inputs).prompt;
        } catch (const std::exception &e) {
            POKERSI_LOGW("jinja chat template failed (%s), trying the built-in templates", e.what());
        }
        inputs.use_jinja = false;
        try {
            return common_chat_templates_apply(engine->templates.get(), inputs).prompt;
        } catch (const std::exception &e) {
            POKERSI_LOGW("built-in chat template failed (%s), using ChatML", e.what());
        }
    }
    std::string prompt;
    for (const auto &m : messages) {
        prompt += "<|im_start|>" + m.role + "\n" + m.content + "<|im_end|>\n";
    }
    prompt += "<|im_start|>assistant\n";
    return prompt;
}

inline double ms_since(const int64_t start_us) { return (ggml_time_us() - start_us) / 1000.0; }

/**
 * Samples one token. Like llama.cpp's common_sampler: sample from the plain
 * chain first and only run the grammar when the pick breaks it. When a
 * resample is needed, check progressive top-K slices (128, 1024, 8192)
 * without refilling or re-checking earlier rejected tiers, falling back to
 * the remaining vocabulary only if none of those tokens are legal. Checks
 * [cancelled] between tiers so a cancelled idle talk unwinds promptly.
 * Accepts the token into both samplers; returns LLAMA_TOKEN_NULL if cancelled.
 */
inline llama_token sample(llama_context *ctx, llama_sampler *chain, llama_sampler *grammar,
                          std::vector<llama_token_data> &cur, int *resamples = nullptr,
                          const std::atomic<bool> *cancelled = nullptr) {
    if (cancelled && cancelled->load()) return LLAMA_TOKEN_NULL;
    const float *logits = llama_get_logits_ith(ctx, -1);
    if (logits == nullptr) return LLAMA_TOKEN_NULL;
    const llama_vocab *vocab = llama_model_get_vocab(llama_get_model(ctx));
    if (vocab == nullptr) return LLAMA_TOKEN_NULL;
    const int n_vocab = llama_vocab_n_tokens(vocab);
    if (n_vocab <= 0) return LLAMA_TOKEN_NULL;
    auto pick_selected = [](const llama_token_data_array &arr) -> llama_token {
        if (arr.selected < 0 || static_cast<size_t>(arr.selected) >= arr.size) return LLAMA_TOKEN_NULL;
        return arr.data[arr.selected].id;
    };
    auto fill = [&]() {
        cur.resize(n_vocab);
        for (llama_token id = 0; id < n_vocab; id++) cur[id] = llama_token_data{id, logits[id], 0.0f};
    };
    fill();
    llama_token_data_array cur_p = {cur.data(), cur.size(), -1, false};
    llama_sampler_apply(chain, &cur_p);
    llama_token token = pick_selected(cur_p);
    if (token == LLAMA_TOKEN_NULL) return LLAMA_TOKEN_NULL;
    if (grammar != nullptr) {
        llama_token_data single = {token, 1.0f, 0.0f};
        llama_token_data_array single_p = {&single, 1, -1, false};
        llama_sampler_apply(grammar, &single_p);
        if (std::isinf(single_p.data[0].logit)) {
            if (resamples) (*resamples)++;
            // Refill once and partition progressively: [0..128), [128..1024),
            // [1024..8192), then [8192..n_vocab). Each tier only scans the new
            // slice, avoiding redundant full-vocab copies and grammar checks.
            fill();
            static constexpr size_t kTiers[] = {128, 1024, 8192};
            size_t prev_k = 0;
            bool picked = false;
            auto cmp = [](const llama_token_data &a, const llama_token_data &b) { return a.logit > b.logit; };
            for (size_t k : kTiers) {
                if (cancelled && cancelled->load()) return LLAMA_TOKEN_NULL;
                if (static_cast<size_t>(n_vocab) <= prev_k) break;
                const size_t end_k = std::min(k, static_cast<size_t>(n_vocab));
                if (end_k < static_cast<size_t>(n_vocab)) {
                    std::nth_element(cur.begin() + prev_k, cur.begin() + end_k, cur.end(), cmp);
                }
                const size_t slice_len = end_k - prev_k;
                llama_token_data_array slice_p = {cur.data() + prev_k, slice_len, -1, false};
                llama_sampler_apply(grammar, &slice_p);
                size_t valid = 0;
                for (size_t i = 0; i < slice_len; i++) {
                    if (!std::isinf(cur[prev_k + i].logit)) cur[prev_k + valid++] = cur[prev_k + i];
                }
                if (valid > 0) {
                    llama_token_data_array valid_p = {cur.data() + prev_k, valid, -1, false};
                    llama_sampler_apply(chain, &valid_p);
                    token = pick_selected(valid_p);
                    if (token == LLAMA_TOKEN_NULL) return LLAMA_TOKEN_NULL;
                    picked = true;
                    break;
                }
                prev_k = end_k;
            }
            if (!picked) {
                if (cancelled && cancelled->load()) return LLAMA_TOKEN_NULL;
                const size_t rem = static_cast<size_t>(n_vocab) - prev_k;
                if (rem == 0) return LLAMA_TOKEN_NULL;
                llama_token_data_array rem_p = {cur.data() + prev_k, rem, -1, false};
                llama_sampler_apply(grammar, &rem_p);
                size_t valid = 0;
                for (size_t i = 0; i < rem; i++) {
                    if (!std::isinf(cur[prev_k + i].logit)) cur[prev_k + valid++] = cur[prev_k + i];
                }
                if (valid == 0) return LLAMA_TOKEN_NULL;
                llama_token_data_array valid_p = {cur.data() + prev_k, valid, -1, false};
                llama_sampler_apply(chain, &valid_p);
                token = pick_selected(valid_p);
                if (token == LLAMA_TOKEN_NULL) return LLAMA_TOKEN_NULL;
            }
        }
        if (cancelled && cancelled->load()) return LLAMA_TOKEN_NULL;
        llama_sampler_accept(grammar, token);
    }
    llama_sampler_accept(chain, token);
    return token;
}

/**
 * Generates a reply to [messages]. [grammar] is GBNF with a `root` rule, or
 * empty for free text. [on_text] gets each new chunk of complete UTF-8 text
 * and returns false to stop. Returns the whole reply ("" on failure).
 */
inline std::string generate(Engine *engine, const std::vector<common_chat_msg> &messages, const std::string &grammar,
                            int max_tokens, float temperature, uint32_t seed,
                            const std::function<bool(const std::string &)> &on_text,
                            GenerateStats *stats = nullptr) {
    GenerateStats local_stats;
    if (stats == nullptr) stats = &local_stats;
    *stats = {};
    if (engine == nullptr || engine->model == nullptr || engine->ctx == nullptr) return {};
    engine->cancelled.store(false);

    const llama_vocab *vocab = llama_model_get_vocab(engine->model);
    if (vocab == nullptr) return {};
    std::string prompt = apply_template(engine, messages);
    std::vector<llama_token> tokens = common_tokenize(vocab, prompt, /*add_special*/ true, /*parse_special*/ true);

    const int n_ctx = static_cast<int>(llama_n_ctx(engine->ctx));
    if (static_cast<int>(tokens.size()) + max_tokens > n_ctx) {
        // Keep the head (system prompt) and the tail (the question); the middle
        // is table chatter the decision can live without.
        int keep = n_ctx - max_tokens - 8;
        if (keep < 64) {
            POKERSI_LOGE("prompt does not fit: %zu tokens, context %d", tokens.size(), n_ctx);
            return {};
        }
        int head = keep / 3;
        std::vector<llama_token> trimmed(tokens.begin(), tokens.begin() + head);
        trimmed.insert(trimmed.end(), tokens.end() - (keep - head), tokens.end());
        tokens.swap(trimmed);
    }
    if (tokens.empty() || engine->cancelled.load()) return {};
    stats->prompt_tokens = static_cast<int>(tokens.size());

    // Reuse any matching prefix already sitting in sequence 0 of the KV cache
    // (e.g. a table-talk follow-up right after a decision, or the same character
    // acting twice in a row). Always decode at least the last prompt token so
    // logits at index -1 are fresh. Hybrid/recurrent models that can't trim a
    // partial prefix return false from seq_rm and fall back to a full clear.
    llama_memory_t mem = llama_get_memory(engine->ctx);
    size_t common = 0;
    const size_t max_common = std::min(engine->cached_tokens.size(), tokens.size() - 1);
    while (common < max_common && engine->cached_tokens[common] == tokens[common]) common++;

    if (common > 0) {
        bool kept = llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common), -1) &&
                    llama_memory_seq_pos_max(mem, 0) == static_cast<llama_pos>(common) - 1;
        if (kept) {
            engine->cached_tokens.resize(common);
        } else {
            llama_memory_clear(mem, true);
            engine->cached_tokens.clear();
            common = 0;
        }
    } else {
        llama_memory_clear(mem, true);
        engine->cached_tokens.clear();
    }
    stats->prompt_cached = static_cast<int>(common);

    int64_t start = ggml_time_us();
    auto decode_prompt = [&](size_t start_pos) -> int {
        const int n_batch = std::max(1, static_cast<int>(llama_n_batch(engine->ctx)));
        for (size_t pos = start_pos; pos < tokens.size(); pos += static_cast<size_t>(n_batch)) {
            int n = std::min(n_batch, static_cast<int>(tokens.size() - pos));
            llama_batch batch = llama_batch_get_one(tokens.data() + pos, n);
            int rc = llama_decode(engine->ctx, batch);
            if (rc != 0) return rc;
            engine->cached_tokens.insert(engine->cached_tokens.end(), tokens.begin() + pos, tokens.begin() + pos + n);
            if (engine->cancelled.load()) return 1;
        }
        return 0;
    };

    int prompt_rc = decode_prompt(common);
    if (prompt_rc != 0 && common > 0 && !engine->cancelled.load()) {
        // Hybrid/SWA architectures can accept seq_rm yet fail on the next decode.
        // Fall back once to a clean KV cache so generation recovers transparently.
        POKERSI_LOGW("prompt decode failed with cached prefix (rc=%d, cached=%zu); retrying with clean KV cache",
                     prompt_rc, common);
        llama_memory_clear(mem, true);
        engine->cached_tokens.clear();
        common = 0;
        stats->prompt_cached = 0;
        prompt_rc = decode_prompt(0);
    }
    if (prompt_rc != 0 || engine->cancelled.load()) {
        if (!engine->cancelled.load()) POKERSI_LOGE("prompt decode failed (rc=%d)", prompt_rc);
        llama_memory_clear(mem, true);
        engine->cached_tokens.clear();
        return {};
    }
    stats->prompt_ms = ms_since(start);

    if (engine->cancelled.load()) return {};

    // Samplers are freed on every way out, exceptions included.
    struct SamplerDeleter {
        void operator()(llama_sampler *s) const { if (s != nullptr) llama_sampler_free(s); }
    };
    std::unique_ptr<llama_sampler, SamplerDeleter> grammar_owner;
    if (!grammar.empty()) {
        grammar_owner.reset(llama_sampler_init_grammar(vocab, grammar.c_str(), "root"));
        if (!grammar_owner) POKERSI_LOGW("grammar failed to parse; generating free text");
    }
    if (engine->cancelled.load()) return {};
    llama_sampler *grammar_sampler = grammar_owner.get();
    std::unique_ptr<llama_sampler, SamplerDeleter> chain_owner(llama_sampler_chain_init(llama_sampler_chain_default_params()));
    llama_sampler *chain = chain_owner.get();
    if (chain == nullptr) return {};
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(chain, llama_sampler_init_top_p(0.95f, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(chain, llama_sampler_init_dist(seed));

    std::string output;
    size_t emitted = 0;
    std::vector<llama_token_data> cur;
    start = ggml_time_us();
    for (int i = 0; i < max_tokens; i++) {
        if (engine->cancelled.load()) break;
        llama_token token;
        try {
            token = sample(engine->ctx, chain, grammar_sampler, cur, &stats->grammar_resamples, &engine->cancelled);
        } catch (const std::exception &e) {
            // The grammar throws when it has no way forward; keep what we have.
            POKERSI_LOGW("sampling stopped: %s", e.what());
            break;
        }
        if (token == LLAMA_TOKEN_NULL || llama_vocab_is_eog(vocab, token)) break;
        output += common_token_to_piece(vocab, token, /*special*/ false);
        stats->generated_tokens++;

        if (on_text) {
            std::string ready = valid_utf8_prefix(output);
            if (ready.size() > emitted) {
                std::string piece = ready.substr(emitted);
                emitted = ready.size();
                if (!on_text(piece)) break;
            }
        }

        if (static_cast<int>(engine->cached_tokens.size()) >= n_ctx) break;

        llama_batch batch = llama_batch_get_one(&token, 1);
        int rc = llama_decode(engine->ctx, batch);
        if (rc != 0 || engine->cancelled.load()) {
            if (!engine->cancelled.load()) POKERSI_LOGE("decode failed after %d tokens (rc=%d)", i, rc);
            llama_memory_clear(mem, true);
            engine->cached_tokens.clear();
            break;
        }
        engine->cached_tokens.push_back(token);
    }
    stats->generate_ms = ms_since(start);
    return output;
}

}  // namespace pokersi
