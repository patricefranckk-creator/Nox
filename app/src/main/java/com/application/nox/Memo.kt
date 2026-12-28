package com.application.nox

import java.io.File

/**
 * Mémoire des réponses : une question de connaissance déjà posée reçoit aussitôt la réponse que Gemma
 * avait donnée. Jamais pour ce qui change (heure, météo, actualité, prix…) ni pour ce qui te concerne.
 * Les réponses orales (courtes) et écrites sont gardées à part. Fichier texte : clé, date, réponse.
 */
class Memo(private val file: File?, private val max: Int = MAX) {

    data class Entry(val answer: String, val at: Long)

    private val map = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > max
    }
    private var loaded = false

    @Synchronized fun get(message: String, oral: Boolean, now: Long = System.currentTimeMillis()): Entry? {
        val k = key(message, oral) ?: return null
        load()
        val e = map[k] ?: return null
        if (now - e.at > TTL_MS) { map.remove(k); save(); return null }
        return e
    }

    @Synchronized fun put(message: String, oral: Boolean, answer: String, now: Long = System.currentTimeMillis()) {
        val k = key(message, oral) ?: return
        val a = answer.trim()
        if (a.length < MIN_ANSWER || a.length > MAX_ANSWER) return
        load()
        map[k] = Entry(a, now)
        save()
    }

    @Synchronized fun forget(message: String, oral: Boolean) {
        val k = key(message, oral) ?: return
        load()
        if (map.remove(k) != null) save()
    }

    @Synchronized fun clear() { map.clear(); loaded = true; save() }

    @Synchronized fun size(): Int { load(); return map.size }

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        if (!f.exists()) return
        try {
            f.forEachLine { line ->
                val p = line.split('\t', limit = 3)
                val at = p.getOrNull(1)?.toLongOrNull()
                if (p.size == 3 && at != null) map[p[0]] = Entry(unescape(p[2]), at)
            }
        } catch (_: Throwable) { map.clear() }
    }

    private fun save() {
        val f = file ?: return
        try {
            val tmp = File(f.path + ".tmp")
            tmp.bufferedWriter().use { w -> for ((k, e) in map) w.append(k).append('\t').append(e.at.toString()).append('\t').append(escape(e.answer)).append('\n') }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Throwable) {}
    }

    companion object {
        const val MAX = 300
        const val TTL_MS = 180L * 24 * 3600 * 1000
        private const val MIN_ANSWER = 20
        private const val MAX_ANSWER = 6000

        private val LEAD = Regex("^(?:(?:ok|dis|hey|he|eh) )?(?:nox )?(?:(?:est ce que )?(?:tu peux|peux tu|pourrais tu|tu pourrais|tu sais|sais tu) )?" +
            "(?:(?:dis|explique|raconte)(?: moi)? |m'expliquer |me dire |s'il te plait |stp )*")
        private val QUESTION = Regex("^(?:qu'est ce que?|qu'est ce qu'|c'est quoi|qu'est que|que signifie|que veut dire|qui (?:est|etait|a|sont|etaient)|" +
            "pourquoi|comment (?:fonctionne|marche|se forme|se fait|fait on|on fait|s'appelle|appelle t on)|a quoi sert|a quoi servent|" +
            "quelle est la difference|quelle difference|quel est le role|definis|definition|explique|en quoi consiste|d'ou vient|ou se trouve|" +
            "combien (?:de|d')|quel|quelle|quels|quelles|la difference)\\b")
        private val ASKING = Regex("\\b(?:explique|expliquer|dis|dire|raconte)\\b")
        /** Ce qui doit changer à chaque fois (une blague, un poème…). */
        private val CREATIVE = Regex("\\b(?:blague|blagues|histoire|histoires|poeme|poemes|chanson|devinette|devinettes|conte|anecdote|citation|idee|idees|" +
            "exemple|exemples|hasard|aleatoire|invente|imagine|ecris|redige|resume|traduis)\\b")
        /** Ce qui concerne l'utilisateur ou Nox : jamais en mémoire. */
        private val PERSONAL = Regex("\\b(?:je|j'|me|m'|moi|mon|ma|mes|nous|notre|nos|tu|t'|te|toi|ton|ta|tes|vous|votre|vos)\\b")
        /** Ce qui change avec le temps ou le lieu. */
        private val CHANGING = Regex("\\b(?:aujourd'hui|demain|hier|maintenant|actuel|actuelle|actuellement|en ce moment|cette (?:semaine|annee|nuit|saison)|" +
            "ce (?:soir|matin|week end|mois)|dernier|derniere|derniers|dernieres|recent|recente|recemment|actualite|actualites|news|nouvelles|meteo|" +
            "temps qu'il|temperature|pleuvoir|pluie|prix|cout|coute|tarif|cours|bourse|score|resultat|resultats|match|heure|date|jour|age|ans|" +
            "ici|pres|proche|autour|ouvert|ouverte|horaires|trafic|bouchon|election|elections|president|ministre|population|habitants)\\b")

        /** Clé de la question, ou null si elle ne doit pas être gardée. */
        fun key(message: String, oral: Boolean): String? {
            var f = Text.fold(message.replace('’', '\'')).replace('-', ' ')
                .replace(Regex("[?!.…;:,«»\"]+"), " ").replace(Regex("\\s+"), " ").trim()
            val lead = LEAD.find(f)?.value.orEmpty()
            f = f.substring(lead.length).trim()
            // « explique-moi la photosynthèse », « dis-moi la capitale du Pérou » : la demande vaut question
            val asked = ASKING.containsMatchIn(lead) || QUESTION.containsMatchIn(f)
            if (f.length < 10 || f.length > 160) return null
            if (!asked || CREATIVE.containsMatchIn(f) || PERSONAL.containsMatchIn(f) || CHANGING.containsMatchIn(f)) return null
            return (if (oral) "o|" else "e|") + f
        }

        private val REASK = Regex("^(?:(?:nox )?(?:re ?demande|redemande lui|redemande le|demande a gemma|demande lui|demande a nouveau|repose la question|" +
            "pose lui la question|reponds a nouveau|refais la reponse|nouvelle reponse|reflechis(?: a nouveau| encore)?|sans la memoire)(?: a gemma)?(?: stp| s'il te plait)?)$")

        /** « Redemande » : la réponse de la mémoire ne convient pas, Gemma doit répondre à nouveau. */
        fun isReask(message: String): Boolean =
            REASK.matches(Text.fold(message.replace('’', '\'')).replace('-', ' ').replace(Regex("[?!.…,]+"), " ").replace(Regex("\\s+"), " ").trim())

        private fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

        private fun unescape(s: String): String {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); else -> sb.append(s[i + 1]) }
                    i += 2
                } else { sb.append(c); i++ }
            }
            return sb.toString()
        }
    }
}
