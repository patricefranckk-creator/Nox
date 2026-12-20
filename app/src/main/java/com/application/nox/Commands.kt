package com.application.nox

import org.json.JSONObject

/**
 * Commandes courantes reconnues sans le modèle : minuteur, alarme, rappel, lampe, volume, sonnerie,
 * ne pas déranger, luminosité, rotation, boutons système (retour, accueil, capture…), état du téléphone,
 * ouvrir une appli ou une page des réglages, listes, calcul, musique, SMS et appel (préparés, jamais
 * envoyés seuls : l'utilisateur valide dans l'appli), agenda (lire, préparer un rendez-vous), itinéraire.
 * Exécution immédiate et fiable par les mêmes outils que Gemma ; tout ce qui est ambigu ou en plusieurs étapes (« ouvre WhatsApp et écris à… »)
 * reste pour le modèle.
 */
object Commands {

    data class Call(val skill: String, val args: JSONObject, val label: String)

    // ------------------------------------------------------------------ nombres et durées

    private val WORDS = mapOf(
        "un" to 1, "une" to 1, "deux" to 2, "trois" to 3, "quatre" to 4, "cinq" to 5, "six" to 6, "sept" to 7,
        "huit" to 8, "neuf" to 9, "dix" to 10, "onze" to 11, "douze" to 12, "treize" to 13, "quatorze" to 14,
        "quinze" to 15, "seize" to 16, "vingt" to 20, "vingt-cinq" to 25, "trente" to 30, "quarante" to 40,
        "quarante-cinq" to 45, "cinquante" to 50, "soixante" to 60, "quatre-vingt-dix" to 90,
    )
    private const val NUM = "(\\d+(?:[.,]\\d+)?|vingt-cinq|quarante-cinq|quatre-vingt-dix|un|une|deux|trois|quatre|cinq|six|sept|huit|neuf|dix|onze|douze|treize|quatorze|quinze|seize|vingt|trente|quarante|cinquante|soixante)"
    private const val UNIT = "(heures?|h|minutes?|mins?|mn|secondes?|secs?|s)"
    private val DURATION = Regex("$NUM\\s*$UNIT(?![a-z])(?:\\s*(?:et\\s*)?$NUM\\s*$UNIT?(?![a-z]))?(?:\\s*et\\s+demie?)?|(?:une\\s+)?demi[- ]heure|(?:un\\s+)?quart\\s+d'heure|trois\\s+quarts?\\s+d'heure")

    private fun num(s: String): Double? = s.replace(',', '.').toDoubleOrNull() ?: WORDS[s]?.toDouble()

    private fun unitSeconds(u: String?): Int = when {
        u == null -> 60
        u.startsWith("h") -> 3600
        u.startsWith("m") -> 60
        else -> 1
    }

    /** « 1 h 30 », « 5 minutes », « 2 minutes et 30 secondes », « une demi-heure »… → secondes. */
    fun seconds(text: String): Int? {
        val m = DURATION.find(text) ?: return null
        val s = m.value
        when {
            s.contains("demi") && !s.contains("et demi") -> return 1800
            s.startsWith("trois") && s.contains("quart") -> return 2700
            s.contains("quart") -> return 900
        }
        val (n1, u1, n2, u2) = m.destructured
        val first = num(n1) ?: return null
        val s1 = unitSeconds(u1)
        var total = first * s1
        if (n2.isNotEmpty()) {
            val second = num(n2) ?: 0.0
            total += second * if (u2.isNotEmpty()) unitSeconds(u2) else (s1 / 60).coerceAtLeast(1)
        }
        if (s.contains("et demi")) total += s1 / 2.0
        return total.toInt().takeIf { it in 1..86_400 }
    }

    private val CLOCK = Regex("\\b(\\d{1,2})\\s*(?:h|heures?|:)\\s*(\\d{2})?\\b|\\b(midi|minuit)\\b")

    private fun clockOf(text: String): Pair<Int, Int>? {
        val m = CLOCK.find(text) ?: return null
        return when (m.groupValues[3]) {
            "midi" -> 12 to 0
            "minuit" -> 0 to 0
            else -> {
                val h = m.groupValues[1].toIntOrNull() ?: return null
                val min = m.groupValues[2].toIntOrNull() ?: 0
                if (h in 0..23 && min in 0..59) h to min else null
            }
        }
    }

    // ------------------------------------------------------------------ reconnaissance

    private val POLITE = Regex("^(?:(?:hey |ok |dis )?nox[ ,]+)?(?:est-ce que tu peux |est-ce que tu pourrais |tu peux |tu pourrais |peux-tu |pourrais-tu |je veux que tu |j'aimerais que tu |s'il te plait,? )?")
    private val TAIL = Regex("[ ,]*(?:s'il te plait|stp|merci)?[ .!?…]*$")
    private val MULTI = Regex("\\b(?:et|puis|ensuite|apres|avant|pour lui|pour elle|a qui|a quelqu'un)\\b")

    /** Commande directe reconnue, ou null pour laisser le modèle répondre. */
    private val CHAIN = Regex("\\s*(?:,\\s*)?\\b(?:et puis|et ensuite|et aussi|puis|ensuite|et)\\b\\s*", RegexOption.IGNORE_CASE)

    /**
     * Plusieurs commandes dans une phrase (« mets un minuteur de 5 minutes et allume la lampe ») :
     * la liste n'est rendue que si CHAQUE morceau est une commande directe, sinon null.
     */
    fun matchAll(message: String): List<Call>? {
        val parts = message.trim().split(CHAIN).map { it.trim().trim(',', '.', ' ') }.filter { it.isNotEmpty() }
        if (parts.size < 2 || parts.size > 4) return null
        val calls = parts.map { match(it) ?: return null }
        return calls
    }

    fun match(message: String): Call? {
        val original = message.trim()
        val f0 = Text.fold(original).replace('’', '\'').replace(Regex("\\s+"), " ")
        val pre = POLITE.find(f0)?.value?.length ?: 0
        val f = TAIL.replace(f0.substring(pre), "").trim()
        if (f.isEmpty() || f.length > 200) return null
        // Texte d'origine (accents, majuscules) aligné sur la version normalisée
        val orig = original.replace('’', '\'').replace(Regex("\\s+"), " ").let { o ->
            if (o.length == f0.length) o.substring(pre, (pre + f.length).coerceAtMost(o.length)) else f
        }
        fun keep(range: IntRange) = orig.substring(range.first, (range.last + 1).coerceAtMost(orig.length)).trim()

        sms(f, ::keep)?.let { return it }
        call(f, ::keep)?.let { return it }
        agendaRead(f)?.let { return it }
        agendaAdd(f, ::keep)?.let { return it }
        route(f, ::keep)?.let { return it }
        if (f.length > 120) return null
        timer(f)?.let { return it }
        alarm(f)?.let { return it }
        reminder(f, ::keep)?.let { return it }
        buttons(f)?.let { return it }
        lamp(f)?.let { return it }
        volume(f)?.let { return it }
        settingsToggle(f)?.let { return it }
        battery(f)?.let { return it }
        lists(f, ::keep)?.let { return it }
        calc(f)?.let { return it }
        music(f, ::keep)?.let { return it }
        open(f, ::keep)?.let { return it }
        return null
    }

    private fun timer(f: String): Call? {
        if (!Regex("\\b(?:minuteur|timer|chrono|compte a rebours)\\b").containsMatchIn(f)) return null
        if (Regex("\\b(?:annule|arrete|stoppe|supprime|combien|reste)\\b").containsMatchIn(f)) return null
        val s = seconds(f) ?: return null
        return Call("horloge", JSONObject().put("action", "minuteur").put("secondes", s), "minuteur")
    }

    private fun alarm(f: String): Call? {
        if (!Regex("\\b(?:alarme|reveil|reveille[- ]moi|reveiller)\\b").containsMatchIn(f)) return null
        if (Regex("\\b(?:annule|supprime|desactive|enleve)\\b").containsMatchIn(f)) return null
        val (h, m) = clockOf(f) ?: return null
        val hour = if (Regex("\\b(?:du soir|de l'apres-midi|cet apres-midi|ce soir)\\b").containsMatchIn(f) && h in 1..11) h + 12 else h
        return Call("horloge", JSONObject().put("action", "alarme").put("heure", hour).put("minute", m), "alarme")
    }

    private val REMIND = Regex("^(?:rappelle[- ]moi|fais[- ]moi penser|pense a me rappeler)\\b\\s*(.*)$")

    private fun reminder(f: String, keep: (IntRange) -> String): Call? {
        val m = REMIND.find(f) ?: return null
        val rest = m.groups[1] ?: return null
        val body = rest.value
        val off = rest.range.first
        val inM = Regex("\\bdans\\s+(?:$DURATION)").find(body)
        val atM = Regex("\\b(?:a|vers|pour)\\s+(?:\\d{1,2}\\s*(?:h|heures?|:)\\s*(?:\\d{2})?|midi|minuit)\\b").find(body)
        if (Regex("\\b(?:demain|apres-demain|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche|semaine|mois|le \\d{1,2}\\b)").containsMatchIn(body)) return null
        val whenM = inM ?: atM ?: return null
        // Le texte du rappel = ce qui reste une fois l'échéance retirée
        val what = (keep(off until off + whenM.range.first) + " " + keep(off + whenM.range.last + 1 until off + body.length))
            .trim().replace(Regex("^(?:de |d'|qu'|que |a |pour )", RegexOption.IGNORE_CASE), "").trim().trimEnd('.', ',')
        if (what.length < 2) return null
        val args = JSONObject().put("texte", what)
        if (inM != null) {
            val s = seconds(inM.value) ?: return null
            args.put("dans_minutes", ((s + 59) / 60).coerceAtLeast(1))
        } else {
            val (h, min) = clockOf(atM!!.value) ?: return null
            val hour = if (Regex("\\b(?:du soir|ce soir|de l'apres-midi)\\b").containsMatchIn(f) && h in 1..11) h + 12 else h
            args.put("heure", hour).put("minute", min)
        }
        return Call("rappel", args, "rappel")
    }

    private fun tel(action: String, value: Int? = null): Call =
        Call("telephone", JSONObject().put("action", action).also { if (value != null) it.put("valeur", value) }, action.replace('_', ' '))

    /** Boutons et gestes du système (accessibilité), modes du téléphone. */
    private fun buttons(f: String): Call? {
        val a = when {
            Regex("^(?:fais |appuie sur )?(?:le bouton )?retour(?: en arriere)?$|^reviens en arriere$|^page precedente$").matches(f) -> "retour"
            Regex("^(?:va |retourne |reviens |ramene-moi )?(?:a |sur |vers )?(?:l'ecran d'|l')?accueil$|^ecran d'accueil$").matches(f) -> "accueil"
            Regex("\\b(?:applis|applications|apps) recentes\\b|\\bmultitache\\b").containsMatchIn(f) -> "recents"
            Regex("^(?:ouvre|affiche|montre|descends|baisse|deroule)(?:-moi)? (?:le volet des |le volet de |les )notifications$|^volet des notifications$").matches(f) -> "notifications"
            Regex("\\b(?:reglages|parametres) rapides\\b").containsMatchIn(f) -> "reglages_rapides"
            Regex("\\bcapture d'ecran\\b|\\bscreenshot\\b|^(?:fais|prends) une capture$").containsMatchIn(f) -> "capture"
            Regex("^(?:verrouille|bloque) (?:l'ecran|le telephone|le portable)$|^mets (?:le telephone |l'ecran )?en veille$").matches(f) -> "verrouiller"
            Regex("\\becran (?:partage|scinde|divise)\\b").containsMatchIn(f) -> "ecran_partage"
            Regex("\\bmenu (?:d')?alimentation\\b|^(?:eteins|eteindre|redemarre|redemarrer) (?:le telephone|le portable|le smartphone)$").containsMatchIn(f) -> "alimentation"
            Regex("^(?:monte|augmente|hausse) (?:le |un peu le )?(?:son|volume)(?: un peu)?$|^(?:parle )?plus fort$").matches(f) -> "volume_plus"
            Regex("^(?:baisse|diminue) (?:le |un peu le )?(?:son|volume)(?: un peu)?$|^(?:parle )?moins fort$").matches(f) -> "volume_moins"
            Regex("^(?:mets |passe )?(?:le telephone |le portable )?(?:en mode |en |mode )silencieux$").matches(f) -> "silencieux"
            Regex("^(?:mets |passe )?(?:le telephone |le portable )?(?:en mode |en |mode )vibreur$").matches(f) -> "vibreur"
            Regex("^(?:remets|reactive|active) la sonnerie$|^mode (?:normal|sonnerie)$|^(?:enleve|desactive|coupe|retire) (?:le )?(?:mode )?(?:silencieux|vibreur)$").matches(f) -> "sonnerie"
            Regex("^(?:(?:active|mets|allume|lance) (?:le )?(?:mode )?)?ne pas deranger$").matches(f) -> "ne_pas_deranger_on"
            Regex("^(?:desactive|enleve|coupe|arrete|eteins|retire) (?:le )?(?:mode )?ne pas deranger$").matches(f) -> "ne_pas_deranger_off"
            Regex("^(?:active|autorise|debloque|allume|remets) la rotation(?: automatique| auto)?(?: de l'ecran)?$|^rotation auto(?:matique)?$").matches(f) -> "rotation_on"
            Regex("^(?:desactive|bloque|verrouille|coupe|arrete) la rotation(?: automatique| auto)?(?: de l'ecran)?$").matches(f) -> "rotation_off"
            else -> null
        }
        if (a != null) return tel(a)
        if (Regex("\\bluminosite\\b").containsMatchIn(f) && Regex("^(?:mets|met|regle|monte|augmente|baisse|diminue|passe)?\\s*(?:la )?luminosite\\b").containsMatchIn(f)) {
            val v = when {
                Regex("\\b(?:au max|au maximum|a fond|a 100)\\b").containsMatchIn(f) -> 100
                Regex("\\b(?:au minimum|au plus bas|au mini)\\b").containsMatchIn(f) -> 5
                else -> Regex("\\bluminosite\\b\\D{0,12}(\\d{1,3})").find(f)?.groupValues?.get(1)?.toIntOrNull()
                    ?: when {
                        Regex("^(?:monte|augmente)").containsMatchIn(f) -> 80
                        Regex("^(?:baisse|diminue)").containsMatchIn(f) -> 25
                        else -> null
                    }
            } ?: return null
            return tel("luminosite", v.coerceIn(0, 100))
        }
        return null
    }

    /**
     * « Active le wifi », « coupe le bluetooth », « mets le mode avion » : Android ne laisse plus une appli
     * basculer ces interrupteurs ; Nox ouvre le bon réglage et le dit.
     */
    private fun settingsToggle(f: String): Call? {
        val m = Regex("^(?:active|activer|desactive|desactiver|allume|allumer|eteins|eteindre|coupe|couper|mets|enleve|lance|arrete)\\s+(?:le |la |les |l')?" +
            "(wi-?fi|bluetooth|donnees mobiles|donnees|4g|5g|mode avion|nfc|localisation|gps|point d'acces|partage de connexion|hotspot|" +
            "economie d'energie|economiseur de batterie|economie de batterie)$").find(f) ?: return null
        return Call("ouvrir", JSONObject().put("cible", m.groupValues[1]).put("basculer", true), "réglage")
    }

    private fun lamp(f: String): Call? {
        val m = Regex("^(allume|allumer|active|activer|mets|mettre|eteins|eteint|eteindre|coupe|couper|desactive|desactiver|arrete|arreter)\\b.*\\b(?:lampe|torche|flash)\\b").find(f) ?: return null
        val on = m.groupValues[1] in setOf("allume", "allumer", "active", "activer", "mets", "mettre")
        return Call("telephone", JSONObject().put("action", if (on) "lampe_allumer" else "lampe_eteindre"), "lampe")
    }

    private fun volume(f: String): Call? {
        if (!Regex("^(?:(?:mets|met|regle|monte|baisse|passe|coupe)\\s+)?(?:le |du )?(?:volume|son)\\b").containsMatchIn(f) || Regex("\\b(?:sonnerie|alarme|notification)\\b").containsMatchIn(f)) return null
        val v = when {
            Regex("\\b(?:au max|au maximum|a fond|a 100)\\b").containsMatchIn(f) -> 100
            Regex("\\b(?:coupe le son|mets le son a zero|volume a zero|silence|mute)\\b").containsMatchIn(f) -> 0
            else -> Regex("\\b(?:volume|son)\\b\\D{0,12}(\\d{1,3})\\s*(?:%|pour ?cent)?").find(f)?.groupValues?.get(1)?.toIntOrNull()
        } ?: return null
        return Call("telephone", JSONObject().put("action", "volume").put("valeur", v.coerceIn(0, 100)), "volume")
    }

    private fun battery(f: String): Call? {
        if (!Regex("^(?:(?:quel est |c'est quoi |donne[- ]moi )?(?:le )?niveau de (?:la )?batterie|combien (?:de|il me reste de|reste-t-il de) batterie|(?:ma |la )?batterie|il me reste combien de batterie|etat du telephone)$").matches(f)) return null
        return Call("telephone", JSONObject().put("action", "etat"), "état")
    }

    private val LIST_NAME = "(?:la |ma |sur la |sur ma |dans la |dans ma )?liste(?: (?:de |des |d'|du ))?([\\w' -]{2,30})?"

    private val OTHER_APPS = Regex("\\b(?:whatsapp|telegram|messenger|signal|instagram|snapchat|mail|e-mail|email|courriel|gmail)\\b")

    /** « Envoie un SMS à Paul pour lui dire que j'arrive en retard » : le SMS est préparé, l'utilisateur l'envoie. */
    private fun sms(f: String, keep: (IntRange) -> String): Call? {
        if (OTHER_APPS.containsMatchIn(f)) return null
        val m = Regex("^(?:envoie|envoyer|ecris|ecrire|fais|faire)(?:-lui)?\\s+(?:un |une )?(?:sms|texto|message|petit message|mot)\\s+a\\s+(.+?)" +
            "(?:\\s+(?:pour lui dire|pour lui ecrire|pour lui annoncer|pour lui demander|pour dire|disant|qui dit)\\s+(.+)|\\s*:\\s*(.+))?$").find(f) ?: return null
        val who = keep(m.groups[1]!!.range)
        if (who.split(' ').size > 4 || MULTI.containsMatchIn(Text.fold(who))) return null
        val body = (m.groups[2] ?: m.groups[3])?.let { keep(it.range) }.orEmpty()
            .replace(Regex("^(?:que |qu')", RegexOption.IGNORE_CASE), "").trim()
            .let { b -> if (b.isEmpty()) b else b.replaceFirstChar { it.uppercase() } }
        val args = JSONObject().put("mode", "sms").put("destinataire", who)
        if (body.isNotEmpty()) args.put("message", body)
        return Call("contacter", args, "SMS")
    }

    /** « Appelle maman » : le numéro est composé, l'utilisateur appuie sur appeler. */
    private fun call(f: String, keep: (IntRange) -> String): Call? {
        val m = Regex("^(?:appelle|appeler|telephone a|passe un coup de fil a|compose le numero de|fais le numero de)\\s+(.+)$").find(f) ?: return null
        val who = m.groups[1]!!
        if (OTHER_APPS.containsMatchIn(who.value) || MULTI.containsMatchIn(who.value) || who.value.split(' ').size > 4) return null
        if (Regex("\\b(?:demain|plus tard|ce soir|dans|a \\d|vers)\\b").containsMatchIn(who.value)) return null
        return Call("contacter", JSONObject().put("mode", "appel").put("destinataire", keep(who.range)), "appel")
    }

    private val WEEKDAYS = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
    private val MONTHS = listOf("janvier", "fevrier", "mars", "avril", "mai", "juin", "juillet", "aout", "septembre", "octobre", "novembre", "decembre")

    /** « Quels sont mes rendez-vous de demain ? », « qu'est-ce que j'ai de prévu aujourd'hui ? » */
    private fun agendaRead(f: String): Call? {
        val m = Regex("^(?:quels sont |c'est quoi |qu'est-ce que j'ai comme |lis(?:-moi)? |donne(?:-moi)? |montre(?:-moi)? |dis-moi )?(?:mes |les )?" +
            "(?:rendez-vous|rdv|evenements)(?: (?:de |d'|pour |du )?(aujourd'hui|demain|cette semaine|la semaine|la journee))?$").find(f)
            ?: Regex("^(?:qu'est-ce que j'ai|qu'ai-je|j'ai quoi|quel est mon programme)(?: de prevu| au programme| dans mon agenda)? (?:pour )?(aujourd'hui|demain|cette semaine)$").find(f)
            ?: return null
        val days = when (m.groupValues[1]) { "demain" -> 2; "cette semaine", "la semaine" -> 7; else -> 1 }
        return Call("agenda", JSONObject().put("action", "lire").put("jours", days), "agenda")
    }

    /** « Ajoute un rendez-vous chez le dentiste demain à 14 h » : l'agenda s'ouvre, prêt à valider. */
    private fun agendaAdd(f: String, keep: (IntRange) -> String): Call? {
        val m = Regex("^(?:ajoute|rajoute|mets|note|cree|programme|enregistre|inscris|prends)(?:-moi)?\\s+(?:un |une )?(rendez-vous|rdv|evenement)\\b\\s*(.*)$").find(f) ?: return null
        val body = m.groups[2]?.value.orEmpty()
        val date = dateOf(body)
        val clock = if (Regex("\\b\\d{1,2}\\s*(?:h|heures?|:)|\\b(?:midi|minuit)\\b").containsMatchIn(body)) clockOf(body) else null
        if (date == null && clock == null) return null
        val day = date ?: java.util.Calendar.getInstance()
        val args = JSONObject().put("action", "ajouter")
            .put("date", String.format(java.util.Locale.ROOT, "%04d-%02d-%02d", day.get(java.util.Calendar.YEAR), day.get(java.util.Calendar.MONTH) + 1, day.get(java.util.Calendar.DAY_OF_MONTH)))
        clock?.let { (h, min) ->
            val hour = if (Regex("\\b(?:du soir|ce soir|de l'apres-midi)\\b").containsMatchIn(body) && h in 1..11) h + 12 else h
            args.put("heure", String.format(java.util.Locale.ROOT, "%02d:%02d", hour, min))
        }
        val rest = m.groups[2]?.let { keep(it.range) }.orEmpty()
            .replace(Regex("\\s*(?:dans|sur) (?:mon |l'|le )?(?:agenda|calendrier)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*(?:aujourd'hui|apr[eè]s-demain|demain|(?:ce |cette )?(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)(?: prochain)?" +
                "|le \\d{1,2}(?:er)?(?: (?:janvier|f[ée]vrier|mars|avril|mai|juin|juillet|ao[uû]t|septembre|octobre|novembre|d[ée]cembre))?)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*(?:[aà] |vers |pour )?(?:\\d{1,2}\\s*(?:h|heures?|:)\\s*(?:\\d{2})?|midi|minuit)(?:\\s*(?:du soir|du matin|de l'apr[eè]s-midi))?", RegexOption.IGNORE_CASE), "")
            .trim(' ', ',', '.')
        val kind = if (m.groupValues[1] == "evenement") "Événement" else "Rendez-vous"
        return Call("agenda", args.put("titre", if (rest.isEmpty()) kind else "$kind $rest"), "agenda")
    }

    /** « demain », « après-demain », « lundi », « le 14 mars » → jour visé (le prochain s'il est passé). */
    private fun dateOf(body: String): java.util.Calendar? {
        val c = java.util.Calendar.getInstance()
        when {
            Regex("\\bapres-demain\\b").containsMatchIn(body) -> { c.add(java.util.Calendar.DAY_OF_MONTH, 2); return c }
            Regex("\\bdemain\\b").containsMatchIn(body) -> { c.add(java.util.Calendar.DAY_OF_MONTH, 1); return c }
            Regex("\\baujourd'hui\\b").containsMatchIn(body) -> return c
        }
        Regex("\\b(${WEEKDAYS.joinToString("|")})\\b").find(body)?.let { w ->
            val target = (WEEKDAYS.indexOf(w.groupValues[1]) + 1) % 7 + 1
            var add = (target - c.get(java.util.Calendar.DAY_OF_WEEK) + 7) % 7
            if (add == 0) add = 7
            c.add(java.util.Calendar.DAY_OF_MONTH, add)
            return c
        }
        Regex("\\ble (\\d{1,2})(?:er)?(?: (${MONTHS.joinToString("|")}))?\\b").find(body)?.let { d ->
            val day = d.groupValues[1].toInt().takeIf { it in 1..31 } ?: return null
            val month = MONTHS.indexOf(d.groupValues[2])
            val today = java.util.Calendar.getInstance()
            if (month >= 0) c.set(java.util.Calendar.MONTH, month)
            c.set(java.util.Calendar.DAY_OF_MONTH, minOf(day, c.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)))
            if (c.before(today) && c.get(java.util.Calendar.DAY_OF_YEAR) != today.get(java.util.Calendar.DAY_OF_YEAR)) {
                c.add(if (month >= 0) java.util.Calendar.YEAR else java.util.Calendar.MONTH, 1)
            }
            return c
        }
        return null
    }

    private val MODES = mapOf("en voiture" to "voiture", "a pied" to "pied", "en velo" to "velo", "a velo" to "velo")

    /** « Comment aller à la gare de Pau en voiture ? », « emmène-moi chez Paul » : la navigation s'ouvre. */
    private fun route(f: String, keep: (IntRange) -> String): Call? {
        val modeRx = "(?:\\s+(en voiture|a pied|en velo|a velo|en transports?(?: en commun)?|en bus|en train|en metro|en tram))?"
        val m = Regex("^(?:comment (?:aller|me rendre|on va|je vais|est-ce que je vais)|(?:montre|donne|indique)[- ]moi (?:la route|le chemin)(?: pour aller)?)\\s+" +
            "(?:a la |a l'|aux |au |a |chez |vers |jusqu'a |jusqu'au )(.+?)$modeRx$").find(f)
            ?: Regex("^(?:(?:emmene|guide|conduis|amene)[- ]moi|itineraire(?: pour aller)?|(?:lance |mets |demarre )?(?:le gps|la navigation|le guidage)(?: vers| pour| jusqu'a)?)\\s+" +
                "(?:a la |a l'|aux |au |a |chez |vers |pour |jusqu'a |jusqu'au )?(.+?)$modeRx$").find(f)
            ?: return null
        val dest = m.groups[1]!!
        if (dest.value.split(' ').size > 8 || MULTI.containsMatchIn(dest.value.replace(Regex("\\bet\\b"), ""))) return null
        val how = m.groupValues[2]
        val mode = MODES[how] ?: if (how.isEmpty()) "voiture" else "transports"
        return Call("itineraire", JSONObject().put("destination", keep(dest.range)).put("mode", mode), "itinéraire")
    }

    private fun lists(f: String, keep: (IntRange) -> String): Call? {
        Regex("^(?:note|ajoute|rajoute|mets|ecris|inscris)\\s+(?:a|sur|dans)\\s+$LIST_NAME\\s*:\\s*(.+)$").find(f)?.let { m ->
            val list = m.groups[1]?.value?.trim().orEmpty().ifEmpty { "courses" }
            return Call("notes", JSONObject().put("action", "ajouter").put("liste", list).put("texte", items(keep(m.groups[2]!!.range))), "liste")
        }
        Regex("^(?:ajoute|ajouter|rajoute|rajouter|mets|mettre|note|noter)\\s+(.+?)\\s+(?:a|sur|dans)\\s+$LIST_NAME$").find(f)?.let { m ->
            val item = m.groups[1]!!.range
            val list = m.groups[2]?.value?.trim().orEmpty().ifEmpty { "courses" }
            return Call("notes", JSONObject().put("action", "ajouter").put("liste", list).put("texte", items(keep(item))), "liste")
        }
        Regex("^(?:retire|retirer|enleve|enlever|supprime|supprimer|efface|effacer|barre|barrer)\\s+(.+?)\\s+(?:de|du|des)\\s+$LIST_NAME$").find(f)?.let { m ->
            val list = m.groups[2]?.value?.trim().orEmpty().ifEmpty { "courses" }
            return Call("notes", JSONObject().put("action", "retirer").put("liste", list).put("texte", items(keep(m.groups[1]!!.range))), "liste")
        }
        Regex("^(?:vide|efface|supprime)\\s+$LIST_NAME$").find(f)?.let { m ->
            val list = m.groups[1]?.value?.trim() ?: return null
            return Call("notes", JSONObject().put("action", "vider").put("liste", list), "liste")
        }
        Regex("^(?:lis|lis-moi|relis|donne-moi|montre-moi|montre|dis-moi ce qu'il y a (?:sur|dans)|qu'est-ce qu'il y a (?:sur|dans)|c'est quoi)\\s+$LIST_NAME$").find(f)?.let { m ->
            val list = m.groups[1]?.value?.trim().orEmpty().ifEmpty { "courses" }
            return Call("notes", JSONObject().put("action", "lire").put("liste", list), "liste")
        }
        return null
    }

    /** « des tomates et du pain » → « tomates, pain » : sans articles, un élément par virgule. */
    private fun items(raw: String): String = raw.split(Regex("\\s*[,;]\\s*|\\s+et\\s+"))
        .map { it.trim().replace(Regex("^(?:du |de la |de l'|des |un |une |le |la |les |l'|d')", RegexOption.IGNORE_CASE), "").trim() }
        .filter { it.isNotEmpty() }.joinToString(", ")

    private fun calc(f: String): Call? {
        val m = Regex("^(?:combien (?:font|fait|ca fait)|calcule|c'est combien|ca fait combien)\\s+(.+)$").find(f) ?: return null
        val expr = m.groupValues[1]
            .replace(Regex("\\bdivise(?:e)? par\\b"), "/").replace(Regex("\\bfois\\b"), "*").replace(Regex("\\bmultiplie(?:e)? par\\b"), "*")
            .replace(Regex("\\bplus\\b"), "+").replace(Regex("\\bmoins\\b"), "-").replace(Regex("\\bau carre\\b"), "^2")
            .replace(Regex("\\bracine (?:carree )?de\\s+(\\d+(?:[.,]\\d+)?)"), "sqrt($1)")
        if (!expr.any { it.isDigit() } || expr.any { it.isLetter() && it !in "sqrtx%de" }) return null
        val ok = try { !MathEval.eval(expr).isNaN() } catch (_: Throwable) { false }
        return if (ok) Call("calculer", JSONObject().put("expression", expr), "calcul") else null
    }

    private fun music(f: String, keep: (IntRange) -> String): Call? {
        val action = when {
            Regex("^(?:mets |met )?(?:la musique |le son )?(?:en )?pause(?: la musique)?$").matches(f) -> "pause"
            Regex("^(?:remets|reprends|relance) (?:la musique|la lecture|le son)$").matches(f) -> "reprendre"
            Regex("^(?:musique|chanson|morceau|titre|piste) suivante?$|^(?:passe a la |mets la )?(?:chanson|musique|piste) suivante$|^suivant$").matches(f) -> "suivant"
            Regex("^(?:musique|chanson|morceau|titre|piste) precedente?$|^(?:reviens a la |mets la )?(?:chanson|musique|piste) precedente$|^precedent$").matches(f) -> "precedent"
            else -> null
        }
        if (action != null) return Call("musique", JSONObject().put("action", action), "musique")
        val play = Regex("^(?:joue|jouer|mets|mettre|lance|lancer|ecoute|fais-moi ecouter|me faire ecouter)(?:-moi)?\\s+(?:moi\\s+)?(?:de la musique|la musique|du son)?\\s*(?:de |d')?(.*)$").find(f) ?: return null
        if (!Regex("^(?:joue|jouer|ecoute|fais-moi ecouter|me faire ecouter)\\b|\\bmusique\\b|\\bchanson\\b|\\balbum\\b|\\bplaylist\\b").containsMatchIn(f)) return null
        val g = play.groups[1]
        val q = if (g == null || g.value.isBlank()) "" else keep(g.range).replace(Regex("^(?:la chanson|l'album|la playlist|le titre)\\s+", RegexOption.IGNORE_CASE), "")
        return Call("musique", JSONObject().put("action", "jouer").put("recherche", q), "musique")
    }

    private fun open(f: String, keep: (IntRange) -> String): Call? {
        val m = Regex("^(?:ouvre|ouvrir|lance|lancer|demarre|demarrer|affiche|afficher)(?:-moi)?\\s+(?:moi\\s+)?(?:l'appli(?:cation)?\\s+|l'|la |le |les |mes |mon |ma )?(.+)$").find(f) ?: return null
        val target = m.groups[1]!!
        if (Regex("^(?:un|une|des|du)\\b|\\b(?:minuteur|alarme|rappel|recherche)\\b").containsMatchIn(target.value)) return null
        if (MULTI.containsMatchIn(target.value) || target.value.split(' ').size > 3) return null
        return Call("ouvrir", JSONObject().put("cible", keep(target.range)), "ouvrir")
    }
}
