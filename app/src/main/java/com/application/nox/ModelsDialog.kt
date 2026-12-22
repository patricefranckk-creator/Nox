package com.application.nox

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import com.application.nox.Ui.dp
import com.application.nox.Ui.pillButton
import com.application.nox.Ui.sectionTitle
import com.application.nox.Ui.text
import java.io.File

/** Gestion des cerveaux de Nox : télécharger, importer, choisir, supprimer. */
class ModelsDialog(private val a: MainActivity) {

    private val store = a.store
    private var urlField: EditText? = null
    private var wasActive = true
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout
    private var dialog: NoxDialog? = null
    private val ticker = object : Runnable {
        override fun run() {
            if (dialog?.isShowing != true) return
            // On ne reconstruit la liste que si un téléchargement bouge, et jamais pendant la saisie d'un lien
            val active = store.downloadingFiles().isNotEmpty() || store.customDownloads().isNotEmpty()
            if ((active || wasActive) && urlField?.hasFocus() != true) render()
            wasActive = active
            handler.postDelayed(this, 800)
        }
    }

    fun show() {
        current = this
        body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(22), a.dp(8), a.dp(22), a.dp(8))
        }
        val sv = ScrollView(a).apply { addView(body) }
        dialog = NoxDialog.sheet(a)
            .setTitle("Cerveau de Nox")
            .setView(sv)
            .setPositiveButton("Fermer", null)
            .setOnDismissListener { handler.removeCallbacks(ticker); if (current === this) current = null }
            .show()
        render()
        handler.postDelayed(ticker, 800)
    }

    private fun render() {
        body.removeAllViews()
        val ram = store.totalRamGb()
        body.addView(a.text(
            String.format("Téléphone : %.1f Go de RAM · %s libres", ram, ModelStore.human(store.freeSpaceBytes())),
            12.5f, Ui.MUTED))
        body.addView(a.text("Tout tourne sur ton téléphone. Internet ne sert qu'à ce téléchargement unique.", 12.5f, Ui.MUTED)
            .apply { setPadding(0, a.dp(2), 0, 0) })

        body.addView(a.sectionTitle("Cœur · Gemma 4 série E"))
        store.catalog.forEach { body.addView(card(it)) }
        body.addView(a.sectionTitle("Mémoire sémantique (bibliothèque)"))
        body.addView(card(store.embedSpec))

        body.addView(a.sectionTitle("Duo Qwen3 · essai"))
        body.addView(duoGuide())

        body.addView(a.sectionTitle("Sans censure · GGUF (llama.cpp)"))
        body.addView(a.text("Moteur llama.cpp : processeur seulement, texte seul (pas d'image, de voix ni d'outils). Ces modèles répondent sans filtre.", 12.5f, Ui.MUTED))
        store.ggufSuggestions.forEach { body.addView(card(it)) }

        body.addView(a.sectionTitle("Gros modèles · MoE (llama.cpp)"))
        body.addView(a.text("Mélange d'experts : seule une petite partie du modèle travaille pour chaque mot. Plus gros que la RAM, " +
            "ils sont lus à la demande depuis le stockage : plus lents, mais bien plus savants. Texte seul.", 12.5f, Ui.MUTED))
        store.moeSuggestions.forEach { body.addView(card(it)) }

        val imported = store.localModels().filter { f -> store.specForFile(f.name)?.takeIf { it.file == f.name } == null }
        if (imported.isNotEmpty()) {
            body.addView(a.sectionTitle("Modèles importés"))
            imported.forEach { body.addView(fileCard(it)) }
        }

        val custom = store.customDownloads()
        if (custom.isNotEmpty()) {
            body.addView(a.sectionTitle("Téléchargements perso"))
            custom.forEach { (file, dl) -> body.addView(customCard(file, dl)) }
        }

        body.addView(a.sectionTitle("Depuis un lien Hugging Face"))
        body.addView(a.text("Colle le lien d'un fichier .litertlm Gemma série E (3n ou 4) ou d'un .gguf : page du fichier ou lien de téléchargement.", 13f, Ui.MUTED))
        urlField = EditText(a).apply {
            setText(pendingUrl)
            hint = "huggingface.co/…/modele.litertlm ou .gguf"
            setHintTextColor(Ui.MUTED)
            setTextColor(Ui.TEXT)
            textSize = 13.5f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = Ui.rounded(Ui.CARD, a.dp(14).toFloat(), 0x22FFFFFF, a.dp(1))
            setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) { pendingUrl = s?.toString() ?: "" }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        body.addView(urlField, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(8) })
        body.addView(row(a.pillButton("Télécharger ce lien") {
            val err = store.downloadUrl(pendingUrl)
            if (err != null) a.toast(err) else {
                pendingUrl = ""
                a.toast("Téléchargement lancé")
            }
            render()
        }).apply { setPadding(0, a.dp(8), 0, 0) })

        body.addView(a.sectionTitle("Depuis le téléphone"))
        body.addView(a.text("Un .litertlm ou .gguf déjà téléchargé (navigateur, Drive…) ?", 13f, Ui.MUTED))
        body.addView(row(a.pillButton("Importer un fichier .litertlm ou .gguf", filled = false) { pickFile() }).apply { setPadding(0, a.dp(8), 0, 0) })
    }

    private fun card(s: ModelStore.Spec): View {
        val box = cardBox(selected = a.prefs.modelPath == store.fileFor(s).absolutePath && store.isInstalled(s))
        box.addView(a.text(s.title, 16f, Ui.TEXT, bold = true))
        box.addView(a.text("${ModelStore.human(s.sizeBytes)} · ${s.pitch}", 13f, Ui.MUTED).apply { setPadding(0, a.dp(4), 0, a.dp(8)) })
        s.sheet?.let { box.addView(sheet(it)) }

        val dl = store.downloadOf(s)
        when {
            dl != null && dl.active -> {
                val tot = dl.total.takeIf { it > 0 } ?: s.sizeBytes
                val pct = (dl.got * 100 / tot).toInt()
                val pb = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100; progress = pct
                    isIndeterminate = dl.state == ModelStore.ST_PENDING
                    progressTintList = android.content.res.ColorStateList.valueOf(Ui.CYAN)
                }
                box.addView(pb, LinearLayout.LayoutParams(-1, a.dp(8)))
                val label = when (dl.state) {
                    ModelStore.ST_PAUSED -> "${dl.error ?: "Réseau coupé"} · $pct %"
                    ModelStore.ST_PENDING -> "Connexion à Hugging Face…"
                    else -> "Téléchargement · $pct % · ${ModelStore.human(dl.got)} / ${ModelStore.human(tot)} · garde Nox ouvert"
                }
                box.addView(a.text(label, 12.5f, Ui.MUTED).apply { setPadding(0, a.dp(6), 0, a.dp(6)) })
                box.addView(row(a.pillButton("Annuler", filled = false) { store.cancel(s); render() }))
            }
            store.isInstalled(s) && s === store.embedSpec -> {
                val f = store.fileFor(s)
                box.addView(a.text(if (a.library.semantic) "✓ Actif · ${a.library.stats()}" else "Installé · activation…", 12.5f, Ui.CYAN)
                    .apply { setPadding(0, 0, 0, a.dp(8)) })
                box.addView(row(a.pillButton("Supprimer", filled = false) { confirmDelete(f) }))
            }
            store.isInstalled(s) -> {
                val f = store.fileFor(s)
                val active = a.prefs.modelPath == f.absolutePath
                box.addView(row(
                    a.pillButton(if (active) "✓ Actif" else "Utiliser", filled = !active) { if (!active) use(f) },
                    a.pillButton("Supprimer", filled = false) { confirmDelete(f) },
                ))
            }
            else -> {
                if (dl?.state == ModelStore.ST_FAILED) {
                    box.addView(a.text("✖ ${dl.error}", 12.5f, Ui.MUTED).apply { setPadding(0, 0, 0, a.dp(8)) })
                }
                val already = store.partialBytes(s)
                val label = if (already > 0) "Reprendre (${ModelStore.human(already)} déjà là)" else "Télécharger"
                box.addView(row(a.pillButton(label) {
                    if (store.freeSpaceBytes() < s.sizeBytes - already + 300_000_000L) a.toast("Espace insuffisant")
                    else { store.download(s); render() }
                }))
            }
        }
        if (s.latestUrl != null && dl?.active != true) {
            val latest = File(store.dir(), store.latestFileOf(s))
            if (!latest.exists() && store.customDownloads()[latest.name]?.active != true) {
                box.addView(a.text("Google a publié une version plus récente de ce fichier. Nox garde par défaut la version testée ; tu peux essayer la nouvelle à côté.", 12f, Ui.MUTED)
                    .apply { setPadding(0, a.dp(10), 0, a.dp(4)) })
                box.addView(row(a.pillButton("Essayer la dernière version", filled = false) {
                    val err = store.downloadLatest(s)
                    if (err != null) a.toast(err)
                    render()
                }))
            }
        }
        return box
    }

    /**
     * Guide du duo en trois étapes : télécharger le Qwen3 4B, puis le Qwen3 1.7B, puis activer.
     * Le petit devine les mots suivants, le grand les vérifie d'un seul passage : même réponse, plus vite.
     */
    private fun duoGuide(): View {
        val main = store.duoMain()
        val draft = store.duoDraft()
        val box = cardBox(selected = a.prefs.duo && a.engine.duoActive)
        box.addView(a.text("Le petit Qwen3 1.7B devine les mots suivants, le Qwen3 4B les vérifie d'un coup et garde ceux qu'il " +
            "aurait écrits lui-même : la réponse est celle du 4B, en plus rapide quand le petit devine bien. " +
            "Il faut les deux modèles (≈ 3,5 Go de stockage, ≈ 4,2 Go de RAM). Texte seul, comme tous les GGUF.", 13f, Ui.MUTED)
            .apply { setPadding(0, 0, 0, a.dp(10)) })
        box.addView(duoStep("1", main, "vérifie et écrit la réponse"))
        box.addView(duoStep("2", draft, "propose les mots suivants"))
        val ready = store.isInstalled(main) && store.isInstalled(draft)
        val current = store.specForFile(File(a.prefs.modelPath).name)
        val runningDuo = a.prefs.duo && a.engine.duoActive
        box.addView(a.text("3  ·  Activer le duo", 14f, Ui.TEXT, bold = true).apply { setPadding(0, a.dp(10), 0, a.dp(6)) })
        when {
            runningDuo -> {
                box.addView(a.text("✓ Duo actif : chaque réponse indique « duo … % gardés ». Lance le banc d'essai pour comparer avec le 4B seul.", 12.5f, Ui.CYAN)
                    .apply { setPadding(0, 0, 0, a.dp(8)) })
                box.addView(row(a.pillButton("Arrêter le duo", filled = false) { a.prefs.duo = false; dialog?.dismiss(); a.loadModel() }))
            }
            ready -> box.addView(row(a.pillButton(if (a.prefs.duo) "Relancer le duo" else "Activer le duo") {
                a.prefs.duo = true
                // un autre Qwen3 4B déjà actif (Josiefied) accepte aussi le petit modèle : on le garde
                if (current?.duoWith != null) { dialog?.dismiss(); a.loadModel() } else use(store.fileFor(main))
            }))
            else -> box.addView(a.text("Télécharge d'abord les deux modèles ci-dessus.", 12.5f, Ui.MUTED))
        }
        return box
    }

    private fun duoStep(n: String, s: ModelStore.Spec, role: String): View {
        val line = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, a.dp(4), 0, a.dp(4))
        }
        line.addView(a.text("$n  ·  ${s.title.substringBefore("  ")}\n$role", 14f, Ui.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
        val dl = store.downloadOf(s)
        when {
            store.isInstalled(s) && dl?.active != true -> line.addView(a.text("✓ installé", 13f, Ui.CYAN))
            dl != null && dl.active -> {
                val tot = dl.total.takeIf { it > 0 } ?: s.sizeBytes
                line.addView(a.text("${(dl.got * 100 / tot).toInt()} %", 13f, Ui.MUTED))
            }
            else -> {
                val already = store.partialBytes(s)
                line.addView(a.pillButton("Télécharger · ${ModelStore.human(s.sizeBytes - already)}", filled = false) {
                    if (store.freeSpaceBytes() < s.sizeBytes - already + 300_000_000L) a.toast("Espace insuffisant")
                    else { store.download(s); render() }
                }, LinearLayout.LayoutParams(-2, a.dp(40)))
            }
        }
        return line
    }

    /** Fiche technique : une ligne par point, intitulé à gauche, valeur à droite. */
    private fun sheet(sh: ModelStore.Sheet): View {
        val table = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8))
            background = Ui.rounded(0x40000000, a.dp(12).toFloat(), Ui.STROKE, a.dp(1))
        }
        listOf("Cerveau" to sh.brain, "Architecture" to sh.kind, "Précision" to sh.precision, "RAM" to sh.ram,
            "Vitesse" to sh.speed, "Sait faire" to sh.skills, "Français" to sh.french).forEach { (k, v) ->
            table.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, a.dp(3), 0, a.dp(3))
                addView(a.text(k, 12.5f, Ui.MUTED), LinearLayout.LayoutParams(a.dp(96), -2))
                addView(a.text(v, 12.5f, Ui.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        return table.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(10) } }
    }

    private fun customCard(file: String, dl: ModelStore.Dl): View {
        val box = cardBox(false)
        box.addView(a.text(file.substringBeforeLast('.'), 15f, Ui.TEXT, bold = true))
        val got = dl.got
        val tot = dl.total
        val pct = if (tot > 0) (got * 100 / tot).toInt() else 0
        box.addView(ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = pct; isIndeterminate = tot <= 0 && dl.active
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.CYAN)
        }, LinearLayout.LayoutParams(-1, a.dp(8)).apply { topMargin = a.dp(8) })
        val label = when (dl.state) {
            ModelStore.ST_FAILED -> "✖ ${dl.error}"
            ModelStore.ST_DONE -> "Terminé : il apparaît dans « Modèles importés »"
            ModelStore.ST_PAUSED -> "${dl.error ?: "Réseau coupé"} · $pct %"
            ModelStore.ST_PENDING -> "Connexion à Hugging Face…"
            else -> if (tot > 0) "$pct % · ${ModelStore.human(got)} / ${ModelStore.human(tot)}" else ModelStore.human(got)
        }
        box.addView(a.text(label, 12.5f, Ui.MUTED).apply { setPadding(0, a.dp(6), 0, a.dp(6)) })
        box.addView(row(a.pillButton(if (dl.active) "Annuler" else "Retirer", filled = false) { store.cancelCustom(file); render() }))
        return box
    }

    private fun fileCard(f: File): View {
        val active = a.prefs.modelPath == f.absolutePath
        val box = cardBox(active)
        val old = store.specForFile(f.name)?.takeIf { f.name in it.alsoFiles }
        box.addView(a.text(old?.let { "${it.title.substringBefore("  ")} · version Q4_K_M" } ?: f.nameWithoutExtension, 15f, Ui.TEXT, bold = true))
        if (old != null) box.addView(a.text("Plus lente que la version Q4_0 proposée plus haut : tu peux la remplacer.", 12f, Ui.MUTED))
        box.addView(a.text(ModelStore.human(f.length()), 12.5f, Ui.MUTED).apply { setPadding(0, a.dp(2), 0, a.dp(8)) })
        box.addView(row(
            a.pillButton(if (active) "✓ Actif" else "Utiliser", filled = !active) { if (!active) use(f) },
            a.pillButton("Supprimer", filled = false) { confirmDelete(f) },
        ))
        return box
    }

    private fun use(f: File) {
        a.prefs.modelPath = f.absolutePath
        dialog?.dismiss()
        a.loadModel()
    }

    private fun confirmDelete(f: File) {
        NoxDialog.Builder(a)
            .setMessage("Supprimer ${f.name} (${ModelStore.human(f.length())}) ?")
            .setPositiveButton("Supprimer") { _, _ ->
                val wasActive = a.prefs.modelPath == f.absolutePath
                store.delete(f)
                if (wasActive) { a.prefs.modelPath = ""; a.toast("Modèle actif supprimé") }
                if (f.name == store.embedSpec.file) a.library.disableSemantic()
                render()
            }
            .setNegativeButton("Annuler", null).show()
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        a.startActivityForResult(i, REQ_IMPORT)
    }

    private fun cardBox(selected: Boolean) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(a.dp(16), a.dp(14), a.dp(16), a.dp(14))
        background = Ui.rounded(if (selected) Ui.SURFACE_HI else Ui.CARD, a.dp(18).toFloat(),
            if (selected) Ui.ACCENT else 0x22FFFFFF, a.dp(1))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(10) }
    }

    private fun row(vararg views: View) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.START
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = a.dp(10) })
        }
    }

    companion object {
        const val REQ_IMPORT = 4242
        private var current: ModelsDialog? = null
        /** Survit au rafraîchissement de la liste (toutes les 0,8 s) pendant la saisie. */
        private var pendingUrl = ""

        fun onImportResult(a: MainActivity, resultCode: Int, data: Intent?) {
            val uri = data?.data
            if (resultCode != Activity.RESULT_OK || uri == null) return
            val prog = a.text("Copie du modèle… 0 %", 15f, Ui.TEXT).apply { setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(10)) }
            val d = NoxDialog.Builder(a).setTitle("Import").setView(prog).setCancelable(false).show()
            a.store.import(uri, progress = { p -> prog.text = "Copie du modèle… $p %" }) { file, err ->
                d.dismiss()
                if (file == null) { a.toast(err ?: "Échec"); return@import }
                a.prefs.modelPath = file.absolutePath
                current?.dialog?.dismiss()
                a.loadModel()
            }
        }
    }
}
