package com.application.nox

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Catalogue, téléchargement et import des modèles .litertlm (LiteRT-LM) et .gguf (llama.cpp). */
class ModelStore(private val ctx: Context) {

    data class Spec(
        val id: String,
        val title: String,
        val file: String,
        val url: String,
        val sizeBytes: Long,
        val pitch: String,
        /** Taille de contexte maximale compilée dans le fichier. */
        val maxCtx: Int = 8192,
        /** Taille minimale pour considérer le fichier complet. */
        val minBytes: Long = (sizeBytes * 0.9).toLong(),
        /** La dernière version publiée par Google, quand elle diffère de [url] (à essayer, gardée à part). */
        val latestUrl: String? = null,
        /** Anciens noms du même modèle (versions déjà proposées avant), toujours reconnus. */
        val alsoFiles: List<String> = emptyList(),
        /** Fiche technique affichée dans la page des modèles. */
        val sheet: Sheet? = null,
        /** Duo : identifiant du petit modèle de la même famille qui peut lui proposer des jetons. */
        val duoWith: String? = null,
    )

    /** Fiche technique en langage simple : vitesses mesurées sur le téléphone quand c'est écrit, sinon estimées. */
    data class Sheet(
        val brain: String,
        val kind: String,
        val precision: String,
        val ram: String,
        val speed: String,
        val skills: String,
        val french: String,
    )

    /*
     * Les liens pointent sur une version précise du fichier, celle que le moteur de Nox lit : le 14/12/2026,
     * Google a remplacé les Gemma 4 par une version réorganisée (poids externalisés) que le moteur d'alors
     * refusait (« Failed to create engine »). La dernière version reste à essayer à part (latestUrl).
     */

    val catalog = listOf(
        Spec(
            "gemma4-e2b", "Gemma 4 E2B  ·  recommandé",
            "gemma-4-E2B-it.litertlm",
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/0cf3bf1bda4b23e529296ca85ea8ba97807e027c/gemma-4-E2B-it.litertlm",
            2_588_147_712L,
            "Le meilleur équilibre pour ton Snapdragon 6 Gen 4 et 8 Go : rapide, très bon français, outils et vue.",
            latestUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            sheet = Sheet("2 milliards de paramètres actifs (5 au total)", "« E » : une partie reste sur le stockage, lue à la demande",
                "4 bits", "≈ 3 Go", "≈ 9 jetons/s (mesuré, CPU)", GEMMA_SKILLS, "très bon"),
        ),
        Spec(
            "gemma4-e4b", "Gemma 4 E4B  ·  puissance max",
            "gemma-4-E4B-it.litertlm",
            "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/f254b5ba6e36f7d89cc7892e268e9877bc20f0a0/gemma-4-E4B-it.litertlm",
            3_659_530_240L,
            "Nettement plus intelligent, environ 2× plus lent. Ferme les autres applis : la RAM sera juste.",
            latestUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            sheet = Sheet("4 milliards de paramètres actifs (8 au total)", "« E » : une partie reste sur le stockage, lue à la demande",
                "4 bits", "≈ 4,5 Go", "≈ 4 à 5 jetons/s (estimé)", GEMMA_SKILLS, "excellent"),
        ),
    )

    /**
     * Mémoire sémantique : EmbeddingGemma 2 (même famille que le cœur), utilisé par la bibliothèque (RAG)
     * pour chercher par le sens. Seul l'encodeur texte est chargé (~200 Mo de RAM).
     */
    val embedSpec = Spec(
        "embeddinggemma2", "EmbeddingGemma 2  ·  mémoire sémantique",
        "embeddinggemma-2-740m.litertlm",
        "https://huggingface.co/litert-community/embeddinggemma-2-740m-litert-lm/resolve/8e39b14c46793eb93dbcda2aa21c6c7bf9779689/embeddinggemma-2-740m.litertlm",
        485_000_000L,
        minBytes = 120_000_000L,
        pitch = "Fait chercher Nox par le sens dans tes notes, documents et anciennes conversations (« dentiste » retrouve « RDV Dr Martin »). Sans lui, la recherche se fait par mots-clés.",
    )

    fun embedFile(): File? = fileFor(embedSpec).takeIf { isInstalled(embedSpec) && downloadOf(embedSpec)?.active != true }

    fun specForFile(name: String): Spec? =
        catalog.firstOrNull { it.file == name || latestFileOf(it) == name } ?: (ggufSuggestions + moeSuggestions).firstOrNull { it.file == name || name in it.alsoFiles }

    private fun isEmbedding(name: String) = name.lowercase().contains("embedding")

    /**
     * Modèles GGUF sans censure proposés (llama.cpp, CPU, texte seul), au format Q4_0 : llama.cpp le
     * réorganise au chargement pour les instructions i8mm/dotprod des processeurs ARM récents, et lit
     * alors le texte 2 à 3 fois plus vite qu'en Q4_K_M, pour une qualité à peine inférieure.
     */
    val ggufSuggestions = listOf(
        Spec(
            "qwen3-4b-abliterated", "Qwen3 4B abliterated",
            "mlabonne_Qwen3-4B-abliterated-Q4_0.gguf",
            "https://huggingface.co/bartowski/mlabonne_Qwen3-4B-abliterated-GGUF/resolve/main/mlabonne_Qwen3-4B-abliterated-Q4_0.gguf",
            2_375_772_704L,
            "Sans censure, bon français, plus lent que Gemma (CPU).",
            alsoFiles = listOf("mlabonne_Qwen3-4B-abliterated-Q4_K_M.gguf"),
            duoWith = DUO_DRAFT,
            sheet = Sheet("4 milliards de paramètres", DENSE, "4 bits (Q4_0)", "≈ 2,8 Go", "≈ 5 à 7 jetons/s (estimé)", TEXT_ONLY, "bon"),
        ),
        Spec(
            "qwen3-1.7b-abliterated", "Qwen3 1.7B abliterated",
            "mlabonne_Qwen3-1.7B-abliterated-Q4_0.gguf",
            "https://huggingface.co/bartowski/mlabonne_Qwen3-1.7B-abliterated-GGUF/resolve/main/mlabonne_Qwen3-1.7B-abliterated-Q4_0.gguf",
            1_056_782_272L,
            "Sans censure, léger et rapide, réponses plus simples.",
            alsoFiles = listOf("mlabonne_Qwen3-1.7B-abliterated-Q4_K_M.gguf"),
            sheet = Sheet("1,7 milliard de paramètres", DENSE, "4 bits (Q4_0)", "≈ 1,4 Go", "≈ 12 à 16 jetons/s (estimé)", TEXT_ONLY, "correct"),
        ),
        Spec(
            "josiefied-qwen3-4b", "Josiefied Qwen3 4B  ·  le plus libre",
            "Josiefied-Qwen3-4B-abliterated-v2.i1-Q4_0.gguf",
            "https://huggingface.co/mradermacher/Josiefied-Qwen3-4B-abliterated-v2-i1-GGUF/resolve/main/Josiefied-Qwen3-4B-abliterated-v2.i1-Q4_0.gguf",
            2_375_773_664L,
            "Réentraîné pour obéir sans moraliser, puis débridé.",
            alsoFiles = listOf("Josiefied-Qwen3-4B-abliterated-v2.Q4_K_M.gguf"),
            duoWith = DUO_DRAFT,
            sheet = Sheet("4 milliards de paramètres", DENSE, "4 bits (Q4_0)", "≈ 2,8 Go", "≈ 5 à 7 jetons/s (estimé)", TEXT_ONLY, "bon"),
        ),
        Spec(
            "dolphin3-llama3.2-3b", "Dolphin 3.0 Llama 3.2 3B",
            "Dolphin3.0-Llama3.2-3B-Q4_0.gguf",
            "https://huggingface.co/bartowski/Dolphin3.0-Llama3.2-3B-GGUF/resolve/main/Dolphin3.0-Llama3.2-3B-Q4_0.gguf",
            1_921_913_984L,
            "Entraîné sans refus ni sermons. Léger, français moyen.",
            alsoFiles = listOf("Dolphin3.0-Llama3.2-3B-Q4_K_M.gguf"),
            sheet = Sheet("3 milliards de paramètres", DENSE, "4 bits (Q4_0)", "≈ 2,3 Go", "≈ 7 à 9 jetons/s (estimé)", TEXT_ONLY, "moyen"),
        ),
        Spec(
            "gemma3-4b-abliterated", "Gemma 3 4B abliterated",
            "mlabonne_gemma-3-4b-it-abliterated-Q4_0.gguf",
            "https://huggingface.co/bartowski/mlabonne_gemma-3-4b-it-abliterated-GGUF/resolve/main/mlabonne_gemma-3-4b-it-abliterated-Q4_0.gguf",
            2_370_065_824L,
            "Sans censure, le meilleur français des GGUF proposés.",
            alsoFiles = listOf("mlabonne_gemma-3-4b-it-abliterated-Q4_K_M.gguf"),
            sheet = Sheet("4 milliards de paramètres", DENSE, "4 bits (Q4_0)", "≈ 2,8 Go", "≈ 5 à 7 jetons/s (estimé)", TEXT_ONLY, "très bon"),
        ),
    )

    /**
     * Mélanges d'experts (MoE) : seule une petite partie du modèle travaille pour chaque mot. Plus gros que
     * la RAM, ils sont lus à la demande depuis le stockage : Android garde en mémoire les experts les plus servis.
     */
    val moeSuggestions = listOf(
        Spec(
            "lfm2-8b-a1b", "LFM2 8B-A1B  ·  MoE rapide",
            "LFM2-8B-A1B-Q4_0.gguf",
            "https://huggingface.co/LiquidAI/LFM2-8B-A1B-GGUF/resolve/main/LFM2-8B-A1B-Q4_0.gguf",
            4_733_893_312L,
            "Conçu pour les téléphones par Liquid AI : le savoir d'un 8B, la vitesse d'un 1,5B.",
            maxCtx = 32768,
            sheet = Sheet("8,3 milliards de paramètres, 1,5 actif par mot", "MoE : 32 experts, 4 au travail à chaque mot",
                "4 bits (Q4_0)", "≈ 4 à 5 Go, lu en partie depuis le stockage", "≈ 8 à 15 jetons/s (estimé)", TEXT_ONLY, "correct"),
        ),
        Spec(
            "qwen3-30b-a3b", "Qwen3 30B-A3B Instruct  ·  MoE géant",
            "Qwen3-30B-A3B-Instruct-2507-UD-Q3_K_XL.gguf",
            "https://huggingface.co/unsloth/Qwen3-30B-A3B-Instruct-2507-GGUF/resolve/main/Qwen3-30B-A3B-Instruct-2507-UD-Q3_K_XL.gguf",
            13_833_048_480L,
            "Un vrai gros modèle sur téléphone, pour les questions difficiles où l'on accepte d'attendre. Il faut 14 Go libres.",
            maxCtx = 32768,
            sheet = Sheet("30,5 milliards de paramètres, 3,3 actifs par mot", "MoE : 128 experts, 8 au travail à chaque mot",
                "≈ 3,5 bits (Q3_K_XL dynamique)", "tout ce qui est libre, le reste lu depuis le stockage", "≈ 0,5 à 2 jetons/s (estimé, très lent)", TEXT_ONLY, "très bon"),
        ),
    )

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    fun dir(): File = (ctx.getExternalFilesDir("models") ?: File(ctx.filesDir, "models")).apply { mkdirs() }

    fun fileFor(s: Spec) = File(dir(), s.file)

    fun isInstalled(s: Spec): Boolean {
        val f = fileFor(s)
        return f.exists() && f.length() > s.minBytes
    }

    /** Tous les modèles présents (catalogue + imports), .litertlm et .gguf. */
    fun localModels(): List<File> {
        val busy = downloadingFiles()
        return dir().listFiles { f -> f.isFile && isModelFile(f.name) && f.name !in busy && !isEmbedding(f.name) }
            ?.sortedBy { it.name }.orEmpty()
    }

    /** Fichiers en cours de téléchargement (catalogue + liens perso) : jamais proposés tant qu'incomplets. */
    fun downloadingFiles(): Set<String> = downloads.filterValues { it.dl.active }.keys.toSet()

    fun specById(id: String): Spec? = (catalog + ggufSuggestions + moeSuggestions).firstOrNull { it.id == id }

    /** Le duo conseillé : Qwen3 4B (vérifie) et Qwen3 1.7B (propose). */
    fun duoMain(): Spec = specById(DUO_MAIN)!!
    fun duoDraft(): Spec = specById(DUO_DRAFT)!!

    /** Petit modèle installé qui peut accompagner [file] en duo, ou null. */
    fun duoPartnerFor(file: File): File? {
        val draft = specForFile(file.name)?.duoWith?.let { specById(it) } ?: return null
        return fileFor(draft).takeIf { isInstalled(draft) && downloadOf(draft)?.active != true }
    }

    fun totalRamBytes(): Long {
        val mi = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        return mi.totalMem
    }

    fun totalRamGb(): Double {
        val mi = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        return mi.totalMem / 1e9
    }

    fun freeSpaceBytes(): Long = dir().usableSpace

    // ----------------------------------------------------------- téléchargement

    /**
     * Un téléchargement mené par Nox lui-même (et non plus par le gestionnaire d'Android, qui restait
     * « En attente » sur Honor) : vraie progression, reprise après une coupure, erreur exacte.
     * Le fichier s'écrit en « .part » et ne prend son vrai nom qu'une fois complet.
     */
    class Dl(val file: String, val url: String, val minBytes: Long) {
        @Volatile var state = ST_PENDING
        @Volatile var got = 0L
        @Volatile var total = -1L
        @Volatile var error: String? = null
        @Volatile var cancelled = false
        val active get() = state == ST_PENDING || state == ST_RUNNING || state == ST_PAUSED
    }

    fun download(s: Spec) = start(s.file, s.url, s.minBytes, custom = false)

    /** Le téléchargement en cours (ou terminé en échec) d'un modèle du catalogue, ou null. */
    fun downloadOf(s: Spec): Dl? = downloads[s.file]?.takeIf { !it.custom }?.dl

    fun cancel(s: Spec) = cancelFile(s.file)

    /** Octets déjà reçus d'un téléchargement interrompu (fichier « .part »), repris au prochain lancement. */
    fun partialBytes(s: Spec): Long = File(dir(), s.file + PART).length()

    private fun start(file: String, url: String, minBytes: Long, custom: Boolean): Dl {
        downloads[file]?.dl?.takeIf { it.active }?.let { return it }
        val dl = Dl(file, url, minBytes)
        downloads[file] = Entry(dl, custom)
        pool.execute { run(dl) }
        return dl
    }

    private fun cancelFile(file: String) {
        downloads.remove(file)?.dl?.let { it.cancelled = true }
        File(dir(), file + PART).delete()
    }

    private fun run(dl: Dl) {
        val part = File(dir(), dl.file + PART)
        val out = File(dir(), dl.file)
        val lock = ctx.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Nox:telechargement")
        lock.acquire(4 * 60 * 60 * 1000L)
        val clock = NoxLog.chrono()
        NoxLog.i("MODELES", "Téléchargement de ${dl.file} · ${dl.url}")
        try {
            var failures = 0
            while (!dl.cancelled) {
                var conn: HttpURLConnection? = null
                try {
                    val from = part.length()
                    conn = (URL(dl.url).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = true
                        connectTimeout = 20_000
                        readTimeout = 30_000
                        setRequestProperty("User-Agent", "Nox")
                        if (from > 0) setRequestProperty("Range", "bytes=$from-")
                    }
                    val code = conn.responseCode
                    if (code == 416 && from > 0) break
                    if (code != 200 && code != 206) {
                        fail(dl, httpMessage(code))
                        return
                    }
                    val resume = code == 206
                    if (!resume) part.delete()
                    val len = conn.contentLengthLong
                    dl.got = if (resume) from else 0L
                    dl.total = if (len > 0) dl.got + len else -1L
                    dl.state = ST_RUNNING
                    dl.error = null
                    conn.inputStream.use { input ->
                        FileOutputStream(part, resume).use { o ->
                            val buf = ByteArray(1 shl 20)
                            while (!dl.cancelled) {
                                val r = input.read(buf)
                                if (r < 0) break
                                o.write(buf, 0, r)
                                dl.got += r
                            }
                        }
                    }
                    break
                } catch (e: IOException) {
                    failures++
                    if (failures > MAX_RETRIES) {
                        fail(dl, "Connexion perdue (${e.message ?: e.javaClass.simpleName}). Touche « Reprendre » : le téléchargement repart là où il s'est arrêté.")
                        return
                    }
                    val wait = minOf(60, 5 * failures)
                    dl.state = ST_PAUSED
                    dl.error = "Réseau coupé : nouvel essai dans $wait s"
                    NoxLog.w("MODELES", "${dl.file} : coupure (${e.message}), essai $failures/$MAX_RETRIES dans $wait s")
                    Thread.sleep(wait * 1000L)
                } finally {
                    conn?.disconnect()
                }
            }
            if (dl.cancelled) {
                part.delete()
                NoxLog.i("MODELES", "Téléchargement de ${dl.file} annulé")
                return
            }
            if (part.length() < dl.minBytes) {
                part.delete()
                fail(dl, "Fichier incomplet (${human(part.length())}) : réessaie.")
                return
            }
            out.delete()
            if (!part.renameTo(out)) {
                fail(dl, "Le fichier n'a pas pu être enregistré.")
                return
            }
            dl.state = ST_DONE
            NoxLog.p("MODELES", "${dl.file} téléchargé : ${human(out.length())} en ${clock.ms() / 1000} s")
        } catch (t: Throwable) {
            fail(dl, t.message ?: t.javaClass.simpleName)
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun fail(dl: Dl, message: String) {
        dl.state = ST_FAILED
        dl.error = message
        NoxLog.e("MODELES", "Téléchargement de ${dl.file} raté : $message")
    }

    private fun httpMessage(code: Int): String = when (code) {
        401, 403 -> "Accès refusé par Hugging Face (HTTP $code) : ce fichier demande un compte ou l'accord d'une licence sur le site."
        404 -> "Fichier introuvable (HTTP 404) : lien invalide, ou modèle retiré ou renommé."
        429 -> "Hugging Face limite les téléchargements (HTTP 429) : réessaie dans quelques minutes."
        in 500..599 -> "Hugging Face ne répond pas (HTTP $code) : réessaie plus tard."
        else -> "Téléchargement refusé (HTTP $code)."
    }

    // ----------------------------------------------------------- lien Hugging Face perso

    /** Téléchargements lancés depuis un lien : fichier → téléchargement. */
    fun customDownloads(): Map<String, Dl> = downloads.filterValues { it.custom }.mapValues { it.value.dl }

    /**
     * Accepte un lien Hugging Face vers un .litertlm ou un .gguf (page « blob » ou lien direct « resolve »).
     * [saveAs] : nom du fichier enregistré (par défaut, celui du lien).
     * @return null si OK, sinon le message d'erreur.
     */
    fun downloadUrl(raw: String, saveAs: String? = null): String? {
        var url = raw.trim()
        if (!url.startsWith("http")) url = "https://$url"
        url = url.substringBefore('?').substringBefore('#')
        if (url.contains("huggingface.co") && url.contains("/blob/")) url = url.replace("/blob/", "/resolve/")
        val name = saveAs ?: Uri.decode(url.substringAfterLast('/'))
        if (!isModelFile(name)) return "Le lien doit pointer vers un fichier .litertlm ou .gguf"
        if (name.contains('/') || name.startsWith(".")) return "Nom de fichier invalide"
        if (downloads[name]?.dl?.active == true) return "Ce fichier est déjà en cours de téléchargement"
        if (freeSpaceBytes() < 300_000_000L) return "Espace insuffisant"
        start(name, url, 100_000_000L, custom = true)
        return null
    }

    fun cancelCustom(file: String) = cancelFile(file)

    /** Oublie les téléchargements perso terminés (réussis ou échoués). Renvoie les échecs : fichier → raison. */
    fun pruneCustom(): List<Pair<String, String>> {
        val failed = mutableListOf<Pair<String, String>>()
        downloads.entries.filter { it.value.custom && !it.value.dl.active }.forEach { (file, e) ->
            if (e.dl.state == ST_FAILED) failed += file to (e.dl.error ?: "erreur inconnue")
            downloads.remove(file)
        }
        return failed
    }

    /** Une version plus récente du fichier d'un modèle du catalogue, gardée à côté de la version compatible. */
    fun latestFileOf(s: Spec): String = s.file.removeSuffix(".litertlm") + "-derniere.litertlm"

    fun downloadLatest(s: Spec): String? = s.latestUrl?.let { downloadUrl(it, latestFileOf(s)) } ?: "Pas d'autre version pour ce modèle"

    // ----------------------------------------------------------- import

    /** Copie un .litertlm ou un .gguf choisi dans le stockage du téléphone vers le dossier de Nox. */
    fun import(uri: Uri, progress: (Int) -> Unit, done: (File?, String?) -> Unit) {
        io.execute {
            try {
                var name = "importe.litertlm"
                var size = -1L
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) name = c.getString(ni) ?: name
                        if (si >= 0) size = c.getLong(si)
                    }
                }
                if (!isModelFile(name)) {
                    main.post { done(null, "Choisis un fichier .litertlm (LiteRT-LM) ou .gguf (llama.cpp)") }
                    return@execute
                }
                if (size > 0 && size > freeSpaceBytes() - 200_000_000L) {
                    main.post { done(null, "Pas assez d'espace libre") }
                    return@execute
                }
                val out = File(dir(), name)
                val tmp = File(dir(), "$name.part")
                ctx.contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "lecture impossible" }
                    tmp.outputStream().use { o ->
                        val buf = ByteArray(1 shl 20)
                        var copied = 0L
                        var lastPct = -1
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            o.write(buf, 0, r)
                            copied += r
                            if (size > 0) {
                                val pct = (copied * 100 / size).toInt()
                                if (pct != lastPct) { lastPct = pct; main.post { progress(pct) } }
                            }
                        }
                    }
                }
                tmp.renameTo(out)
                main.post { done(out, null) }
            } catch (t: Throwable) {
                main.post { done(null, t.message ?: "échec de l'import") }
            }
        }
    }

    fun delete(f: File) = f.delete()

    companion object {
        private const val DUO_MAIN = "qwen3-4b-abliterated"
        private const val DUO_DRAFT = "qwen3-1.7b-abliterated"
        private const val GEMMA_SKILLS = "texte, outils, photos, voix"
        private const val TEXT_ONLY = "texte seul"
        private const val DENSE = "classique : tout le modèle sert à chaque mot"
        fun isModelFile(name: String) = name.endsWith(".litertlm") || name.endsWith(".gguf", ignoreCase = true)

        const val ST_PENDING = 1
        const val ST_RUNNING = 2
        const val ST_PAUSED = 4
        const val ST_DONE = 8
        const val ST_FAILED = 16
        private const val PART = ".part"
        private const val MAX_RETRIES = 8

        private class Entry(val dl: Dl, val custom: Boolean)

        /** Survit à la fermeture de la fenêtre des modèles : un seul téléchargement par fichier. */
        private val downloads = ConcurrentHashMap<String, Entry>()
        private val pool = Executors.newFixedThreadPool(2)

        fun human(bytes: Long): String = when {
            bytes >= 1_000_000_000L -> String.format("%.2f Go", bytes / 1e9)
            bytes >= 1_000_000L -> String.format("%.0f Mo", bytes / 1e6)
            else -> "${bytes / 1000} Ko"
        }
    }
}
