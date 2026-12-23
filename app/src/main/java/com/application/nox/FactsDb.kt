package com.application.nox

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Lecture du fichier « nox_faits » (format 1, voir FORMAT_NOX.md de Freekipedia), installé dans les fichiers de Nox.
 * Base ouverte en lecture seule ; les requêtes passent par les index du fichier (noms, faits par sujet, classements).
 */
class FactsDb private constructor(private val db: SQLiteDatabase) : Facts.Store {

    val meta: Map<String, String>
    private val domains = HashMap<Int, String>()
    private val domainIds = HashMap<String, Int>()
    private val keys = HashMap<Int, Pair<String, String?>>()
    private val keyIds = HashMap<String, MutableList<Int>>()

    init {
        val m = HashMap<String, String>()
        db.rawQuery("SELECT cle, valeur FROM meta", null).use { c -> while (c.moveToNext()) m[c.getString(0)] = c.getString(1) ?: "" }
        meta = m
        db.rawQuery("SELECT id, cle FROM domaines", null).use { c ->
            while (c.moveToNext()) { domains[c.getInt(0)] = c.getString(1); domainIds[c.getString(1)] = c.getInt(0) }
        }
        db.rawQuery("SELECT id, cle, unite FROM cles", null).use { c ->
            while (c.moveToNext()) {
                keys[c.getInt(0)] = c.getString(1) to (if (c.isNull(2)) null else c.getString(2))
                keyIds.getOrPut(c.getString(1)) { ArrayList() } += c.getInt(0)
            }
        }
    }

    val subjects: Int get() = meta["nb_sujets"]?.toIntOrNull() ?: count("sujets")
    val facts: Int get() = meta["nb_faits"]?.toIntOrNull() ?: count("faits")
    val date: String get() = meta["date"] ?: ""

    private fun count(table: String) = db.rawQuery("SELECT COUNT(*) FROM $table", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun subjectOf(c: android.database.Cursor, at: Int) = Facts.Subject(c.getLong(at), domains[c.getInt(at + 1)] ?: "",
        c.getString(at + 2), if (c.isNull(at + 3)) null else c.getString(at + 3), c.getInt(at + 4))

    private fun factOf(c: android.database.Cursor, at: Int): Facts.Fact {
        val (key, unit) = keys[c.getInt(at)] ?: ("?" to null)
        return Facts.Fact(key, unit, if (c.isNull(at + 1)) null else c.getString(at + 1), if (c.isNull(at + 2)) null else c.getDouble(at + 2),
            if (c.isNull(at + 3)) null else c.getInt(at + 3), if (c.isNull(at + 4)) null else c.getInt(at + 4),
            if (c.isNull(at + 5)) null else c.getLong(at + 5), c.getInt(at + 6))
    }

    override fun named(folded: String): List<Facts.Subject> =
        db.rawQuery("SELECT s.qid, s.type, s.nom, s.description, s.notoriete FROM noms n JOIN sujets s ON s.qid = n.qid " +
            "WHERE n.nom = ? ORDER BY s.notoriete DESC LIMIT 12", arrayOf(folded)).use { c ->
            val out = ArrayList<Facts.Subject>()
            while (c.moveToNext()) out += subjectOf(c, 0)
            out
        }

    override fun facts(qid: Long): List<Facts.Fact> =
        db.rawQuery("SELECT cle, valeur, nombre, annee, fin, cible, rang FROM faits WHERE qid = ? ORDER BY rowid", arrayOf(qid.toString())).use { c ->
            val out = ArrayList<Facts.Fact>()
            while (c.moveToNext()) out += factOf(c, 0)
            out
        }

    override fun top(types: Collection<String>, key: String, desc: Boolean, n: Int, within: Collection<Long>): List<Pair<Facts.Subject, Facts.Fact>> {
        val ids = keyIds[key] ?: return emptyList()
        val typeIds = types.mapNotNull { domainIds[it] }
        if (typeIds.isEmpty()) return emptyList()
        val where = StringBuilder("f.cle IN (${ids.joinToString(",")}) AND f.nombre IS NOT NULL AND f.rang = 0")
            .append(" AND EXISTS (SELECT 1 FROM types t WHERE t.qid = f.qid AND t.type IN (${typeIds.joinToString(",")}))")
        if (within.isNotEmpty()) where.append(" AND f.qid IN (SELECT qid FROM faits WHERE cible IN (${within.joinToString(",")}))")
        return db.rawQuery("SELECT s.qid, s.type, s.nom, s.description, s.notoriete, f.cle, f.valeur, f.nombre, f.annee, f.fin, f.cible, f.rang " +
            "FROM faits f JOIN sujets s ON s.qid = f.qid WHERE $where ORDER BY f.nombre ${if (desc) "DESC" else "ASC"} LIMIT ${n * 2}", null).use { c ->
            val out = ArrayList<Pair<Facts.Subject, Facts.Fact>>()
            val seen = HashSet<Long>()
            while (c.moveToNext() && out.size < n) {
                val s = subjectOf(c, 0)
                if (seen.add(s.qid)) out += s to factOf(c, 5)
            }
            out
        }
    }

    override fun pointing(key: String, target: Long): List<Facts.Subject> {
        val ids = keyIds[key] ?: return emptyList()
        return db.rawQuery("SELECT DISTINCT s.qid, s.type, s.nom, s.description, s.notoriete FROM faits f JOIN sujets s ON s.qid = f.qid " +
            "WHERE f.cible = ? AND f.cle IN (${ids.joinToString(",")}) ORDER BY s.notoriete DESC LIMIT 6", arrayOf(target.toString())).use { c ->
            val out = ArrayList<Facts.Subject>()
            while (c.moveToNext()) out += subjectOf(c, 0)
            out
        }
    }

    fun close() = db.close()

    companion object {
        const val TYPE = "nox_faits"
        const val FORMAT = "1"
        private const val FILE = "encyclopedie.db"

        @Volatile var current: FactsDb? = null
            private set

        private fun file(ctx: Context) = File(ctx.filesDir, FILE)

        private fun open(f: File) = FactsDb(SQLiteDatabase.openDatabase(f.path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS))

        /** Ouvre l'encyclopédie installée, s'il y en a une (au démarrage de Nox). */
        fun load(ctx: Context) {
            val f = file(ctx)
            if (!f.exists()) return
            try {
                val db = open(f)
                current = db
                Facts.store = db
                NoxLog.i("FAITS", "Encyclopédie de poche ouverte : ${db.subjects} sujets, ${db.facts} faits (${db.date})")
            } catch (t: Throwable) {
                NoxLog.e("FAITS", "Encyclopédie de poche illisible", t)
            }
        }

        /** Null si [f] est un fichier « nox_faits » que Nox sait lire ; sinon la raison. */
        fun check(f: File): String? = try {
            SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { d ->
                val m = HashMap<String, String>()
                d.rawQuery("SELECT cle, valeur FROM meta", null).use { c -> while (c.moveToNext()) m[c.getString(0)] = c.getString(1) ?: "" }
                when {
                    m["type"] != TYPE -> "ce n'est pas une encyclopédie de poche"
                    m["format"] != FORMAT -> "format ${m["format"]} : mets Nox à jour"
                    else -> null
                }
            }
        } catch (t: Throwable) { t.message ?: "fichier illisible" }

        /** Vrai si [f] est une encyclopédie de poche (et non une bibliothèque de fiches). */
        fun isFacts(f: File): Boolean = try {
            SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY).use { d ->
                d.rawQuery("SELECT valeur FROM meta WHERE cle = 'type'", null).use { c -> c.moveToFirst() && c.getString(0) == TYPE }
            }
        } catch (_: Throwable) { false }

        /** Remplace l'encyclopédie installée par [tmp] (déplacé, pas copié). */
        fun install(ctx: Context, tmp: File): FactsDb {
            check(tmp)?.let { error(it) }
            val dest = file(ctx)
            synchronized(this) {
                Facts.store = null
                current?.close()
                current = null
                for (suffix in listOf("", "-journal", "-wal", "-shm")) File(dest.path + suffix).delete()
                if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
                val db = open(dest)
                current = db
                Facts.store = db
                NoxLog.p("FAITS", "Encyclopédie de poche installée : ${db.subjects} sujets, ${db.facts} faits (${db.date}, ${dest.length() / 1_000_000} Mo)")
                return db
            }
        }

        fun remove(ctx: Context) {
            synchronized(this) {
                Facts.store = null
                current?.close()
                current = null
                file(ctx).delete()
            }
            NoxLog.i("FAITS", "Encyclopédie de poche retirée")
        }

        fun size(ctx: Context): Long = file(ctx).length()
    }
}
