package com.application.nox.gguf

/**
 * Déclarations JNI de `gguf_bridge.cpp` (llama.cpp). Un seul fil doit l'appeler à la fois :
 * dans Nox, c'est le fil du modèle de LlmEngine.
 */
object GgufNative {
    /** Module CPU retenu (« android_armv8.6_1 »…) ou l'erreur de chargement de la bibliothèque. */
    val cpuVariant: String by lazy {
        try {
            System.loadLibrary("nox_gguf")
            nativeInit()
        } catch (t: Throwable) {
            "indisponible : ${t.message}"
        }
    }

    val available: Boolean get() = !cpuVariant.startsWith("indisponible")

    external fun nativeInit(): String

    /**
     * Charge le modèle et crée sa mémoire de travail de [nCtx] jetons. [stream] : modèle plus gros que la RAM,
     * lu à la demande depuis le stockage (sans réorganisation des poids).
     */
    external fun nativeLoad(path: String, nThreads: Int, nCtx: Int, stream: Boolean): Boolean

    external fun nativeUnload()

    external fun nativeContextSize(): Int

    /** Architecture, taille et quantification du modèle chargé (« qwen3 4B Q4_K - Medium »). */
    external fun nativeDescription(): String

    /** Conversation mise en forme avec le modèle de dialogue du fichier, tour de l'assistant ouvert. */
    external fun nativeFormat(roles: Array<String>, texts: Array<String>): String?

    external fun nativeCountTokens(prompt: String): Int

    /** 0 : prêt · -1 : erreur · -2 : trop long pour la mémoire de travail · -3 : arrêt demandé. */
    external fun nativeStart(prompt: String, maxTokens: Int, temperature: Float, topK: Int, topP: Float): Int

    /** Morceau suivant, "" en attente d'un caractère complet, null à la fin. */
    external fun nativeNext(): String?

    external fun nativeEnd()

    /** Jetons présents dans la mémoire de travail. */
    external fun nativeCachedTokens(): Int
    /** Jetons repris de la mémoire au dernier [nativeStart] (les autres ont été relus). */
    external fun nativeReusedTokens(): Int
    /** Lit d'avance le début du prochain tour. @return jetons relus, ou -1. */
    external fun nativePrefill(prefix: String): Int
    /** Interrompt la lecture ou la génération en cours (sûr depuis n'importe quel fil). */
    external fun nativeAbort()
    /** Vitesse avec [nThreads] fils : [lecture, écriture] en jetons/s, ou null. Vide la mémoire de travail. */
    external fun nativeBench(nThreads: Int): FloatArray?
    /** Fils pour écrire ([gen]) et pour lire ([batch]). true : réserves de fils fixées sur les cœurs rapides. */
    external fun nativeSetThreads(gen: Int, batch: Int): Boolean
    /** Numéros des cœurs rapides, à donner avant [nativeLoad]. */
    external fun nativeSetFastCores(cores: IntArray)

    /**
     * Duo (décodage spéculatif) : charge le petit modèle de la même famille, qui propose des jetons au grand.
     * À appeler après [nativeLoad]. false : illisible, mémoire insuffisante ou découpage du texte différent.
     */
    external fun nativeLoadDraft(path: String): Boolean
    external fun nativeUnloadDraft()
    /** Duo : [jetons proposés, jetons gardés] pendant le dernier tour. */
    external fun nativeDraftStats(): IntArray
}
