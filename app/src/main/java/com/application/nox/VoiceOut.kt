package com.application.nox

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

/**
 * Voix de Nox : synthèse vocale hors-ligne, en STREAMING.
 * Nox commence à parler dès la première phrase générée, sans attendre la fin de la réponse.
 */
class VoiceOut(private val ctx: Context, private val prefs: Prefs, private val listener: Listener) : TextToSpeech.OnInitListener {

    private val audio = ctx.getSystemService(android.media.AudioManager::class.java)
    private var silentWarned = 0L

    /** Appelé quand Nox parle mais que le volume des médias est à zéro (rien ne s'entendrait). */
    var onMuted: (() -> Unit)? = null
    /** Premier son de la réponse en cours (chronomètre du tour vocal). */
    var onFirstSound: (() -> Unit)? = null
    /** Rien encore envoyé à la synthèse dans ce flux : le premier morceau part dès une virgule. */
    private var firstPiece = true
    private var firstSoundPending = false

    interface Listener {
        fun onSpeakingChanged(speaking: Boolean)
        /** Plus rien à dire ET la génération est terminée. */
        fun onAllSpoken()
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts = TextToSpeech(ctx.applicationContext, this)
    private var initTries = 1
    private var ok = false
    private val buffer = StringBuilder()
    private var inCodeBlock = false
    private var pending = 0
    /** Texte de chaque phrase en cours de lecture, pour le visage (émotion, mots prononcés). */
    private val texts = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var seq = 0
    private var streamClosed = true
    private var streamActive = false
    var speaking = false; private set

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            NoxLog.e("VOIX", "Synthèse vocale indisponible (statut $status, essai $initTries/$INIT_TRIES)")
            if (initTries < INIT_TRIES) main.postDelayed({
                initTries++
                try { tts.shutdown() } catch (_: Throwable) {}
                tts = TextToSpeech(ctx.applicationContext, this)
            }, 1500L * initTries)
            return
        }
        if (initTries > 1) NoxLog.i("VOIX", "Synthèse vocale prête au ${initTries}e essai")
        ok = true
        if (reviving) {
            reviving = false
            revived = true
            NoxLog.i("VOIX", "Synthèse vocale relancée : ${waiting.size} phrase(s) relue(s)")
            main.post {
                val ids = waiting.toList(); waiting.clear()
                for (id in ids) {
                    val t = texts[id] ?: continue
                    if (tts.speak(t, TextToSpeech.QUEUE_ADD, Bundle(), id) != TextToSpeech.SUCCESS) { texts.remove(id); utteranceFinished() }
                }
            }
        }
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.language = Locale.FRANCE
        applyVoice()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                val text = id?.let { texts[it] }
                NoxLog.d("VOIX", "Lecture de $id : ${text?.take(50)}")
                main.post {
                    if (firstSoundPending) { firstSoundPending = false; onFirstSound?.invoke() }
                    checkVolume()
                    setSpeaking(true)
                    if (text != null) FaceBrain.sentence(text, prefs.speechRate)
                }
            }

            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                val text = id?.let { texts[it] } ?: return
                if (start < 0 || end > text.length || start >= end) return
                main.post { FaceBrain.word(text, start, prefs.speechRate) }
            }

            override fun onDone(id: String?) {
                id?.let { texts.remove(it) }
                revived = false
                main.post { FaceBrain.silent(); utteranceFinished() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                main.post { utteranceFinished() }
            }

            override fun onError(id: String?, code: Int) {
                NoxLog.w("VOIX", "Erreur de lecture TTS (code $code)")
                main.post { utteranceFinished() }
            }
        })
    }

    /** Voix françaises installées localement (aucune voix réseau). */
    fun frenchVoices(): List<Voice> = try {
        tts.voices.orEmpty()
            .filter { it.locale.language == "fr" && !it.isNetworkConnectionRequired &&
                !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.name })
    } catch (_: Throwable) { emptyList() }

    fun applyVoice() {
        if (!ok) return
        val voices = frenchVoices()
        val chosen = voices.firstOrNull { it.name == prefs.voiceName } ?: voices.firstOrNull()
        if (chosen != null) tts.voice = chosen
        NoxLog.i("VOIX", "Voix : ${chosen?.name ?: "défaut"} (qualité ${chosen?.quality ?: "?"}) · ${voices.size} voix FR hors-ligne · débit ${prefs.speechRate} · hauteur ${prefs.pitch}")
        tts.setSpeechRate(prefs.speechRate)
        tts.setPitch(prefs.pitch)
    }

    // ------------------------------------------------------------ flux

    fun beginStream() {
        buffer.setLength(0)
        inCodeBlock = false
        streamClosed = false
        streamActive = true
        firstPiece = true
        firstSoundPending = true
    }

    fun feed(chunk: String) {
        if (!ok && !reviving) return
        buffer.append(chunk)
        // On découpe aux fins de phrase pour parler au plus tôt.
        while (true) {
            val cut = findCut(buffer)
            if (cut < 0) break
            val sentence = buffer.substring(0, cut + 1)
            buffer.delete(0, cut + 1)
            speakClean(sentence)
        }
    }

    fun endStream() {
        streamClosed = true
        if ((ok || reviving) && buffer.isNotBlank()) speakClean(buffer.toString())
        buffer.setLength(0)
        checkAllDone()
    }

    /** Langue de lecture : la voix française choisie, ou la voix du téléphone pour une autre langue (interprète). */
    fun setLanguage(tag: String) {
        if (!ok) return
        if (tag.startsWith("fr")) { tts.language = Locale.FRANCE; applyVoice(); return }
        val r = tts.setLanguage(Locale.forLanguageTag(tag))
        NoxLog.i("VOIX", "Lecture en $tag (${if (r >= TextToSpeech.LANG_AVAILABLE) "voix disponible" else "voix absente, code $r"})")
    }

    /** Lit un texte complet (ex. relire un ancien message). */
    fun speakAll(text: String) {
        stop()
        beginStream(); feed(text); endStream()
    }

    fun stop() {
        streamClosed = true
        streamActive = false
        buffer.setLength(0)
        held.clear()
        pending = 0
        texts.clear()
        FaceBrain.silent()
        if (ok) tts.stop()
        setSpeaking(false)
    }

    fun release() {
        tts.stop(); tts.shutdown()
    }

    private fun findCut(sb: StringBuilder): Int {
        // Ne coupe pas une phrase trop courte ("M. Dupont", "3.5")
        for (i in sb.indices) {
            val c = sb[i]
            val isEnd = c == '\n' || ((c == '.' || c == '!' || c == '?' || c == '…' || c == ':' || c == ';') &&
                i + 1 < sb.length && sb[i + 1].isWhitespace())
            if (isEnd && (i >= 24 || c == '\n')) return i
        }
        // Début de réponse : on parle dès la première virgule plutôt qu'attendre la fin de la phrase
        if (firstPiece) {
            val comma = sb.indexOf(", ", FIRST_PIECE_MIN)
            if (comma > 0) return comma
        }
        // Phrase interminable : on coupe à une virgule pour garder la fluidité
        if (sb.length > 220) {
            val comma = sb.lastIndexOf(", ")
            if (comma > 60) return comma
        }
        return -1
    }

    private fun speakClean(raw: String) {
        var t = raw
        // Les blocs de code ne se lisent pas à voix haute
        if (t.contains("```")) {
            val sb = StringBuilder()
            t.split("```").forEachIndexed { idx, part ->
                if (idx > 0) {
                    inCodeBlock = !inCodeBlock
                    if (inCodeBlock) sb.append(" Voici le code, il est affiché à l'écran. ")
                }
                if (!inCodeBlock) sb.append(part)
            }
            t = sb.toString()
        } else if (inCodeBlock) return

        t = t.replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1") // liens markdown
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("^\\s*#+\\s*", RegexOption.MULTILINE), "")
            .replace(Regex("^\\s*[-*•]\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("[*_~>|]"), "")
            .replace(Regex("[\\p{So}\\p{Cn}\\x{1F000}-\\x{1FFFF}]"), "") // émojis
            .replace(Regex("\\s+"), " ")
            .trim()
        if (t.isEmpty() || t.none { it.isLetterOrDigit() }) return
        firstPiece = false
        pending++
        // le micro vient de se couper : on parle une fois les sons rendus (après le bip de fin d'Android)
        if (Quiet.isMuted || held.isNotEmpty()) {
            if (held.isEmpty()) Quiet.whenOpen { val l = held.toList(); held.clear(); l.forEach(::say) }
            held += t
            return
        }
        say(t)
    }

    /** Phrases prêtes, en attente que les sons coupés pendant l'écoute soient rendus. */
    private val held = ArrayList<String>()

    /** Envoie une phrase (déjà comptée dans [pending]) à la synthèse. */
    private fun say(t: String) {
        val id = "nox-${seq++}"
        texts[id] = t
        val r = if (reviving) TextToSpeech.ERROR else tts.speak(t, TextToSpeech.QUEUE_ADD, Bundle(), id)
        if (r != TextToSpeech.SUCCESS) {
            // la synthèse de Google a souvent été fermée par Android pendant une longue absence :
            // on la relance une fois et on relit les phrases mises de côté
            NoxLog.w("VOIX", "La synthèse vocale a refusé la phrase $id (code $r)" + if (!revived) " : relance de la synthèse" else "")
            if (!revived) { waiting += id; revive() }
            else { texts.remove(id); utteranceFinished() }
        }
    }

    /** Phrases refusées pendant que la synthèse redémarre, relues dès qu'elle est prête. */
    private val waiting = ArrayList<String>()
    private var reviving = false
    /** Une seule relance par panne : si elle refuse encore, on n'insiste pas. */
    private var revived = false

    private fun revive() {
        if (reviving) return
        reviving = true
        ok = false
        try { tts.shutdown() } catch (_: Throwable) {}
        tts = TextToSpeech(ctx.applicationContext, this)
        main.postDelayed({
            if (reviving) {
                NoxLog.w("VOIX", "La synthèse vocale n'a pas redémarré")
                reviving = false
                revived = true
                val ids = waiting.toList(); waiting.clear()
                ids.forEach { texts.remove(it); utteranceFinished() }
            }
        }, 6000)
    }

    private fun checkVolume() {
        val v = audio?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: return
        if (v > 0 || System.currentTimeMillis() - silentWarned < 60_000) return
        silentWarned = System.currentTimeMillis()
        NoxLog.w("VOIX", "Nox parle mais le volume des médias est à zéro")
        onMuted?.invoke()
    }

    private fun utteranceFinished() {
        pending = (pending - 1).coerceAtLeast(0)
        checkAllDone()
    }

    private fun checkAllDone() {
        if (pending == 0 && streamClosed && streamActive) {
            streamActive = false
            setSpeaking(false)
            listener.onAllSpoken()
        }
    }

    private fun setSpeaking(s: Boolean) {
        if (speaking == s) return
        speaking = s
        listener.onSpeakingChanged(s)
    }

    private companion object {
        const val INIT_TRIES = 3
        /** Longueur minimale du premier morceau lu (évite « Oui, » tout seul). */
        const val FIRST_PIECE_MIN = 30
    }
}
