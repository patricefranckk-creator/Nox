package com.application.nox

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.ContactsContract
import android.provider.MediaStore
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Une réponse de Nox vers l'extérieur : impression (ou PDF) par l'écran d'Android, mail préparé dans l'appli
 * de mail (l'utilisateur appuie lui-même sur Envoyer), fiche de la bibliothèque. Rien ne part tout seul.
 */
object Diffusion {

    /** Garde la page en vie le temps que l'impression la lise. */
    private var printing: WebView? = null

    /** Titre d'une réponse : son premier titre markdown, sinon sa première phrase (raccourcie). */
    fun title(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val head = lines.firstOrNull { it.startsWith("#") }?.trimStart('#')?.trim()
            ?: lines.firstOrNull()?.let { l -> l.split(Regex("(?<=[.!?:])\\s")).first() } ?: "Réponse de Nox"
        val t = plain(head).trimEnd('.', ':', ' ')
        return if (t.length <= 70) t else t.take(70).substringBeforeLast(' ') + "…"
    }

    /** Texte sans marques markdown (pour un mail). */
    fun plain(text: String): String = text.lines().joinToString("\n") { l ->
        l.replace(Regex("^\\s*#+\\s*"), "")
            .replace(Regex("^(\\s*)[*-]\\s+"), "$1• ")
            .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
            .replace(Regex("(?<![*\\w])\\*([^*]+)\\*(?![*\\w])"), "$1")
            .replace(Regex("`([^`]*)`"), "$1")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
    }.trim()

    fun print(a: Activity, title: String, text: String) {
        val web = WebView(a)
        printing = web
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                val pm = a.getSystemService(PrintManager::class.java)
                val name = "Nox · $title"
                pm.print(name, view.createPrintDocumentAdapter(name), PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
                NoxLog.i("DIFFUSION", "Impression ouverte : $title (${text.length} caractères)")
                printing = null
            }
        }
        web.loadDataWithBaseURL(null, html(title, text), "text/html", "UTF-8", null)
    }

    /** Ouvre l'appli de mail, texte et objet remplis ; [to] = adresse si trouvée. */
    fun mail(a: Activity, to: String?, title: String, text: String): Boolean {
        val body = plain(text)
        val send = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            if (to != null) putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        return try {
            a.startActivity(send); true
        } catch (_: Throwable) {
            try {
                a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("message/rfc822").apply {
                    if (to != null) putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, body)
                }, "Envoyer par mail")); true
            } catch (_: Throwable) { false }
        }
    }

    /** Adresse mail d'un contact (nom exact d'abord, sinon un nom qui le contient), ou null. */
    fun emailOf(ctx: Context, name: String): String? {
        if (Regex("^[^@\\s]+@[^@\\s]+\\.[a-z]{2,}$", RegexOption.IGNORE_CASE).matches(name.trim())) return name.trim()
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val q = fold(name)
        if (q.isEmpty()) return null
        var best: String? = null
        ctx.contentResolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Email.ADDRESS), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val n = fold(c.getString(0) ?: continue)
                val mail = c.getString(1) ?: continue
                if (n == q) return mail
                if (best == null && (n.split(' ').contains(q) || (q.length >= 3 && n.contains(q)))) best = mail
            }
        }
        return best
    }

    /** Photo d'origine rangée dans Images › Nox ; rend le nom du fichier, ou null. */
    fun savePhoto(ctx: Context, jpeg: ByteArray, title: String): String? = try {
        val name = "Nox " + java.text.SimpleDateFormat("yyyy-MM-dd HH'h'mm", java.util.Locale.FRANCE).format(java.util.Date()) + " " +
            title.replace(Regex("[^\\p{L}\\p{N} ]"), "").trim().take(40) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Nox")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("aucun emplacement")
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(jpeg) } ?: error("écriture impossible")
        name
    } catch (t: Throwable) {
        NoxLog.w("DIFFUSION", "Photo non enregistrée : ${t.message}")
        null
    }

    private fun fold(s: String) = Text.fold(s).replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun inline(s: String) = esc(s)
        .replace(Regex("\\*\\*([^*]+)\\*\\*"), "<b>$1</b>")
        .replace(Regex("(?<![*\\w])\\*([^*]+)\\*(?![*\\w])"), "<i>$1</i>")
        .replace(Regex("`([^`]*)`"), "<code>$1</code>")
        .replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")

    /** Page imprimable : titre, date, puis le texte (titres, listes, gras, paragraphes). */
    private fun html(title: String, text: String): String {
        val date = java.text.SimpleDateFormat("d MMMM yyyy", java.util.Locale.FRANCE).format(java.util.Date())
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html><head><meta charset='utf-8'><style>")
            .append("body{font-family:serif;font-size:12pt;line-height:1.45;margin:0 8mm;color:#111}")
            .append("h1{font-size:18pt;margin:0 0 2mm}h2{font-size:14pt;margin:5mm 0 2mm}h3{font-size:12.5pt;margin:4mm 0 1mm}")
            .append(".date{color:#666;font-size:10pt;margin-bottom:6mm}p{margin:0 0 3mm}li{margin-bottom:1mm}")
            .append("</style></head><body><h1>").append(esc(title)).append("</h1><div class='date'>Nox · ").append(date).append("</div>")
        var list: String? = null
        val para = StringBuilder()
        fun flush() { if (para.isNotEmpty()) { sb.append("<p>").append(para).append("</p>"); para.setLength(0) } }
        fun close() { list?.let { sb.append("</$it>") }; list = null }
        for (raw in text.lines()) {
            val l = raw.trim()
            val bullet = Regex("^[-*•]\\s+(.*)").matchEntire(l)
            val numbered = Regex("^\\d+[.)]\\s+(.*)").matchEntire(l)
            when {
                l.isEmpty() -> { flush(); close() }
                l.startsWith("#") -> {
                    flush(); close()
                    val level = (l.takeWhile { it == '#' }.length + 1).coerceIn(2, 3)
                    val h = l.trimStart('#').trim()
                    if (h != title) sb.append("<h$level>").append(inline(h)).append("</h$level>")
                }
                bullet != null || numbered != null -> {
                    flush()
                    val tag = if (bullet != null) "ul" else "ol"
                    if (list != tag) { close(); sb.append("<$tag>"); list = tag }
                    sb.append("<li>").append(inline((bullet ?: numbered)!!.groupValues[1])).append("</li>")
                }
                else -> { close(); if (para.isNotEmpty()) para.append("<br>"); para.append(inline(l)) }
            }
        }
        flush(); close()
        return sb.append("</body></html>").toString()
    }
}
