// Pont JNI entre GgufNative.kt et llama.cpp : le second moteur de Nox, pour les fichiers GGUF.
//
// Repris du pont éprouvé de Lia (llama_bridge.cpp), réduit au texte :
//  - le modèle et son contexte (cache KV) restent chargés d'un tour à l'autre ;
//  - à chaque tour, Kotlin renvoie toute la conversation mise en forme ; seuls les jetons
//    qui diffèrent de ceux déjà en cache sont relus (préfixe commun), le reste est gratuit ;
//  - lots de 512 jetons : dans Lia, sur ce même Honor, un lot plus court juste après un lot
//    plein faisait planter ggml ; 512 couvre presque toujours un tour en un seul lot ;
//  - duo (décodage spéculatif) : un petit modèle de la même famille propose quelques jetons, le
//    grand les vérifie d'un seul passage et garde ceux qu'il aurait écrits lui-même.

#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <vector>

#include "common.h"
#include "sampling.h"
#include "llama.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"

#define LOG_TAG "nox-gguf"
#define LOGi(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGe(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int kBatchSize = 512;
// Duo : jetons proposés par tour de vérification, et confiance minimale du petit modèle pour continuer.
constexpr int kDraftMax = 6;
constexpr float kDraftMinProb = 0.6f;

std::mutex g_init_mutex;
bool g_inited = false;
std::string g_cpu_variant;

llama_model *g_model = nullptr;
llama_context *g_ctx = nullptr;
llama_batch g_batch{};
std::vector<llama_token> g_cached;   // exactement ce que contient le cache KV (séquence 0)
int g_reused = 0;
// Demande d'arrêt : llama.cpp la consulte entre deux blocs de calcul, même pendant la lecture du texte.
std::atomic<bool> g_abort{false};

// Réserves de fils persistantes, fixées sur les cœurs rapides : sans elles, ggml recrée ses fils à chaque
// calcul et Android peut les poser sur les petits cœurs.
ggml_threadpool *g_pool = nullptr;        // écriture (un jeton à la fois)
ggml_threadpool *g_pool_batch = nullptr;  // lecture (blocs)
std::vector<int> g_fast_cores;

common_sampler *g_sampler = nullptr;
llama_pos g_pos = 0;
llama_pos g_stop_pos = 0;
std::string g_pending_utf8;

// Petit modèle du duo, avec son propre cache, tenu égal à celui du grand avant chaque proposition.
llama_model *g_dmodel = nullptr;
llama_context *g_dctx = nullptr;
llama_batch g_dbatch{};
std::vector<llama_token> g_dcached;
// Jetons validés pas encore rendus, jeton choisi par le grand pas encore lu, fin de réponse vue.
std::deque<llama_token> g_out;
llama_token g_next = -1;
bool g_done = false;
int g_drafted = 0;
int g_accepted = 0;

void log_cb(enum ggml_log_level level, const char *text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR) __android_log_write(ANDROID_LOG_ERROR, LOG_TAG, text);
    else if (level == GGML_LOG_LEVEL_WARN) __android_log_write(ANDROID_LOG_WARN, LOG_TAG, text);
}

// Le module CPU le plus rapide que la puce accepte : ggml_backend_load refuse un module
// dont les instructions manquent au processeur.
void ensure_backend() {
    std::lock_guard<std::mutex> lock(g_init_mutex);
    if (g_inited) return;
    llama_log_set(log_cb, nullptr);
    llama_backend_init();
    static const char *variants[] = {
        "android_armv8.6_1", // dotprod + fp16 + i8mm
        "android_armv8.2_2", // dotprod + fp16
        "android_armv8.2_1", // dotprod
        "android_armv8.0_1", // tout ARM 64 bits
    };
    for (const char *v : variants) {
        std::string name = std::string("libggml-cpu-") + v + ".so";
        if (ggml_backend_load(name.c_str()) != nullptr) { g_cpu_variant = v; break; }
    }
    if (g_cpu_variant.empty() && ggml_backend_load("libggml-cpu.so") != nullptr) g_cpu_variant = "armv8.0";
    if (g_cpu_variant.empty()) g_cpu_variant = "introuvable";
    g_inited = true;
}

bool valid_utf8(const std::string &s) {
    const auto *b = reinterpret_cast<const unsigned char *>(s.c_str());
    while (*b) {
        int extra;
        if ((*b & 0x80) == 0x00) extra = 0;
        else if ((*b & 0xE0) == 0xC0) extra = 1;
        else if ((*b & 0xF0) == 0xE0) extra = 2;
        else if ((*b & 0xF8) == 0xF0) extra = 3;
        else return false;
        b++;
        for (int i = 0; i < extra; i++) {
            if ((*b & 0xC0) != 0x80) return false;
            b++;
        }
    }
    return true;
}

void free_pools() {
    if (g_ctx) llama_detach_threadpool(g_ctx);
    if (g_dctx) llama_detach_threadpool(g_dctx);
    auto *dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    auto *reg = dev ? ggml_backend_dev_backend_reg(dev) : nullptr;
    auto *free_fn = reg ? (decltype(ggml_threadpool_free) *) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free") : nullptr;
    if (free_fn) {
        if (g_pool_batch) free_fn(g_pool_batch);
        if (g_pool) free_fn(g_pool);
    }
    g_pool = nullptr;
    g_pool_batch = nullptr;
}

ggml_threadpool_params pool_params(int n) {
    ggml_threadpool_params p = ggml_threadpool_params_default(n);
    // cœurs rapides seulement si le nombre de fils y tient ; sinon Android répartit librement
    if (n <= (int) g_fast_cores.size()) for (int c : g_fast_cores) if (c >= 0 && c < GGML_MAX_N_THREADS) p.cpumask[c] = true;
    p.strict_cpu = false;
    p.prio = GGML_SCHED_PRIO_NORMAL;
    return p;
}

// [gen] fils pour écrire, [batch] pour lire, chacun dans sa réserve. false : réserves indisponibles,
// llama.cpp garde alors ses fils jetables.
bool use_threads(int gen, int batch) {
    gen = std::max(1, gen);
    batch = std::max(1, batch);
    if (!g_ctx) return false;
    free_pools();
    llama_set_n_threads(g_ctx, gen, batch);
    auto *dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    auto *reg = dev ? ggml_backend_dev_backend_reg(dev) : nullptr;
    auto *new_fn = reg ? (decltype(ggml_threadpool_new) *) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new") : nullptr;
    if (!new_fn) return false;
    ggml_threadpool_params tp = pool_params(gen);
    ggml_threadpool_params tpb = pool_params(batch);
    if (!ggml_threadpool_params_match(&tp, &tpb)) {
        g_pool_batch = new_fn(&tpb);
        if (!g_pool_batch) return false;
        tp.paused = true;
    }
    g_pool = new_fn(&tp);
    if (!g_pool) { free_pools(); llama_set_n_threads(g_ctx, gen, batch); return false; }
    llama_attach_threadpool(g_ctx, g_pool, g_pool_batch);
    // les deux modèles du duo calculent l'un après l'autre : mêmes réserves de fils
    if (g_dctx) {
        llama_set_n_threads(g_dctx, gen, batch);
        llama_attach_threadpool(g_dctx, g_pool, g_pool_batch);
    }
    return true;
}

void free_turn() {
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    g_pending_utf8.clear();
    g_out.clear();
    g_next = -1;
    g_done = false;
}

void free_draft() {
    if (g_dctx) llama_detach_threadpool(g_dctx);
    if (g_dbatch.token != nullptr) { llama_batch_free(g_dbatch); g_dbatch = {}; }
    if (g_dctx) { llama_free(g_dctx); g_dctx = nullptr; }
    if (g_dmodel) { llama_model_free(g_dmodel); g_dmodel = nullptr; }
    g_dcached.clear();
}

void free_all() {
    free_turn();
    free_draft();
    if (g_batch.token != nullptr) { llama_batch_free(g_batch); g_batch = {}; }
    free_pools();
    if (g_ctx) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_cached.clear();
}

std::string jstr(JNIEnv *env, jstring s) {
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_application_nox_gguf_GgufNative_nativeInit(JNIEnv *env, jobject) {
    ensure_backend();
    return env->NewStringUTF(g_cpu_variant.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_application_nox_gguf_GgufNative_nativeLoad(JNIEnv *env, jobject, jstring jpath, jint nThreads, jint nCtx, jboolean stream) {
    ensure_backend();
    free_all();
    const std::string path = jstr(env, jpath);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    // Modèle plus gros que la mémoire (MoE) : les poids restent dans le fichier projeté en mémoire et Android
    // garde en RAM les experts les plus servis. La réorganisation ARM des poids, elle, les recopierait tous en RAM.
    if (stream) mp.use_extra_bufts = false;
    g_model = llama_model_load_from_file(path.c_str(), mp);
    if (!g_model) { LOGe("chargement du modèle impossible : %s", path.c_str()); return JNI_FALSE; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) std::max((int) nCtx, kBatchSize);
    cp.n_batch = kBatchSize;
    cp.n_ubatch = kBatchSize;
    cp.n_threads = std::max(1, (int) nThreads);
    cp.n_threads_batch = cp.n_threads;
    cp.abort_callback = [](void *) { return g_abort.load(); };
    cp.abort_callback_data = nullptr;
    // Mémoire de la conversation en 8 bits au lieu de 16 : moitié moins de RAM (≈ 290 Mo de moins pour un
    // 4B en 4096 jetons), qualité quasi identique ; l'attention « flash » est obligatoire pour ce format.
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    cp.type_k = GGML_TYPE_Q8_0;
    cp.type_v = GGML_TYPE_Q8_0;
    g_ctx = llama_init_from_model(g_model, cp);
    if (!g_ctx) {
        LOGe("mémoire 8 bits refusée : retour au format 16 bits");
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        cp.type_k = GGML_TYPE_F16;
        cp.type_v = GGML_TYPE_F16;
        g_ctx = llama_init_from_model(g_model, cp);
    }
    if (!g_ctx) { LOGe("contexte impossible (mémoire ?)"); free_all(); return JNI_FALSE; }
    g_batch = llama_batch_init(kBatchSize, 0, 1);
    use_threads(cp.n_threads, cp.n_threads);
    LOGi("modèle prêt : %s (cpu %s, contexte %d%s)", path.c_str(), g_cpu_variant.c_str(), (int) llama_n_ctx(g_ctx), stream ? ", lu depuis le stockage" : "");
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_application_nox_gguf_GgufNative_nativeUnload(JNIEnv *, jobject) {
    free_all();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_application_nox_gguf_GgufNative_nativeContextSize(JNIEnv *, jobject) {
    return g_ctx ? (jint) llama_n_ctx(g_ctx) : 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_application_nox_gguf_GgufNative_nativeDescription(JNIEnv *env, jobject) {
    if (!g_model) return env->NewStringUTF("");
    char buf[256];
    llama_model_desc(g_model, buf, sizeof(buf));
    return env->NewStringUTF(buf);
}

// Met la conversation en forme avec le modèle de dialogue rangé dans le fichier GGUF
// (ChatML pour Qwen, celui de Llama 3, de Mistral, de Gemma…), suivi de l'ouverture du tour de l'assistant.
extern "C" JNIEXPORT jstring JNICALL
Java_com_application_nox_gguf_GgufNative_nativeFormat(JNIEnv *env, jobject, jobjectArray jroles, jobjectArray jtexts) {
    if (!g_model) return nullptr;
    const jsize n = env->GetArrayLength(jroles);
    std::vector<std::string> roles(n), texts(n);
    std::vector<llama_chat_message> msgs(n);
    for (jsize i = 0; i < n; i++) {
        roles[i] = jstr(env, (jstring) env->GetObjectArrayElement(jroles, i));
        texts[i] = jstr(env, (jstring) env->GetObjectArrayElement(jtexts, i));
    }
    for (jsize i = 0; i < n; i++) msgs[i] = {roles[i].c_str(), texts[i].c_str()};
    const char *tmpl = llama_model_chat_template(g_model, nullptr);
    if (tmpl == nullptr) tmpl = "chatml";
    std::vector<char> buf(16384);
    int32_t len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
    if (len < 0) {
        // modèle de dialogue inconnu de llama.cpp : ChatML, le plus répandu
        len = llama_chat_apply_template("chatml", msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
        if (len < 0) return nullptr;
    }
    if (len > (int32_t) buf.size()) {
        buf.resize(len + 1);
        len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
        if (len < 0) len = llama_chat_apply_template("chatml", msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
        if (len < 0) return nullptr;
    }
    return env->NewStringUTF(std::string(buf.data(), len).c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_application_nox_gguf_GgufNative_nativeCountTokens(JNIEnv *env, jobject, jstring jprompt) {
    if (!g_ctx) return -1;
    return (jint) common_tokenize(g_ctx, jstr(env, jprompt), true, true).size();
}

// Met le cache KV de [ctx] à jour pour [tokens] : garde le début déjà lu ([cached]), relit le reste.
// Renvoie le nombre de jetons repris, -1 si llama.cpp refuse la lecture (cache vidé), -3 si arrêt demandé.
int sync_cache(llama_context *ctx, llama_batch &batch, std::vector<llama_token> &cached,
               const std::vector<llama_token> &tokens, bool need_logits) {
    size_t common = 0;
    const size_t max_common = std::min(cached.size(), tokens.size());
    while (common < max_common && cached[common] == tokens[common]) common++;
    if (need_logits && !tokens.empty() && common == tokens.size()) common = tokens.size() - 1;
    if (common < cached.size()) {
        if (!llama_memory_seq_rm(llama_get_memory(ctx), 0, (llama_pos) common, -1)) {
            llama_memory_seq_rm(llama_get_memory(ctx), 0, 0, -1);
            common = 0;
        }
    }
    for (int i = (int) common; i < (int) tokens.size(); i += kBatchSize) {
        const int n = std::min(kBatchSize, (int) tokens.size() - i);
        common_batch_clear(batch);
        for (int j = 0; j < n; j++) {
            common_batch_add(batch, tokens[i + j], i + j, {0}, need_logits && i + j == (int) tokens.size() - 1);
        }
        const int rc = llama_decode(ctx, batch);
        if (rc == 2) {
            // arrêt demandé : on garde ce qui a été lu jusque-là, le tour suivant reprendra d'ici
            llama_memory_seq_rm(llama_get_memory(ctx), 0, i, -1);
            cached.assign(tokens.begin(), tokens.begin() + i);
            return -3;
        }
        if (rc != 0) {
            LOGe("lecture du prompt impossible au jeton %d", i);
            llama_memory_seq_rm(llama_get_memory(ctx), 0, 0, -1);
            cached.clear();
            return -1;
        }
    }
    cached = tokens;
    return (int) common;
}

int read_tokens(const std::vector<llama_token> &tokens, bool need_logits) {
    const int r = sync_cache(g_ctx, g_batch, g_cached, tokens, need_logits);
    g_pos = (llama_pos) g_cached.size();
    return r;
}

// Le petit modèle peut-il proposer des jetons au grand ? Même découpage du texte exigé.
bool same_vocab(const llama_model *a, const llama_model *b) {
    const llama_vocab *va = llama_model_get_vocab(a);
    const llama_vocab *vb = llama_model_get_vocab(b);
    if (llama_vocab_type(va) != llama_vocab_type(vb)) return false;
    if (llama_vocab_bos(va) != llama_vocab_bos(vb) || llama_vocab_eos(va) != llama_vocab_eos(vb)) return false;
    const int na = llama_vocab_n_tokens(va), nb = llama_vocab_n_tokens(vb);
    if (std::abs(na - nb) > 128) return false;
    for (int i = 5; i < std::min(na, nb); i += 97) {
        if (std::strcmp(llama_vocab_get_text(va, i), llama_vocab_get_text(vb, i)) != 0) return false;
    }
    return true;
}

// Jeton le plus probable du petit modèle après son dernier calcul, et sa probabilité.
llama_token draft_best(float &prob) {
    const float *logits = llama_get_logits_ith(g_dctx, -1);
    const int n = llama_vocab_n_tokens(llama_model_get_vocab(g_dmodel));
    int best = 0;
    for (int i = 1; i < n; i++) if (logits[i] > logits[best]) best = i;
    double sum = 0.0;
    for (int i = 0; i < n; i++) sum += std::exp((double) (logits[i] - logits[best]));
    prob = (float) (1.0 / sum);
    return best;
}

bool decode_one(llama_context *ctx, llama_batch &batch, llama_token tok, llama_pos pos) {
    common_batch_clear(batch);
    common_batch_add(batch, tok, pos, {0}, true);
    return llama_decode(ctx, batch) == 0;
}

// Le petit modèle propose jusqu'à [room] jetons après [tok0]. Son cache doit valoir g_cached avant l'appel.
std::vector<llama_token> draft_after(llama_token tok0, int room) {
    std::vector<llama_token> draft;
    if (!g_dctx || room <= 0) return draft;
    if (sync_cache(g_dctx, g_dbatch, g_dcached, g_cached, false) < 0) return draft;
    llama_pos pos = g_pos;
    if (!decode_one(g_dctx, g_dbatch, tok0, pos)) { llama_memory_seq_rm(llama_get_memory(g_dctx), 0, pos, -1); return draft; }
    g_dcached.push_back(tok0);
    const llama_vocab *vocab = llama_model_get_vocab(g_dmodel);
    while ((int) draft.size() < std::min(kDraftMax, room)) {
        float prob = 0.f;
        const llama_token d = draft_best(prob);
        if (prob < kDraftMinProb || llama_vocab_is_eog(vocab, d)) break;
        draft.push_back(d);
        if ((int) draft.size() == std::min(kDraftMax, room)) break;
        pos++;
        if (!decode_one(g_dctx, g_dbatch, d, pos)) { llama_memory_seq_rm(llama_get_memory(g_dctx), 0, pos, -1); break; }
        g_dcached.push_back(d);
    }
    return draft;
}

// Une étape d'écriture : un jeton seul, ou, en duo, le jeton du grand suivi des propositions qu'il valide.
// false : arrêt demandé ou erreur (le cache reste égal à g_cached).
bool step() {
    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    llama_token tok0 = g_next;
    g_next = -1;
    if (tok0 < 0) {
        tok0 = common_sampler_sample(g_sampler, g_ctx, -1);
        common_sampler_accept(g_sampler, tok0, true);
    }
    if (llama_vocab_is_eog(vocab, tok0)) { g_done = true; return true; }
    const int room = (int) (g_stop_pos - g_pos) - 1;
    std::vector<llama_token> draft = draft_after(tok0, room);
    common_batch_clear(g_batch);
    common_batch_add(g_batch, tok0, g_pos, {0}, true);
    for (size_t j = 0; j < draft.size(); j++) common_batch_add(g_batch, draft[j], g_pos + 1 + (llama_pos) j, {0}, true);
    if (llama_decode(g_ctx, g_batch) != 0) {
        llama_memory_seq_rm(llama_get_memory(g_ctx), 0, g_pos, -1);
        if (!g_abort) LOGe("génération impossible à la position %d", (int) g_pos);
        return false;
    }
    std::vector<llama_token> kept{tok0};
    if (!draft.empty()) {
        // jetons du grand à chaque position : identiques aux propositions tant qu'il est d'accord, puis le sien
        const std::vector<llama_token> ids = common_sampler_sample_and_accept_n(g_sampler, g_ctx, draft);
        kept.insert(kept.end(), ids.begin(), ids.end() - 1);
        g_next = ids.back();
        g_drafted += (int) draft.size();
        g_accepted += (int) ids.size() - 1;
        llama_memory_seq_rm(llama_get_memory(g_ctx), 0, g_pos + (llama_pos) kept.size(), -1);
    }
    for (llama_token t : kept) {
        if (llama_vocab_is_eog(vocab, t)) { g_done = true; break; }
        g_cached.push_back(t);
        g_out.push_back(t);
        g_pos++;
    }
    if (g_done) llama_memory_seq_rm(llama_get_memory(g_ctx), 0, g_pos, -1);
    if (g_dctx) {
        // le petit modèle ne garde que ce que le grand a validé
        size_t keep = 0;
        while (keep < g_dcached.size() && keep < g_cached.size() && g_dcached[keep] == g_cached[keep]) keep++;
        if (keep < g_dcached.size()) {
            llama_memory_seq_rm(llama_get_memory(g_dctx), 0, (llama_pos) keep, -1);
            g_dcached.resize(keep);
        }
    }
    return true;
}

// 0 : prêt à générer · -1 : erreur · -2 : le texte dépasse la mémoire de travail · -3 : arrêt demandé.
extern "C" JNIEXPORT jint JNICALL
Java_com_application_nox_gguf_GgufNative_nativeStart(JNIEnv *env, jobject, jstring jprompt, jint maxTokens,
                                                    jfloat temperature, jint topK, jfloat topP) {
    if (!g_model || !g_ctx) return -1;
    free_turn();
    g_abort = false;
    auto tokens = common_tokenize(g_ctx, jstr(env, jprompt), true, true);
    const int n_ctx = (int) llama_n_ctx(g_ctx);
    if ((int) tokens.size() + 16 > n_ctx) return -2;
    const int common = read_tokens(tokens, true);
    if (common < 0) return common;
    g_reused = common;
    g_drafted = 0;
    g_accepted = 0;
    g_stop_pos = std::min(g_pos + std::max(1, (int) maxTokens), (llama_pos) (n_ctx - 1));

    common_params_sampling sp;
    sp.temp = temperature;
    sp.top_k = topK;
    sp.top_p = topP;
    // anti-boucles (DRY) : les petits modèles répètent sinon la même ligne
    sp.dry_multiplier = 0.8f;
    sp.dry_base = 1.75f;
    sp.dry_allowed_length = 2;
    sp.dry_penalty_last_n = 256;
    g_sampler = common_sampler_init(g_model, sp);
    return g_sampler ? 0 : -1;
}

// Morceau de texte suivant ; "" si un caractère accentué attend son octet suivant ; null à la fin.
extern "C" JNIEXPORT jstring JNICALL
Java_com_application_nox_gguf_GgufNative_nativeNext(JNIEnv *env, jobject) {
    if (!g_ctx || !g_sampler) return nullptr;
    while (g_out.empty()) {
        if (g_done || g_pos >= g_stop_pos || g_abort) return nullptr;
        if (!step()) return nullptr;
    }
    const llama_token tok = g_out.front();
    g_out.pop_front();
    g_pending_utf8 += common_token_to_piece(g_ctx, tok);
    if (!valid_utf8(g_pending_utf8)) return env->NewStringUTF("");
    jstring out = env->NewStringUTF(g_pending_utf8.c_str());
    g_pending_utf8.clear();
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_com_application_nox_gguf_GgufNative_nativeEnd(JNIEnv *, jobject) {
    free_turn();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_application_nox_gguf_GgufNative_nativeCachedTokens(JNIEnv *, jobject) {
    return (jint) g_cached.size();
}

// Jetons de la consigne et de la conversation repris tels quels au dernier tour (le reste a été relu).
extern "C" JNIEXPORT jint JNICALL
Java_com_application_nox_gguf_GgufNative_nativeReusedTokens(JNIEnv *, jobject) {
    return g_reused;
}

// Duo : jetons proposés par le petit modèle et jetons gardés par le grand pendant le dernier tour.
extern "C" JNIEXPORT jintArray JNICALL
Java_com_application_nox_gguf_GgufNative_nativeDraftStats(JNIEnv *env, jobject) {
    jint out[2] = { (jint) g_drafted, (jint) g_accepted };
    jintArray arr = env->NewIntArray(2);
    env->SetIntArrayRegion(arr, 0, 2, out);
    return arr;
}

// Charge le petit modèle du duo, à côté du grand déjà chargé. false : fichier illisible, mémoire
// insuffisante ou découpage du texte différent (les deux modèles doivent être de la même famille).
extern "C" JNIEXPORT jboolean JNICALL
Java_com_application_nox_gguf_GgufNative_nativeLoadDraft(JNIEnv *env, jobject, jstring jpath) {
    if (!g_model || !g_ctx) return JNI_FALSE;
    free_draft();
    const std::string path = jstr(env, jpath);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    g_dmodel = llama_model_load_from_file(path.c_str(), mp);
    if (!g_dmodel) { LOGe("duo : petit modèle illisible : %s", path.c_str()); return JNI_FALSE; }
    if (!same_vocab(g_model, g_dmodel)) { LOGe("duo : les deux modèles ne découpent pas le texte pareil"); free_draft(); return JNI_FALSE; }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = llama_n_ctx(g_ctx);
    cp.n_batch = kBatchSize;
    cp.n_ubatch = kBatchSize;
    cp.abort_callback = [](void *) { return g_abort.load(); };
    cp.abort_callback_data = nullptr;
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    cp.type_k = GGML_TYPE_Q8_0;
    cp.type_v = GGML_TYPE_Q8_0;
    g_dctx = llama_init_from_model(g_dmodel, cp);
    if (!g_dctx) { LOGe("duo : mémoire de travail du petit modèle impossible"); free_draft(); return JNI_FALSE; }
    g_dbatch = llama_batch_init(kBatchSize, 0, 1);
    llama_set_n_threads(g_dctx, llama_n_threads(g_ctx), llama_n_threads_batch(g_ctx));
    if (g_pool) llama_attach_threadpool(g_dctx, g_pool, g_pool_batch);
    LOGi("duo prêt : %s", path.c_str());
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_application_nox_gguf_GgufNative_nativeUnloadDraft(JNIEnv *, jobject) {
    free_draft();
}

// Lit d'avance [prefix] (consigne + conversation jusqu'au prochain message) pendant que l'utilisateur
// lit ou écrit : le tour suivant n'aura plus que son propre message à lire. Renvoie les jetons relus, ou -1.
extern "C" JNIEXPORT jint JNICALL
Java_com_application_nox_gguf_GgufNative_nativePrefill(JNIEnv *env, jobject, jstring jprefix) {
    if (!g_model || !g_ctx) return -1;
    free_turn();
    g_abort = false;
    auto tokens = common_tokenize(g_ctx, jstr(env, jprefix), true, true);
    if ((int) tokens.size() + 16 > (int) llama_n_ctx(g_ctx)) return -1;
    const int common = read_tokens(tokens, false);
    if (common >= 0 && g_dctx) sync_cache(g_dctx, g_dbatch, g_dcached, tokens, false);
    return common < 0 ? -1 : (int) tokens.size() - common;
}

// Interrompt la lecture ou la génération en cours (bouton stop, banc d'essai, déchargement).
extern "C" JNIEXPORT void JNICALL
Java_com_application_nox_gguf_GgufNative_nativeAbort(JNIEnv *, jobject) {
    g_abort = true;
}

// Mesure, pour [nThreads] fils, la vitesse de lecture (jetons/s, bloc de 32) et d'écriture (jetons/s, un par un).
// À lancer juste après le chargement, cache vide : il est vidé à la fin. Renvoie {lecture, écriture} ou null.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_application_nox_gguf_GgufNative_nativeBench(JNIEnv *env, jobject, jint nThreads) {
    if (!g_model || !g_ctx) return nullptr;
    free_turn();
    g_abort = false;
    auto *mem = llama_get_memory(g_ctx);
    llama_memory_seq_rm(mem, 0, 0, -1);
    g_cached.clear();
    g_pos = 0;
    auto tokens = common_tokenize(g_ctx,
        "Bonjour, voici un petit texte pour mesurer la vitesse du processeur. Il parle de la mer, des montagnes, "
        "du vent et des saisons qui passent sur la ville, puis des gens qui se retrouvent le soir pour discuter.", true, true);
    if (tokens.size() < 40) return nullptr;
    const int n_prompt = 32, n_gen = 8;
    use_threads(nThreads, nThreads);
    using clk = std::chrono::steady_clock;
    common_batch_clear(g_batch);
    for (int j = 0; j < n_prompt; j++) common_batch_add(g_batch, tokens[j], j, {0}, j == n_prompt - 1);
    const auto t0 = clk::now();
    bool ok = llama_decode(g_ctx, g_batch) == 0;
    const auto t1 = clk::now();
    for (int j = 0; ok && j < n_gen; j++) {
        common_batch_clear(g_batch);
        common_batch_add(g_batch, tokens[n_prompt + j], n_prompt + j, {0}, true);
        ok = llama_decode(g_ctx, g_batch) == 0;
    }
    const auto t2 = clk::now();
    llama_memory_seq_rm(mem, 0, 0, -1);
    if (!ok) return nullptr;
    const double read_s = std::chrono::duration<double>(t1 - t0).count();
    const double gen_s = std::chrono::duration<double>(t2 - t1).count();
    jfloat out[2] = { (jfloat) (n_prompt / std::max(read_s, 1e-3)), (jfloat) (n_gen / std::max(gen_s, 1e-3)) };
    jfloatArray arr = env->NewFloatArray(2);
    env->SetFloatArrayRegion(arr, 0, 2, out);
    return arr;
}

// Fils utilisés pour écrire (un jeton à la fois) et pour lire (blocs). true : réserves fixées sur les cœurs rapides.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_application_nox_gguf_GgufNative_nativeSetThreads(JNIEnv *, jobject, jint gen, jint batch) {
    return use_threads(gen, batch) ? JNI_TRUE : JNI_FALSE;
}

// Numéros des cœurs rapides (à donner avant le chargement).
extern "C" JNIEXPORT void JNICALL
Java_com_application_nox_gguf_GgufNative_nativeSetFastCores(JNIEnv *env, jobject, jintArray cores) {
    g_fast_cores.clear();
    if (!cores) return;
    const jsize n = env->GetArrayLength(cores);
    std::vector<jint> buf(n);
    env->GetIntArrayRegion(cores, 0, n, buf.data());
    for (jint c : buf) g_fast_cores.push_back((int) c);
}
