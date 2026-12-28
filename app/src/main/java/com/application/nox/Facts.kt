package com.application.nox

import java.util.Calendar
import java.util.Locale

/**
 * Encyclopédie de poche : le fichier « nox_faits » fabriqué par Freekipedia (faits Wikidata, sans vecteurs).
 * Quatre méthodes, toutes sans Gemma sauf la dernière :
 *  - question de fait (« Quelle est la capitale du Japon ? », « Quand est né Victor Hugo ? ») ;
 *  - question inversée (« De quel pays Lima est-elle la capitale ? ») ;
 *  - classement (« Les 10 villes les plus peuplées de France ») ;
 *  - « Qui est… ? » : description et faits principaux ;
 *  - « Parle-moi de… », synthèse d'un classement, « dis-m'en plus » : la fiche est donnée à Gemma, qui la met en phrases.
 * Il ne répond qu'aux questions dont il trouve le sujet ET le fait demandé ; tout le reste va à Gemma.
 */
object Facts {

    class Subject(val qid: Long, val type: String, val name: String, val description: String?, val fame: Int)

    class Fact(val key: String, val unit: String?, val value: String?, val number: Double?, val year: Int?, val end: Int?,
               val target: Long?, val rank: Int) {
        /** Valeur prête à dire : le texte du fichier, ou le nombre et son unité pour une mesure. */
        val text: String get() = value ?: number?.let { n -> num(n) + (unit?.takeIf { it.isNotEmpty() }?.let { " $it" } ?: "") } ?: ""
    }

    /** Accès au fichier ; [FactsDb] sur le téléphone, un faux magasin dans les tests. */
    interface Store {
        /** Sujets qui portent ce nom plié, les plus connus d'abord. */
        fun named(folded: String): List<Subject>
        fun facts(qid: Long): List<Fact>
        /** Classement des sujets de [types] par la valeur principale de [key] ; [within] : liés à l'un de ces éléments. */
        fun top(types: Collection<String>, key: String, desc: Boolean, n: Int, within: Collection<Long>): List<Pair<Subject, Fact>>
        /** Sujets dont le fait [key] désigne [target]. */
        fun pointing(key: String, target: Long): List<Subject>
    }

    /** [context] non nul : la réponse revient à Gemma avec cette fiche. [more] : la fiche à donner à Gemma si on demande plus de détails. */
    data class Reply(val text: String, val label: String, val context: String? = null, val more: String? = null, val title: String? = null)

    const val LABEL = "encyclopédie de poche"

    @Volatile var store: Store? = null

    /** Pliage identique à Freekipedia (Valeurs.plier) : minuscules, sans accents, œ→oe, ponctuation → espace. */
    fun fold(s: String): String = java.text.Normalizer.normalize(s.lowercase(Locale.FRENCH).replace("œ", "oe").replace("æ", "ae"),
        java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{Nd}]+"), " ").trim()

    private val LEAD = Regex("^(?:(?:hey |ok |dis )?nox )?(?:est ce que tu (?:sais|connais) |est ce que |tu (?:sais|connais) |sais tu |connais tu |" +
        "peux tu (?:me dire |me donner )?|pourrais tu (?:me dire |me donner )?|dis moi |donne moi |j aimerais savoir |je voudrais savoir |je veux savoir |" +
        "rappelle moi |au fait |alors |et )*")
    private val PERSONAL = Regex("\\b(?:je|j|moi|mon|ma|mes|tu|toi|ton|ta|tes|nous|notre|nos|vous|votre|vos)\\b")
    private val IMPERATIVE = Regex("\\b(?:parle|raconte|presente|explique|resume|decris|fais|donne|dis|montre|cite|liste|classe) moi\\b")
    private val ASKING = Regex("\\b(?:quel|quelle|quels|quelles|qui|quand|ou|combien|comment|quoi)\\b")

    fun answer(message: String, now: Calendar = Calendar.getInstance()): Reply? {
        val s = store ?: return null
        val f = LEAD.replace(fold(message.replace('’', '\'')), "").trim()
        if (f.length < 4 || f.length > 160) return null
        about(s, f)?.let { return it }
        if (PERSONAL.containsMatchIn(f.replace(IMPERATIVE, ""))) return null
        val question = message.contains('?') || ASKING.containsMatchIn(f)
        return ranking(s, f) ?: (if (question) inverse(s, f) ?: attribute(s, f, now) ?: who(s, f) else null)
    }

    // ------------------------------------------------------------------ recherche du sujet

    /** Mots qui ne commencent ni ne finissent un nom (les articles peuvent commencer « La Rochelle »). */
    private val EDGE = setOf("de", "du", "des", "d", "a", "au", "aux", "en", "dans", "sur", "pour", "par", "avec", "et", "ou", "est", "sont",
        "etait", "fut", "ont", "quel", "quelle", "quels", "quelles", "qui", "que", "qu", "quoi", "quand", "combien", "comment", "ce", "c",
        "il", "elle", "ils", "elles", "on", "s", "se", "sa", "son", "ses", "leur", "leurs", "y", "t", "ne", "pas", "plus", "moins", "cette", "cet",
        "ces", "ca", "cela", "lui", "tu", "toi", "as", "es", "suis", "ai", "tres", "bien", "aussi", "alors", "donc", "svp", "stp", "merci")
    private val ARTICLES = setOf("le", "la", "les", "l", "un", "une")

    /** Le sujet nommé dans [words] qui possède l'un des faits [keys] : les noms les plus longs d'abord, puis le plus connu. */
    private fun find(s: Store, words: List<String>, keys: List<String>?): Pair<Subject, List<Fact>>? {
        for (len in minOf(words.size, 8) downTo 1) {
            var best: Pair<Subject, List<Fact>>? = null
            for (start in 0..words.size - len) {
                val span = words.subList(start, start + len)
                if (span.first() in EDGE || span.last() in EDGE || span.last() in ARTICLES) continue
                if (len == 1 && span[0].length < 2) continue
                for (sub in s.named(span.joinToString(" "))) {
                    val facts = s.facts(sub.qid)
                    if (keys != null && facts.none { it.key in keys }) continue
                    if (best == null || sub.fame > best.first.fame) best = sub to facts
                    break
                }
            }
            if (best != null) return best
        }
        return null
    }

    /** « Quand fête-t-on les Patrice ? » : le saint du prénom. */
    private fun saintOf(s: Store, words: List<String>): Pair<Subject, List<Fact>>? {
        for (w in words.filter { it.length >= 3 && it !in EDGE && it !in ARTICLES }) {
            val name = w.removeSuffix("s")
            for (prefix in listOf("saint ", "sainte ")) for (sub in s.named(prefix + name)) {
                val facts = s.facts(sub.qid)
                if (sub.type == "saint" && facts.any { it.key == "Fête" }) return sub to facts
            }
        }
        return null
    }

    /** Le sujet dont le nom est exactement [rest] (articles de tête retirés si besoin). */
    private fun exact(s: Store, rest: String): Pair<Subject, List<Fact>>? {
        val best = listOf(rest, rest.replace(Regex("^(?:le|la|les|l|un|une) "), "")).distinct()
            .mapNotNull { s.named(it).firstOrNull() }.maxByOrNull { it.fame } ?: return null
        return best to s.facts(best.qid)
    }

    // ------------------------------------------------------------------ questions de fait

    private class Attr(pattern: String, val keys: List<String>) {
        val rx = Regex("\\b(?:$pattern)\\b")
    }

    private fun a(pattern: String, vararg keys: String) = Attr(pattern, keys.toList())

    /** Dans l'ordre : les formes les plus précises d'abord (« où est né » avant « où est »). */
    private val ATTRS = listOf(
        a("point culminant|plus haut sommet|plus haut point", "Point culminant"),
        a("capitale", "Capitale", "Chef-lieu"),
        a("chef lieu|prefecture", "Chef-lieu"),
        a("nombre d habitants|combien d habitants|combien y a t il d habitants|population|combien de personnes (?:vivent|habitent)|est peuplee? de|peuplee? comment", "Population"),
        a("comment s appellent les habitants|comment on appelle les habitants|nom des habitants|gentile|habitants s appellent", "Gentilé"),
        a("superficie|surface|grand(?:e)? comment|quelle taille fait|etendue", "Superficie"),
        a("profondeur|profonde?|profond est", "Profondeur maximale", "Profondeur moyenne"),
        a("longueur|long(?:ue)? (?:est|fait|mesure)|mesure combien de long|combien de (?:km|kilometres) (?:fait|mesure)", "Longueur"),
        a("altitude|culmine|haut(?:e)? (?:est|fait|mesure)|hauteur|quelle taille|mesure combien|haut comment", "Altitude", "Hauteur"),
        a("monnaie|quelle devise utilise|paie t on avec", "Monnaie"),
        a("devise", "Devise", "Monnaie"),
        a("langues? officielles?|quelles? langues? (?:parle t on|on parle|parlent|parle)|langue parlee|(?:quelle est |c est quoi )?(?:la|leur) langue (?:des|du|de la|de l|de|d)",
            "Langue officielle", "Langues", "Langue"),
        a("hymne", "Hymne"),
        a("indicatif", "Indicatif téléphonique"),
        a("(?:nom de )?domaine internet|extension internet", "Domaine internet"),
        a("code postal", "Code postal"),
        a("code insee", "Code INSEE"),
        a("maire", "Maire"),
        a("premier ministre|chef du gouvernement", "Chef du gouvernement"),
        a("president|chef de l etat|qui (?:dirige|gouverne)|roi|reine|dirigeant|pdg|patron", "Chef de l'État", "Président", "Dirigeant"),
        a("secretaire general", "Secrétaire général"),
        a("pib|produit interieur brut|richesse", "PIB"),
        a("esperance de vie|longevite|vit combien de temps|combien de temps vit|vivent combien de temps|duree de vie", "Longévité", "Espérance de vie"),
        a("idh|indice de developpement", "Indice de développement humain"),
        a("quel continent|sur quel continent|continent", "Continent"),
        a("ou (?:est|etait) (?:il |elle )?nee?|lieu de naissance|nee? ou|ville natale|ou a t il vu le jour|ou a t elle vu le jour", "Lieu de naissance"),
        a("ou (?:est|etait) (?:il |elle )?(?:mort|morte|decedee?)|lieu de (?:sa )?mort|lieu de deces|(?:mort|morte|decedee?) ou", "Lieu de mort"),
        a("quel age|age a|age de", "Naissance"),
        a("quand (?:est|etait) (?:il |elle )?nee?|nee? quand|date de naissance|annee de naissance|nee? en quelle annee|nee? le combien|anniversaire", "Naissance"),
        a("quand (?:est|etait) (?:il |elle )?(?:mort|morte|decedee?)|(?:mort|morte|decedee?) quand|date de (?:sa )?mort|date de deces|(?:mort|morte|decedee?) en quelle annee|annee de (?:sa )?mort", "Mort"),
        a("qui a ecrit|qui l a ecrit|auteur|autrice|ecrit par|ecrivain de", "Auteur", "Scénariste", "Paroles"),
        a("qui a realise|realisateur|realisatrice|realise par|qui a tourne", "Réalisateur"),
        a("qui a peint|peintre|peint par", "Peintre", "Artiste"),
        a("qui a sculpte|sculpteur|sculpte par", "Sculpteur"),
        a("qui a compose|compositeur|compositrice|compose par|qui a fait la musique|musique de", "Compositeur", "Musique"),
        a("qui chante|chanteur|chanteuse|interprete|qui joue (?:la chanson|le morceau)", "Interprète", "Interprété par", "Artiste"),
        a("qui joue dans|acteurs|actrices|casting|distribution", "Acteurs"),
        a("qui a invente|inventeur|inventrice|invente par|qui a decouvert|decouvreur|decouvert par|qui a mis au point", "Inventeur ou découvreur", "Découvreur"),
        a("quand (?:a t elle |a t il |a ete |fut )?(?:decouverte?|inventee?)|date de (?:la )?decouverte|decouverte? en|inventee? en", "Découverte", "Création"),
        a("qui a construit|architecte|construit par|qui a concu|qui a bati", "Architecte"),
        a("qui a fonde|fondateurs?|fondatrice|fondee? par|qui a cree|createur|creatrice|creee? par", "Fondateurs", "Fondateur", "Créateur"),
        a("quand (?:a t il |a t elle |a ete |fut )?(?:fondee?|creee?)|date de (?:fondation|creation)|fondee? en|creee? en|depuis quand existe", "Fondation", "Création"),
        a("quand (?:a t il |a t elle |a ete |fut )?(?:construite?|batie?|inauguree?|ouverte?)|date de construction|construite? en|inauguree? (?:en|quand)|ouverte? en", "Construction", "Inauguration", "Ouverture"),
        a("quand (?:est|a ete) (?:il |elle )?(?:sortie?|parue?|publiee?)|date de (?:sortie|publication|parution)|sortie? (?:en|quand)|parue? (?:en|quand)|publiee? (?:en|quand)", "Sortie", "Publication"),
        a("quand (?:a eu lieu|s est (?:elle |il )?deroulee?|a (?:t elle |t il )?commence|commence t (?:elle|il))|date de debut|debut de", "Début", "Date"),
        a("quand (?:s est (?:elle |il )?terminee?|a (?:t elle |t il )?fini|finit|se termine)|date de fin|fin de", "Fin"),
        a("pere", "Père"),
        a("mere", "Mère"),
        a("enfants?|fils|filles?", "Enfants"),
        a("epoux|epouse|mari|femme de|conjoint|conjointe|marie avec|mariee avec|marie a|mariee a", "Conjoint"),
        a("metier|profession|que fait|que faisait|que fais", "Métier"),
        a("nationalite", "Nationalité"),
        a("oeuvres?|ce qu (?:il|elle) a (?:ecrit|fait)|celebre pour|connue? pour", "Œuvres notables"),
        a("masse atomique", "Masse atomique"),
        a("masse molaire", "Masse molaire"),
        a("masse volumique|densite", "Masse volumique"),
        a("masse|pese|poids|lourde?", "Masse"),
        a("diametre", "Diamètre"),
        a("rayon", "Rayon moyen"),
        a("distance (?:du|au|par rapport au) soleil|loin du soleil", "Distance moyenne au Soleil"),
        a("distance|loin|annees? lumiere", "Distance", "Distance moyenne au Soleil"),
        a("satellites?|lunes", "Satellites"),
        a("periode de rotation|tourne sur (?:elle|lui) meme|duree du jour|journee dure", "Période de rotation"),
        a("periode orbitale|tour du soleil|annee dure|revolution", "Période orbitale"),
        a("gravite|pesanteur", "Gravité de surface"),
        a("temperature de fusion|point de fusion|fond a|temperature fond|fondre|fusion", "Température de fusion"),
        a("temperature d ebullition|point d ebullition|bout a|ebullition", "Température d'ébullition"),
        a("temperature", "Température moyenne"),
        a("numero atomique", "Numéro atomique"),
        a("symbole", "Symbole"),
        a("formule", "Formule"),
        a("electronegativite", "Électronégativité"),
        a("constellation", "Constellation"),
        a("magnitude", "Magnitude apparente"),
        a("type spectral", "Type spectral"),
        a("embouchure|se jette|se jettent", "Embouchure"),
        a("prend sa source|source", "Source"),
        a("affluents?", "Affluents"),
        a("debit", "Débit moyen"),
        a("massif", "Massif"),
        a("ingredients?|recette|de quoi est (?:fait|faite|compose|composee)|fait avec|fait de quoi|composee? de", "Ingrédients", "Fait de", "Composé de"),
        a("quel lait|lait", "Lait"),
        a("cepages?", "Cépages"),
        a("origine|d ou vient|vient d ou|vient de quel pays", "Origine"),
        a("quand (?:fete t on|souhaite t on|est la fete)|fete (?:le|la|les|des)|fete quand|date de la fete|jour de la fete", "Fête", "Date"),
        a("religion", "Religion", "Religions"),
        a("pantheon", "Panthéon"),
        a("dieu de quoi|deesse de quoi|dieu de|deesse de|domaine", "Domaine"),
        a("parti politique|quel parti|parti", "Parti"),
        a("combien de joueurs", "Joueurs minimum", "Joueurs maximum", "Joueurs par équipe"),
        a("locuteurs|combien de personnes parlent|parlee? par combien|combien de gens parlent", "Locuteurs"),
        a("famille de langues|famille", "Famille"),
        a("alphabet|ecriture|s ecrit avec", "Écriture"),
        a("siege|ou est base|ou est basee", "Siège"),
        a("chiffre d affaires", "Chiffre d'affaires"),
        a("salaries|employes|combien de personnes travaillent", "Salariés"),
        a("duree|combien de temps dure|dure combien", "Durée"),
        a("episodes", "Épisodes"),
        a("saisons", "Saisons"),
        a("musee|ou (?:est|se trouve) (?:exposee?|conservee?)|ou voir", "Musée"),
        a("combien de morts|victimes|morts", "Victimes"),
        a("vainqueur|qui a gagne|gagnant|gagnante", "Vainqueur"),
        a("participants|belligerants|qui s est battu|qui s affrontait|qui a combattu", "Participants"),
        a("statut de conservation|menacee?|en danger|en voie de disparition", "Statut de conservation"),
        a("gestation", "Gestation"),
        a("nom scientifique|nom latin", "Nom scientifique"),
        a("stade", "Stade"),
        a("entraineur", "Entraîneur"),
        a("style", "Style"),
        a("mouvement", "Mouvement"),
        a("dans quel pays|quel pays|de quel pays|pays", "Pays"),
        a("ou se trouve|ou est situee?|ou est|dans quelle region|dans quel departement|situee? ou|se trouve ou", "Situé dans", "Pays", "Lieu"),
    )

    private val DATED = setOf("Population", "PIB", "Salariés", "Chiffre d'affaires", "Visiteurs par an", "Étudiants", "Locuteurs",
        "Espérance de vie", "Indice de développement humain", "Fidèles", "Recettes")

    private fun attribute(s: Store, f: String, now: Calendar): Reply? {
        for (attr in ATTRS) {
            val m = attr.rx.find(f) ?: continue
            val words = f.removeRange(m.range).split(' ').filter { it.isNotEmpty() }
            val (sub, facts) = find(s, words, attr.keys)
                ?: if ("Fête" in attr.keys) saintOf(s, words) ?: continue else continue
            val key = attr.keys.first { k -> facts.any { it.key == k } }
            val text = if (attr.rx.pattern.contains("quel age")) age(sub, facts, now, full = true) ?: say(sub, facts, key, now) else say(sub, facts, key, now)
            return Reply(text, LABEL, more = sheet(sub, facts), title = sub.name)
        }
        return null
    }

    private fun values(facts: List<Fact>, key: String, max: Int = 6): List<Fact> = facts.filter { it.key == key }.sortedBy { it.rank }.take(max)

    private fun list(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> items.dropLast(1).joinToString(", ") + " et " + items.last()
    }

    private fun shown(f: Fact): String = when {
        f.unit == "millions de km" && f.number != null && f.number < 1 -> "${num(f.number * 1_000_000)} km"
        f.key in DATED && f.year != null -> "${f.text} (${f.year})"
        f.key == "Fonction" || f.key == "Fonction en France" -> f.text + when {
            f.year != null && f.end != null -> " (${f.year}–${f.end})"
            f.year != null -> " (depuis ${f.year})"
            else -> ""
        }
        else -> f.text
    }

    private fun feminine(facts: List<Fact>) = facts.any { it.key == "Sexe" && it.text.startsWith("fémin") }
    private fun male(facts: List<Fact>) = facts.any { it.key == "Sexe" && it.text.startsWith("mascul") }

    /** « le 26 février 1802 », « en 1802 », « au XVe siècle ». */
    private fun onDate(v: String): String = when {
        Regex("^\\d{1,2}(?:er)? \\p{L}+ -?\\d+").containsMatchIn(v) -> "le $v"
        v.contains("siècle") || v.contains("millénaire") -> "au $v"
        v.startsWith("années") -> "dans les $v"
        Regex("^\\p{L}+ -?\\d+").matches(v) -> "en $v"
        else -> "en $v"
    }

    private fun say(sub: Subject, facts: List<Fact>, key: String, now: Calendar): String {
        val n = sub.name
        val e = if (feminine(facts)) "e" else ""
        val first = values(facts, key, 1).firstOrNull()
        val place = { k: String -> values(facts, k, 1).firstOrNull()?.let { " à ${it.text}" } ?: "" }
        return when (key) {
            "Naissance" -> "$n est né$e ${onDate(first!!.text)}${place("Lieu de naissance")}." +
                (if (facts.none { it.key == "Mort" }) age(sub, facts, now)?.let { " $it" } ?: "" else "")
            "Mort" -> "$n est mort$e ${onDate(first!!.text)}${place("Lieu de mort")}" +
                (years(values(facts, "Naissance", 1).firstOrNull()?.text, first.text)?.let { ", à $it ans" } ?: "") + "."
            "Lieu de naissance" -> "$n est né$e à ${first!!.text}" + (values(facts, "Naissance", 1).firstOrNull()?.let { " ${onDate(it.text)}" } ?: "") + "."
            "Lieu de mort" -> "$n est mort$e à ${first!!.text}" + (values(facts, "Mort", 1).firstOrNull()?.let { " ${onDate(it.text)}" } ?: "") + "."
            "Population" -> "$n compte ${first!!.text}" + (first.year?.let { " ($it)" } ?: "") + "."
            "Distance moyenne au Soleil" -> {
                val around = values(facts, "Orbite autour de", 1).firstOrNull()?.text
                if (around != null && around != "Soleil") "$n — distance moyenne à $around : ${shown(first!!)}." else "$n — distance moyenne au Soleil : ${shown(first!!)}."
            }
            "Joueurs minimum", "Joueurs maximum" -> {
                val lo = values(facts, "Joueurs minimum", 1).firstOrNull()?.number?.toInt()
                val hi = values(facts, "Joueurs maximum", 1).firstOrNull()?.number?.toInt()
                "$n se joue " + when {
                    lo != null && hi != null && lo != hi -> "de $lo à $hi joueurs."
                    else -> "à ${lo ?: hi} joueur${if ((lo ?: hi ?: 0) > 1) "s" else ""}."
                }
            }
            else -> {
                val vs = values(facts, key)
                val label = key.replaceFirstChar { it.lowercase(Locale.FRENCH) }
                "$n — $label : ${list(vs.map { shown(it) })}."
            }
        }
    }

    private val MONTHS = listOf("janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre")

    private fun parseDay(v: String?): Calendar? {
        val m = Regex("^(\\d{1,2})(?:er)? (\\p{L}+) (\\d{3,4})$").find(v ?: return null) ?: return null
        val month = MONTHS.indexOf(m.groupValues[2])
        if (month < 0) return null
        return Calendar.getInstance().apply { clear(); set(m.groupValues[3].toInt(), month, m.groupValues[1].toInt()) }
    }

    /** Années pleines entre deux dates « 26 février 1802 ». */
    private fun years(from: String?, to: String?): Int? {
        val a = parseDay(from) ?: return null
        val b = parseDay(to) ?: return null
        return yearsBetween(a, b)
    }

    private fun yearsBetween(a: Calendar, b: Calendar): Int {
        var y = b.get(Calendar.YEAR) - a.get(Calendar.YEAR)
        if (b.get(Calendar.MONTH) < a.get(Calendar.MONTH) ||
            (b.get(Calendar.MONTH) == a.get(Calendar.MONTH) && b.get(Calendar.DAY_OF_MONTH) < a.get(Calendar.DAY_OF_MONTH))) y--
        return y
    }

    /** « Il a 49 ans. » pour une personne vivante née à une date connue ; [full] : « Emmanuel Macron a 49 ans (né le …). » */
    private fun age(sub: Subject, facts: List<Fact>, now: Calendar, full: Boolean = false): String? {
        if (facts.any { it.key == "Mort" }) return null
        val day = values(facts, "Naissance", 1).firstOrNull()?.text
        val born = parseDay(day) ?: return null
        val years = yearsBetween(born, now)
        if (full) return "${sub.name} a $years ans (né${if (feminine(facts)) "e" else ""} le $day)."
        val pronoun = when { feminine(facts) -> "Elle"; male(facts) -> "Il"; else -> sub.name }
        return "$pronoun a $years ans."
    }

    // ------------------------------------------------------------------ questions inversées

    private const val PLACE_WORD = "(?:pays|etat|region|departement|ile|province)"

    private fun inverse(s: Store, f: String): Reply? {
        val m = Regex("^de quel(?:le)? $PLACE_WORD (.+?) est (?:elle |il )?(?:la )?capitale$").find(f)
            ?: Regex("^(.+?) est (?:la )?capitale (?:de quel(?:le)? |du quel )$PLACE_WORD$").find(f)
            ?: Regex("^quel(?:le)? $PLACE_WORD a (?:pour|comme) capitale (.+)$").find(f)
            ?: return null
        val (city, _) = exact(s, m.groupValues[1]) ?: find(s, m.groupValues[1].split(' '), null) ?: return null
        val owners = s.pointing("Capitale", city.qid)
        if (owners.isEmpty()) return null
        val names = owners.sortedByDescending { it.fame }.take(3).map { it.name }
        return Reply("${city.name} est la capitale de : ${list(names)}.", LABEL, title = city.name)
    }

    // ------------------------------------------------------------------ classements

    /** [not] : descriptions à écarter du classement (une supernova n'est pas une étoile ordinaire). */
    private class Noun(pattern: String, val types: List<String>, val size: String, val plural: String, not: String? = null) {
        val rx = Regex("\\b(?:$pattern)\\b")
        val skip = not?.let { Regex("\\b(?:$it)\\b") }
    }

    private val NOUNS = listOf(
        Noun("villes?|agglomerations?|metropoles?", listOf("ville", "capitale"), "Population", "villes"),
        Noun("communes?", listOf("commune"), "Population", "communes"),
        Noun("capitales?", listOf("capitale"), "Population", "capitales"),
        Noun("pays|nations?|etats?", listOf("pays"), "Superficie", "pays"),
        Noun("departements?", listOf("departement"), "Superficie", "départements"),
        Noun("regions?", listOf("region"), "Superficie", "régions"),
        Noun("montagnes?|sommets?|monts?|pics?", listOf("sommet"), "Altitude", "sommets"),
        Noun("volcans?", listOf("volcan"), "Altitude", "volcans"),
        Noun("fleuves?|rivieres?|cours d eau", listOf("cours_eau"), "Longueur", "fleuves et rivières"),
        Noun("lacs?", listOf("lac"), "Superficie", "lacs"),
        Noun("iles?", listOf("ile"), "Superficie", "îles"),
        Noun("deserts?", listOf("desert"), "Superficie", "déserts"),
        Noun("mers?|oceans?", listOf("mer"), "Superficie", "mers et océans"),
        Noun("planetes?", listOf("systeme_solaire"), "Rayon moyen", "planètes", not = "etoile|naine"),
        Noun("lunes?|satellites?", listOf("lune"), "Rayon moyen", "lunes", not = "kepler"),
        Noun("etoiles?", listOf("etoile"), "Magnitude apparente", "étoiles", not = "supernova|nova|amas"),
        Noun("galaxies?", listOf("galaxie"), "Distance", "galaxies"),
        Noun("batiments?|monuments?|tours?|gratte ciel|immeubles?", listOf("monument"), "Hauteur", "monuments"),
        Noun("langues?", listOf("langue"), "Locuteurs", "langues"),
        Noun("entreprises?|societes?", listOf("entreprise"), "Chiffre d'affaires", "entreprises"),
        Noun("films?", listOf("film"), "Recettes", "films"),
        Noun("animaux|animal|especes?", listOf("espece"), "Masse", "espèces"),
        Noun("elements?", listOf("element"), "Masse atomique", "éléments"),
        Noun("musees?", listOf("monument", "patrimoine"), "Visiteurs par an", "musées"),
        Noun("universites?|ecoles?", listOf("ecole"), "Étudiants", "établissements"),
    )

    /** [small] : l'adjectif demande les plus petites valeurs (« petit », « proche »…). */
    private class Adj(pattern: String, val key: String?, val desc: Boolean, val small: Boolean = !desc) {
        val rx = Regex("^(?:$pattern)$")
    }

    /** key nul : la grandeur « naturelle » du nom (taille d'un pays, altitude d'un sommet, longueur d'un fleuve…). */
    private val ADJS = listOf(
        Adj("peuplee?s?|habitee?s?|nombreux|nombreuses?", "Population", true),
        Adj("grande?s?|vastes?|etendue?s?|gros|grosses?", null, true),
        Adj("petite?s?", null, false),
        Adj("hautes?|haut|elevee?s?", "*hauteur", true),
        Adj("basse?s?|bas", "*hauteur", false),
        Adj("longs?|longues?", "Longueur", true),
        Adj("courte?s?", "Longueur", false),
        Adj("profonde?s?|profonds", "Profondeur maximale", true),
        Adj("lourde?s?|massive?s?", "Masse", true),
        Adj("legere?s?|legers", "Masse", false),
        Adj("proches?", "Distance", false),
        Adj("eloignee?s?|lointaine?s?|lointains?", "Distance", true),
        Adj("brillante?s?|lumineuse?s?|lumineux", "Magnitude apparente", false, small = false),
        Adj("parlee?s?|repandue?s?", "Locuteurs", true),
        Adj("riches?", "PIB", true),
        Adj("chaude?s?", "Température moyenne", true),
        Adj("froide?s?", "Température moyenne", false),
        Adj("visitee?s?|frequentee?s?", "Visiteurs par an", true),
        Adj("rentables?", "Recettes", true),
    )

    private val COUNT = mapOf("deux" to 2, "trois" to 3, "quatre" to 4, "cinq" to 5, "six" to 6, "sept" to 7, "huit" to 8, "neuf" to 9,
        "dix" to 10, "quinze" to 15, "vingt" to 20, "trente" to 30, "cinquante" to 50, "cent" to 100)
    private val CONTINENTS = mapOf("afrique" to listOf(15L), "asie" to listOf(48L), "europe" to listOf(46L),
        "amerique du nord" to listOf(49L), "amerique du sud" to listOf(18L), "oceanie" to listOf(55643L, 538L))
    private val WORLD = Regex("^(?:le |la |l )?(?:monde|terre|planete|univers|systeme solaire)$")
    private val GEO = setOf("pays", "region", "departement", "commune", "ville", "capitale", "ile", "massif", "territoire", "mer")
    private val SYNTHESIS = Regex("\\b(?:synthese|resume|resumer|presente|presenter|compare|comparer|explique|analyse|raconte|parle|decris|commente)\\b")

    private fun ranking(s: Store, f: String): Reply? {
        if (f.length > 120) return null
        val sup = Regex("\\b(?:les|le|la|l)(?: (?:\\d{1,3}|${COUNT.keys.joinToString("|")}))? (plus|moins) (\\p{L}+)\\b").find(f) ?: return null
        val adj = ADJS.firstOrNull { it.rx.matches(sup.groupValues[2]) } ?: return null
        // Lieu : ce qui suit « de / du / d' / en / au / aux / dans » en fin de phrase
        val place = Regex("\\b(?:de|du|des|d|en|au|aux|dans|sur) ").findAll(f).firstOrNull { p ->
            val rest = f.substring(p.range.last + 1)
            Regex("^[\\p{L} ]+$").matches(rest) && !Regex("\\b(?:plus|moins)\\b").containsMatchIn(rest)
        }
        val head = if (place != null) f.substring(0, place.range.first) else f
        val noun = NOUNS.mapNotNull { nn -> nn.rx.find(head)?.let { nn to it.range.first } }.minByOrNull { it.second }?.first ?: return null
        val placeText = place?.let { f.substring(it.range.last + 1).trim() }
        val plural = Regex("\\bles\\b|\\b(?:\\d+|${COUNT.keys.joinToString("|")}) |\\btop\\b|\\bclassement\\b").containsMatchIn(f)
        val n = (Regex("\\b(\\d{1,3})\\b").find(f)?.groupValues?.get(1)?.toIntOrNull()
            ?: COUNT.entries.firstOrNull { Regex("\\b${it.key}\\b").containsMatchIn(f) }?.value
            ?: if (plural) 10 else 1).coerceIn(1, 100)
        val key = when (adj.key) {
            null -> noun.size
            "*hauteur" -> if (noun.size == "Altitude") "Altitude" else "Hauteur"
            else -> adj.key
        }
        val less = sup.groupValues[1] == "moins"
        val desc = if (less) !adj.desc else adj.desc
        var types = noun.types
        var within: List<Long> = emptyList()
        var placeName: String? = null
        if (placeText != null && !WORLD.matches(placeText)) {
            val bare = placeText.replace(Regex("^(?:la|le|l|les) "), "")
            val continent = CONTINENTS[bare]
            if (continent != null) { within = continent; placeName = bare.replaceFirstChar { it.uppercase() } }
            else {
                val where = s.named(bare).firstOrNull { it.type in GEO } ?: return null
                placeName = where.name
                when {
                    where.qid == FRANCE && noun.types.contains("ville") -> types = listOf("commune")
                    where.qid == FRANCE && noun.types.all { it in FRENCH_ONLY } -> {}
                    else -> within = listOf(where.qid)
                }
            }
        }
        val rows = s.top(types, key, desc, n + if (noun.skip != null) 8 else 0, within)
            .filter { (sub, _) -> noun.skip?.containsMatchIn(fold(sub.description ?: "")) != true }.take(n)
        if (rows.isEmpty()) return null
        val what = "${noun.plural} par ${key.replaceFirstChar { it.lowercase(Locale.FRENCH) }}" +
            (if (adj.small != less) ", du plus petit au plus grand" else "") + (placeName?.let { " ($it)" } ?: "")
        val lines = rows.mapIndexed { i, (sub, fact) -> "${i + 1}. ${sub.name} — ${shown(fact)}" }
        if (SYNTHESIS.containsMatchIn(f)) {
            val ctx = "[Classement tiré de l'encyclopédie de poche (Wikidata) : $what. Réponds à la demande en t'appuyant sur ces données, " +
                "en phrases naturelles ; n'invente aucun chiffre absent de la liste.]\n" +
                rows.mapIndexed { i, (sub, fact) -> "${i + 1}. ${sub.name}${sub.description?.let { " ($it)" } ?: ""} — ${shown(fact)}" }.joinToString("\n")
            return Reply("", LABEL, context = ctx, title = "Classement : $what")
        }
        val text = if (rows.size == 1) "${rows[0].first.name} — ${shown(rows[0].second)} (classement des $what)." else "Classement des $what :\n" + lines.joinToString("\n")
        return Reply(text, LABEL, more = "[Classement tiré de l'encyclopédie de poche (Wikidata) : $what.]\n" + lines.joinToString("\n"))
    }

    // ------------------------------------------------------------------ « Qui est… ? » et fiches pour Gemma

    private val SKIP = setOf("Sexe", "Code INSEE", "Code postal", "Catalogue", "Numéro CAS", "Code ISO 639-1", "Code ISO 639-3", "Code ISO",
        "Domaine internet", "Indicatif téléphonique", "Nom scientifique", "Numéro")

    private fun who(s: Store, f: String): Reply? {
        val m = Regex("^(?:qui (?:est|etait|sont|etaient|fut) |c est qui |qui c est |qui est ce que c est )(.+)$").find(f)
            ?: Regex("^(.+) c est qui$").find(f) ?: return null
        val rest = m.groupValues[1]
        if (rest.length < 3 || rest in EDGE || rest in ARTICLES || Regex("^(?:un|une|des|la|le|l) ?$").matches(rest)) return null
        val (sub, facts) = exact(s, rest) ?: return null
        val shownFacts = facts.filter { it.key !in SKIP }.groupBy { it.key }.entries.take(6)
        if (sub.description == null && shownFacts.isEmpty()) return null
        val head = sub.name + (sub.description?.let { " : $it" } ?: "") + "."
        val lines = shownFacts.map { (k, vs) -> "• $k : ${list(vs.sortedBy { it.rank }.take(3).map { shown(it) })}" }
        return Reply((listOf(head) + lines).joinToString("\n"), LABEL, more = sheet(sub, facts), title = sub.name)
    }

    private fun about(s: Store, f: String): Reply? {
        val m = Regex("^(?:parle moi|parle nous|raconte moi|presente moi|presente|que sais tu|qu est ce que tu sais|tu sais quoi|dis moi tout|" +
            "explique moi|fais moi une synthese|fais une synthese|une synthese|resume moi|decris moi|des infos|donne moi des infos|infos|fiche)" +
            " (?:de |du |des |d |sur |a propos de |a propos d |au sujet de |au sujet d )?(.+)$").find(f) ?: return null
        val rest = m.groupValues[1]
        if (Regex("^(?:un|une|des|quelque|quelques) ").containsMatchIn(rest)) return null
        if (NOUNS.any { it.rx.containsMatchIn(rest) } && Regex("\\b(?:plus|moins)\\b").containsMatchIn(rest)) return null
        val (sub, facts) = exact(s, rest) ?: return null
        return Reply("", LABEL, context = sheet(sub, facts), title = sub.name)
    }

    /** Fiche complète d'un sujet, pour Gemma. */
    fun sheet(sub: Subject, facts: List<Fact>): String {
        val lines = facts.filter { it.key !in SKIP }.groupBy { it.key }.entries.take(30)
            .map { (k, vs) -> "• $k : ${list(vs.sortedBy { it.rank }.take(6).map { shown(it) })}" }
        return "[Fiche de l'encyclopédie de poche (Wikidata) sur ${sub.name}. Réponds à la demande en t'appuyant sur ces faits, en phrases " +
            "naturelles ; n'invente aucun chiffre ni aucune date absents de la fiche.]\n" +
            sub.name + (sub.description?.let { " : $it" } ?: "") + "\n" + lines.joinToString("\n")
    }

    private const val FRANCE = 142L
    private val FRENCH_ONLY = setOf("commune", "departement", "region")

    /** Nombre à la française, comme Freekipedia : 1 234 567 ; 12,5 ; 6,42 × 10²³. */
    fun num(x: Double): String {
        val a = Math.abs(x)
        if (a != 0.0 && (a >= 1e15 || a < 1e-3)) {
            var e = Math.floor(Math.log10(a)).toInt()
            var m = x / Math.pow(10.0, e.toDouble())
            if (Math.abs(m) >= 9.995) { m /= 10; e++ }
            val sup = "⁰¹²³⁴⁵⁶⁷⁸⁹"
            val exp = e.toString().map { c -> if (c == '-') '⁻' else sup[c - '0'] }.joinToString("")
            return decimal(m, 2) + " × 10" + exp
        }
        return decimal(x, when { a >= 100 -> 0; a >= 10 -> 1; a >= 1 -> 2; else -> 3 })
    }

    private fun decimal(x: Double, decimals: Int): String {
        var s = String.format(Locale.ROOT, "%.${decimals}f", x)
        if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
        val neg = s.startsWith("-")
        if (neg) s = s.substring(1)
        val point = s.indexOf('.')
        val whole = if (point >= 0) s.substring(0, point) else s
        val sb = StringBuilder()
        for (i in whole.indices) { if (i > 0 && (whole.length - i) % 3 == 0) sb.append(' '); sb.append(whole[i]) }
        if (point >= 0) sb.append(',').append(s.substring(point + 1))
        val r = (if (neg) "-" else "") + sb
        return if (r == "-0") "0" else r
    }
}
