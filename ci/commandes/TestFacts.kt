package com.application.nox

import java.util.Calendar

/** Encyclopédie de poche sur un petit jeu de faits en mémoire (mêmes formes que le fichier nox_faits). */
fun testFacts(): Int {
    class Mem : Facts.Store {
        val subjects = HashMap<Long, Facts.Subject>()
        val types = HashMap<Long, MutableSet<String>>()
        val names = HashMap<String, MutableList<Long>>()
        val facts = HashMap<Long, MutableList<Facts.Fact>>()

        fun add(qid: Long, type: String, name: String, description: String, fame: Int, vararg alias: String) {
            subjects[qid] = Facts.Subject(qid, type, name, description, fame)
            types.getOrPut(qid) { HashSet() } += type
            for (n in listOf(name) + alias) names.getOrPut(Facts.fold(n)) { ArrayList() } += qid
        }

        fun fact(qid: Long, key: String, value: String? = null, number: Double? = null, unit: String? = null, year: Int? = null,
                 target: Long? = null, rank: Int = 0) {
            facts.getOrPut(qid) { ArrayList() } += Facts.Fact(key, unit, value, number, year, null, target, rank)
        }

        override fun named(folded: String) = names[folded].orEmpty().map { subjects[it]!! }.sortedByDescending { it.fame }
        override fun facts(qid: Long) = facts[qid].orEmpty()
        override fun top(types: Collection<String>, key: String, desc: Boolean, n: Int, within: Collection<Long>) =
            facts.entries.filter { (q, _) -> this.types[q].orEmpty().any { it in types } && (within.isEmpty() || facts[q].orEmpty().any { it.target in within }) }
                .mapNotNull { (q, fs) -> fs.firstOrNull { it.key == key && it.rank == 0 && it.number != null }?.let { subjects[q]!! to it } }
                .sortedBy { if (desc) -it.second.number!! else it.second.number!! }.take(n)
        override fun pointing(key: String, target: Long) =
            facts.entries.filter { (_, fs) -> fs.any { it.key == key && it.target == target } }.map { subjects[it.key]!! }
    }

    val m = Mem()
    m.add(142, "pays", "France", "pays d'Europe de l'Ouest", 430)
    m.add(17, "pays", "Japon", "pays d'Asie de l'Est", 420)
    m.add(419, "pays", "Pérou", "pays d'Amérique du Sud", 300)
    m.add(1490, "capitale", "Tokyo", "capitale du Japon", 300)
    m.add(2868, "capitale", "Lima", "capitale du Pérou", 200)
    m.add(90, "ville", "Paris", "capitale de la France", 370); m.types[90L]!! += "commune"
    m.add(23482, "commune", "Marseille", "commune des Bouches-du-Rhône", 200)
    m.add(456, "commune", "Lyon", "commune du Rhône", 190)
    m.add(535, "personne_france", "Victor Hugo", "écrivain français", 250)
    m.add(3044, "personne_france", "Emmanuel Macron", "homme d'État français", 200, "Macron")
    m.add(180736, "livre", "Les Misérables", "roman de Victor Hugo", 120)
    m.add(583, "sommet", "mont Blanc", "plus haut sommet des Alpes", 150)
    m.add(1471, "cours_eau", "Seine", "fleuve français", 130)
    m.add(1469, "cours_eau", "Loire", "fleuve français", 110)
    m.add(34221, "divinite", "Zeus", "roi des dieux de la mythologie grecque", 120)
    m.fact(17, "Capitale", "Tokyo", target = 1490)
    m.fact(419, "Capitale", "Lima", target = 2868)
    m.fact(142, "Capitale", "Paris", target = 90)
    m.fact(142, "Population", number = 68_000_000.0, unit = "habitants", year = 2025)
    m.fact(142, "Point culminant", "mont Blanc", target = 583)
    m.fact(90, "Population", number = 2_089_752.0, unit = "habitants", year = 2025)
    m.fact(23482, "Population", number = 891_244.0, unit = "habitants", year = 2025)
    m.fact(456, "Population", number = 518_921.0, unit = "habitants", year = 2025)
    m.fact(535, "Sexe", "masculin")
    m.fact(535, "Naissance", "26 février 1802", 1802.1, year = 1802)
    m.fact(535, "Lieu de naissance", "Besançon")
    m.fact(535, "Mort", "22 mai 1885", 1885.3, year = 1885)
    m.fact(535, "Lieu de mort", "Paris", target = 90)
    m.fact(535, "Œuvres notables", "Les Misérables", target = 180736)
    m.fact(3044, "Sexe", "masculin")
    m.fact(3044, "Naissance", "21 décembre 1977", 1977.9, year = 1977)
    m.fact(180736, "Auteur", "Victor Hugo", target = 535)
    m.fact(583, "Altitude", number = 4805.59, unit = "m")
    m.fact(583, "Pays", "France", target = 142)
    m.fact(1471, "Longueur", number = 777.0, unit = "km")
    m.fact(1471, "Pays", "France", target = 142)
    m.fact(1471, "Embouchure", "Manche")
    m.fact(1469, "Longueur", number = 1006.0, unit = "km")
    m.fact(1469, "Pays", "France", target = 142)
    m.fact(34221, "Père", "Cronos")
    Facts.store = m

    var bad = 0
    val now = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 23) }
    fun ask(q: String, want: String?, gemma: Boolean = false) {
        val r = Facts.answer(q, now)
        val got = when { r == null -> null; r.context != null -> "[Gemma] " + r.context; else -> r.text }
        val ok = when {
            want == null -> r == null
            r == null -> false
            gemma -> r.context != null && Text.fold(r.context).contains(Text.fold(want))
            else -> r.context == null && Text.fold(r.text).contains(Text.fold(want))
        }
        if (!ok) bad++
        println("${if (ok) "✓" else "✗"} encyclopédie · %-58s → %s".format(q, got?.lines()?.take(3)?.joinToString(" / ") ?: "Gemma"))
    }
    ask("Quelle est la capitale du Japon ?", "Tokyo")
    ask("Combien d'habitants à Marseille ?", "891 244 habitants (2025)")
    ask("Quand est né Victor Hugo ?", "né le 26 février 1802 à Besançon")
    ask("Où est mort Victor Hugo ?", "mort à Paris le 22 mai 1885")
    ask("Quand est mort Victor Hugo ?", "à 83 ans")
    ask("Quel âge a Emmanuel Macron ?", "Emmanuel Macron a 49 ans (né le 21 décembre 1977)")
    ask("Qui a écrit Les Misérables ?", "Victor Hugo")
    ask("Quelle est l'altitude du mont Blanc ?", "4 806 m")
    ask("Quelle est la longueur de la Loire ?", "1 006 km")
    ask("Où se jette la Seine ?", "Manche")
    ask("Quel est le point culminant de la France ?", "mont Blanc")
    ask("De quel pays Lima est-elle la capitale ?", "Pérou")
    ask("Qui est Zeus ?", "roi des dieux")
    ask("Les 3 villes les plus peuplées de France", "1. Paris — 2 089 752 habitants (2025)")
    ask("Quel est le plus long fleuve de France ?", "Loire — 1 006 km")
    ask("Fais-moi une synthèse des villes les plus peuplées de France", "Marseille", gemma = true)
    ask("Parle-moi de Victor Hugo", "Besançon", gemma = true)
    ask("Quelle est la capitale de mon cœur ?", null)
    ask("Quel est mon prénom ?", null)
    ask("Comment vas-tu ?", null)
    ask("Écris-moi un poème sur la mer", null)
    ask("Quelle est la capitale de l'Atlantide ?", null)
    ask("Paris", null)
    return bad
}
