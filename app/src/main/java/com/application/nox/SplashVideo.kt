package com.application.nox

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView

/**
 * Une vidéo jouée une fois, sans son, figée sur sa dernière image : l'allumage de l'écran de démarrage
 * (assets/holo/nox_startup.mp4 par défaut) ou la fermeture de Nox. Décodage matériel, tout est libéré
 * à la fermeture de l'écran. [onEnd] est appelé à la fin de la vidéo, ou tout de suite si elle est illisible.
 */
class SplashVideo(ctx: Context, private val clip: HoloAssets.Clip? = null, private val onEnd: (() -> Unit)? = null) {

    val view = TextureView(ctx).apply { isOpaque = false }
    private val assets = ctx.assets
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var wanted = false
    private var released = false

    init {
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                surface = Surface(st)
                if (wanted) start()
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { release(); return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    fun play() {
        wanted = true
        if (surface != null) start()
    }

    private fun start() {
        val s = surface ?: return
        if (released || player != null) return
        try {
            val p = MediaPlayer()
            player = p
            val f = clip?.file
            if (f != null) p.setDataSource(f.absolutePath)
            else assets.openFd(clip?.asset ?: ASSET).use { fd -> p.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length) }
            p.setSurface(s)
            p.isLooping = false
            p.setVolume(0f, 0f)
            p.setOnVideoSizeChangedListener { _, w, h -> HoloView.cropCenter(view, w, h) }
            p.setOnPreparedListener { it.start() }
            p.setOnCompletionListener { onEnd?.invoke() }
            p.setOnErrorListener { _, what, extra -> NoxLog.w("SPLASH", "Vidéo ${clip?.name ?: "d'allumage"} illisible ($what/$extra)"); onEnd?.invoke(); true }
            p.prepareAsync()
        } catch (t: Throwable) {
            NoxLog.w("SPLASH", "Vidéo ${clip?.name ?: "d'allumage"} indisponible : ${t.message}")
            onEnd?.invoke()
        }
    }

    fun release() {
        released = true
        player?.let { try { it.reset(); it.release() } catch (_: Throwable) {} }
        player = null
        surface?.release()
        surface = null
    }

    private companion object {
        const val ASSET = "holo/nox_startup.mp4"
    }
}
