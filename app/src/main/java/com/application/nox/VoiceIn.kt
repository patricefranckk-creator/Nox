package com.application.nox

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Oreille de Nox : reconnaissance vocale SUR L'APPAREIL (API 31+), sans envoi au cloud.
 * Si le pack français hors-ligne manque, on lance son téléchargement et on se rabat sur le
 * moteur standard en mode "préférer hors-ligne".
 */
class VoiceIn(private val ctx: Context, private val listener: Listener) {

    interface Listener {
        fun onListening()
        fun onLevel(level: Float)          // 0..1, pour animer le neurone
        fun onPartial(text: String)
        fun onFinal(text: String)
        fun onNothing()                    // silence / rien compris
        fun onVoiceError(msg: String)
    }

    private var recognizer: SpeechRecognizer? = null
    private var onDevice = false
    private var triedFallback = false
    var active = false; private set
    /** Silence à attendre avant de considérer la phrase finie. */
    var patienceMs = 2000
    /** Durée maximale d'un message vocal, toutes reprises comprises. */
    var maxMs = 90_000L
    private var startedAt = 0L
    private var sessionAt = 0L
    private var ready = false
    /**
     * Écoute continue : la reconnaissance du téléphone coupe dès une petite pause. On garde ce qu'elle a
     * compris, on rouvre le micro aussitôt, et on ne rend la phrase entière qu'après [patienceMs] de vrai silence.
     */
    private val heard = StringBuilder()
    private var continuing = false
    private var spoke = false
    private var finishing = false
    /** Dernier signe de parole (mot reconnu ou fin de parole) : le silence se compte une seule fois depuis là. */
    var lastVoiceAt = 0L; private set
    /** Phrase reconnue comme complète (question d'un spécialiste, commande…) : rendue sans attendre le silence. */
    var complete: ((String) -> Boolean)? = null
    private val gap = Runnable {
        if (!active || !continuing || spoke) return@Runnable
        NoxLog.d("VOIX", "Silence de $patienceMs ms : fin du message")
        try { recognizer?.cancel() } catch (_: Throwable) {}
        deliver()
    }
    private val main = Handler(Looper.getMainLooper())
    /** Le service de reconnaissance n'a jamais répondu : on change de moteur une fois, sinon on le dit. */
    private val watchdog = Runnable {
        if (!active || ready) return@Runnable
        NoxLog.w("VOIX", "Reconnaissance Android muette depuis ${READY_TIMEOUT_MS} ms (sur l'appareil=$onDevice)")
        try { recognizer?.cancel() } catch (_: Throwable) {}
        closed()
        if (!triedFallback) {
            triedFallback = true
            build(preferOnDevice = !onDevice)
            start()
        } else {
            active = false
            listener.onVoiceError("La reconnaissance vocale du téléphone ne répond pas · essaie l'oreille Gemma")
        }
    }

    val isOnDevice get() = onDevice

    init {
        build(preferOnDevice = true)
    }

    private fun build(preferOnDevice: Boolean) {
        recognizer?.destroy()
        onDevice = preferOnDevice && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
        recognizer = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        else SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer?.setRecognitionListener(rl)
    }

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, language == FRENCH)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // la reconnaissance rend vite chaque morceau ; la vraie patience est comptée par Nox, une seule fois
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, minOf(patienceMs, ENGINE_SILENCE_MS).toLong())
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, minOf(patienceMs, ENGINE_SILENCE_MS - 200).toLong())
    }

    fun start() {
        heard.setLength(0)
        continuing = false
        finishing = false
        sessionAt = System.currentTimeMillis()
        lastVoiceAt = sessionAt
        listen()
    }

    private fun listen() {
        spoke = false
        if (!SpeechRecognizer.isRecognitionAvailable(ctx) && !onDevice) {
            listener.onVoiceError("Aucun service de reconnaissance vocale sur ce téléphone")
            return
        }
        active = true
        ready = false
        Quiet.hush(ctx)
        if (!open) { open = true; Quiet.opened(ctx) }
        startedAt = System.currentTimeMillis()
        NoxLog.d("VOIX", "Écoute Android lancée (sur l'appareil=$onDevice, patience $patienceMs ms)")
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, READY_TIMEOUT_MS)
        try {
            recognizer?.startListening(intent())
        } catch (t: Throwable) {
            active = false
            closed()
            listener.onVoiceError("Micro indisponible : ${t.message}")
        }
    }

    /** Micro ouvert pour ce message (une vibration à l'ouverture, deux à la fermeture, une seule fois chacune). */
    private var open = false

    private fun closed() {
        if (!open) return
        open = false
        Quiet.closed(ctx)
    }

    /** Rend tout ce qui a été entendu depuis le début du message. */
    private fun deliver() {
        main.removeCallbacks(gap)
        main.removeCallbacks(watchdog)
        active = false
        continuing = false
        closed()
        val t = heard.toString().trim()
        heard.setLength(0)
        if (t.isEmpty()) listener.onNothing() else listener.onFinal(t)
    }

    fun stop() {
        main.removeCallbacks(watchdog)
        main.removeCallbacks(gap)
        heard.setLength(0)
        continuing = false
        if (!active) return
        active = false
        closed()
        NoxLog.d("VOIX", "Écoute Android annulée")
        try { recognizer?.cancel() } catch (_: Throwable) {}
    }

    /** « J'ai fini » : la reconnaissance rend ce qu'elle a déjà entendu au lieu de tout jeter. */
    fun finish() {
        if (!active) return
        NoxLog.d("VOIX", "Fin d'écoute demandée : résultat attendu")
        finishing = true
        // en attente d'une reprise sans parole : on rend tout de suite ce qui a été dit
        if (continuing && !spoke) { try { recognizer?.cancel() } catch (_: Throwable) {}; deliver(); return }
        try { recognizer?.stopListening() } catch (_: Throwable) { stop(); listener.onNothing() }
    }

    fun release() {
        main.removeCallbacks(watchdog)
        main.removeCallbacks(gap)
        active = false
        open = false
        Quiet.restore()
        recognizer?.destroy()
        recognizer = null
    }

    private val rl = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            ready = true
            main.removeCallbacks(watchdog)
            NoxLog.d("VOIX", "Micro prêt en ${System.currentTimeMillis() - startedAt} ms" + if (continuing) " (reprise)" else "")
            if (continuing) {
                // le silence a déjà couru pendant que la reconnaissance rendait son résultat et rouvrait le micro
                val left = (patienceMs - (System.currentTimeMillis() - lastVoiceAt)).coerceAtLeast(MIN_GAP_MS)
                main.removeCallbacks(gap); main.postDelayed(gap, left)
            }
            else listener.onListening()
        }
        override fun onBeginningOfSpeech() {
            spoke = true
            lastVoiceAt = System.currentTimeMillis()
            main.removeCallbacks(gap)
            NoxLog.d("VOIX", "Parole détectée")
        }
        override fun onRmsChanged(rmsdB: Float) = listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { lastVoiceAt = System.currentTimeMillis(); listener.onLevel(0f) }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partial: Bundle?) {
            val t = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) { spoke = true; lastVoiceAt = System.currentTimeMillis(); main.removeCallbacks(gap); listener.onPartial((heard.toString() + " " + t).trim()) }
        }

        override fun onResults(results: Bundle?) {
            if (!active) return
            main.removeCallbacks(watchdog)
            NoxLog.i("VOIX", "Reconnaissance Android OK en ${System.currentTimeMillis() - startedAt} ms (sur l'appareil=$onDevice)")
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) heard.append(' ').append(t.trim())
            val elapsed = System.currentTimeMillis() - sessionAt
            if (!finishing && heard.isNotBlank() && complete?.invoke(heard.toString().trim()) == true) {
                NoxLog.d("VOIX", "Phrase complète : rendue sans attendre le silence")
                deliver(); return
            }
            // on rouvre le micro pour la suite, sauf fin demandée, rien entendu du tout, ou message trop long
            if (!finishing && heard.isNotBlank() && elapsed < maxMs && patienceMs > 0) {
                listener.onPartial(heard.toString().trim())
                continuing = true
                listen()
            } else deliver()
        }

        override fun onError(error: Int) {
            // écoute déjà close (annulée ou message rendu) : l'erreur d'annulation n'a rien à dire
            if (!active) return
            main.removeCallbacks(watchdog)
            // la reprise n'a rien entendu de plus : on rend ce qui a été dit avant
            if (continuing && heard.isNotBlank() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_CLIENT)) {
                NoxLog.d("VOIX", "Reprise sans parole (code $error) : fin du message")
                deliver(); return
            }
            continuing = false
            active = false
            closed()
            if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && error != SpeechRecognizer.ERROR_CLIENT)
                NoxLog.w("VOIX", "Reconnaissance Android : erreur $error (sur l'appareil=$onDevice)")
            else NoxLog.d("VOIX", "Reconnaissance : rien compris (code $error)")
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listener.onNothing()

                SpeechRecognizer.ERROR_CLIENT -> listener.onNothing() // annulation volontaire

                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> {
                    if (onDevice && !triedFallback) {
                        triedFallback = true
                        if (Build.VERSION.SDK_INT >= 33) {
                            try { recognizer?.triggerModelDownload(intent()) } catch (_: Throwable) {}
                        }
                        build(preferOnDevice = false)
                        start()
                    } else {
                        listener.onVoiceError("Pack vocal français hors-ligne absent (Réglages › Google › Voix)")
                    }
                }

                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> listener.onVoiceError("Autorise le micro pour parler à Nox")
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    build(preferOnDevice = onDevice); listener.onNothing()
                }

                else -> listener.onVoiceError("Reconnaissance vocale : erreur $error")
            }
        }
    }

    companion object {
        const val FRENCH = "fr-FR"
        private const val READY_TIMEOUT_MS = 5000L
        /** Fenêtre minimale pour reprendre la parole après une pause. */
        private const val MIN_GAP_MS = 600L
        /** Silence après lequel la reconnaissance du téléphone rend un morceau. */
        private const val ENGINE_SILENCE_MS = 1000
        /** Langue écoutée (le mode interprète alterne entre le français et l'autre langue). */
        @Volatile var language = FRENCH
    }
}
