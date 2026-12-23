package com.application.nox

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Silence des bips de la reconnaissance vocale : le service d'Android joue un son à chaque ouverture et
 * fermeture du micro, et l'écoute continue de Nox le rouvre souvent. Pendant l'écoute, on coupe les sons
 * des médias, des notifications et du système, puis on les rend tels qu'ils étaient (seulement ceux qu'on a coupés).
 */
object Quiet {

    private val STREAMS = intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)
    private val main = Handler(Looper.getMainLooper())
    private val muted = HashSet<Int>()
    private var audio: AudioManager? = null
    private val restoreNow = Runnable { restore() }
    private var store: android.content.SharedPreferences? = null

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

    private fun save() { store?.edit()?.putString(KEY, muted.joinToString(","))?.apply() }

    /** Coupe les bips (sans effet si c'est déjà fait). */
    fun hush(ctx: Context) {
        main.removeCallbacks(restoreNow)
        val a = audio ?: ctx.applicationContext.getSystemService(AudioManager::class.java)?.also { audio = it } ?: return
        for (s in STREAMS) {
            if (s in muted) continue
            try {
                if (a.isStreamMute(s)) continue
                a.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0)
                muted += s
            } catch (t: Throwable) {
                NoxLog.d("VOIX", "Son $s non coupé : ${t.message}")
            }
        }
        save()
    }

    /** Rend les sons un peu plus tard : le bip de fin d'écoute arrive juste après le résultat. */
    fun restoreSoon() {
        main.removeCallbacks(restoreNow)
        if (muted.isNotEmpty()) main.postDelayed(restoreNow, RESTORE_DELAY_MS)
    }

    /** Rend les sons tout de suite (Nox va parler). */
    fun restore() {
        main.removeCallbacks(restoreNow)
        val a = audio ?: return
        for (s in muted) try { a.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Throwable) {}
        muted.clear()
        save()
    }

    private const val RESTORE_DELAY_MS = 700L
    private const val FILE = "quiet"
    private const val KEY = "muted"
}
