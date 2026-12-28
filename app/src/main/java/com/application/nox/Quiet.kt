package com.application.nox

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Signaux du micro, sans aucun son : une vibration quand Nox se met à écouter, deux quand il coupe le micro.
 * Le service de reconnaissance d'Android joue un bip à chaque ouverture et fermeture du micro, et l'écoute
 * continue de Nox le rouvre souvent : pendant toute l'écoute, on coupe les sons des médias, des notifications
 * et du système, puis on les rend tels qu'ils étaient (seulement ceux qu'on a coupés), une fois passé le bip
 * de fin. Ce que Nox doit dire attend ce moment-là.
 */
object Quiet {

    private val STREAMS = intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)
    private val main = Handler(Looper.getMainLooper())
    private val muted = HashSet<Int>()
    private val queued = ArrayList<() -> Unit>()
    private var audio: AudioManager? = null
    private var vibrator: Vibrator? = null
    private var store: android.content.SharedPreferences? = null
    private val restoreNow = Runnable { restore() }

    /** Des sons sont coupés en ce moment (ce qui se dirait ne s'entendrait pas). */
    val isMuted get() = muted.isNotEmpty()

    /** Au lancement : si Nox a été arrêté pendant une écoute, les sons qu'il avait coupés sont rendus. */
    fun recover(ctx: Context) {
        val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).also { store = it }
        val left = sp.getString(KEY, "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
        if (left.isEmpty()) return
        val a = ctx.applicationContext.getSystemService(AudioManager::class.java) ?: return
        for (s in left) try { a.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Throwable) {}
        sp.edit().remove(KEY).apply()
        NoxLog.i("VOIX", "Sons coupés pendant une écoute interrompue : rendus")
    }

    /** Le micro s'ouvre : une vibration. */
    fun opened(ctx: Context) {
        vibrate(ctx, longArrayOf(0, PULSE_MS))
    }

    /** Le micro se coupe : deux vibrations, puis les sons reviennent après le bip de fin d'Android. */
    fun closed(ctx: Context) {
        vibrate(ctx, longArrayOf(0, PULSE_MS, PAUSE_MS, PULSE_MS))
        main.removeCallbacks(restoreNow)
        if (muted.isNotEmpty()) main.postDelayed(restoreNow, RESTORE_DELAY_MS)
    }

    /** Coupe les bips de la reconnaissance (sans effet si c'est déjà fait). */
    fun hush(ctx: Context) {
        main.removeCallbacks(restoreNow)
        val a = audio ?: ctx.applicationContext.getSystemService(AudioManager::class.java)?.also { audio = it } ?: return
        val first = muted.isEmpty()
        for (s in STREAMS) {
            if (s in muted) continue
            try {
                if (a.isStreamMute(s)) continue
                a.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0)
                muted += s
            } catch (t: Throwable) {
                NoxLog.w("VOIX", "Son $s non coupé pendant l'écoute : ${t.message}")
            }
        }
        if (first) NoxLog.d("VOIX", "Bips coupés pendant l'écoute (sons ${muted.joinToString()})")
        save()
    }

    /** [action] dès que les sons sont rendus (tout de suite s'ils ne sont pas coupés). */
    fun whenOpen(action: () -> Unit) {
        if (muted.isEmpty()) action() else queued += action
    }

    /** Rend les sons tout de suite. */
    fun restore() {
        main.removeCallbacks(restoreNow)
        val a = audio
        if (a != null) for (s in muted) try { a.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Throwable) {}
        muted.clear()
        save()
        val todo = queued.toList()
        queued.clear()
        todo.forEach { it() }
    }

    private fun vibrate(ctx: Context, pattern: LongArray) {
        val v = vibrator ?: ctx.applicationContext.getSystemService(Vibrator::class.java)?.also { vibrator = it } ?: return
        try {
            if (v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (t: Throwable) {
            NoxLog.d("VOIX", "Vibration impossible : ${t.message}")
        }
    }

    private fun save() { store?.edit()?.putString(KEY, muted.joinToString(","))?.apply() }

    private const val PULSE_MS = 70L
    private const val PAUSE_MS = 110L
    /** Le bip de fin d'Android arrive après la fermeture du micro : les sons ne reviennent qu'ensuite. */
    private const val RESTORE_DELAY_MS = 900L
    private const val FILE = "quiet"
    private const val KEY = "muted"
}
