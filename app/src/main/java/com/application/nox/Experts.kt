package com.application.nox

import java.util.Calendar
import java.util.Locale

/**
 * Spécialistes sans modèle : calcul de dates et conversions d'unités (réponse exacte, instantanée),
 * et lecture des questions météo (la prévision elle-même vient d'Open-Meteo, dans [Briefing]).
 * Ils ne répondent qu'aux phrases qu'ils reconnaissent à coup sûr ; tout le reste va à Gemma.
 */
object Experts {

    data class Answer(val text: String, val label: String)

    /** Question météo : ville (null = ville du point du matin), jour visé (0 = aujourd'hui), pluie demandée. */
    data class WeatherAsk(val city: String?, val day: Int, val rain: Boolean)

    /** Réponse exacte si la question est un calcul de dates ou une conversion, sinon null. */
    fun answer(message: String, now: Calendar = Calendar.getInstance()): Answer? {
        val f = norm(message)
        if (f.isEmpty() || f.length > 140) return null
        return dates(f, now) ?: convert(f)
    }

    private fun norm(message: String) = Text.fold(message.trim().replace('’', '\''))
        .replace(Regex("\\s+"), " ").trim().trimEnd('?', '!', '.', ' ', '…')
        .replace(Regex("^(?:(?:hey |ok |dis )?nox[ ,]+)?(?:est-ce que tu peux |tu peux |peux-tu |dis-moi |dis moi )"), "")

    // ------------------------------------------------------------------ dates

    private val WEEKDAYS = listOf("dimanche", "lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi")
    private val MONTHS = listOf("janvier", "fevrier", "mars", "avril", "mai", "juin", "juillet", "aout", "septembre", "octobre", "novembre", "decembre")
    private const val MONTH_RX = "janvier|fevrier|mars|avril|mai|juin|juillet|aout|septembre|octobre|novembre|decembre"
    private const val REL = "aujourd'hui|apres-demain|avant-hier|demain|hier"
    private val NUMBERS = mapOf("un" to 1, "une" to 1, "deux" to 2, "trois" to 3, "quatre" to 4, "cinq" to 5, "six" to 6, "sept" to 7,
        "huit" to 8, "neuf" to 9, "dix" to 10, "quinze" to 15, "vingt" to 20, "trente" to 30, "cent" to 100)
    private const val N = "(\\d{1,4}|un|une|deux|trois|quatre|cinq|six|sept|huit|neuf|dix|quinze|vingt|trente|cent)"

    private fun num(s: String) = s.toIntOrNull() ?: NUMBERS[s]

    private fun rel(word: String) = when (word) { "aujourd'hui" -> 0; "demain" -> 1; "apres-demain" -> 2; "hier" -> -1; "avant-hier" -> -2; else -> 0 }

    /** Fêtes à date fixe, plus Pâques et ses fêtes mobiles. */
    private fun holiday(name: String, year: Int): Pair<Int, Int>? = when {
        name.startsWith("noel") -> 12 to 25
        name.contains("nouvel an") || name.contains("jour de l'an") || name.contains("reveillon du nouvel an") -> 1 to 1
        name.contains("saint-valentin") || name.contains("saint valentin") -> 2 to 14
        name.contains("fete nationale") || name == "le 14 juillet" -> 7 to 14
        name.contains("toussaint") -> 11 to 1
        name.contains("halloween") -> 10 to 31
        name.contains("fete du travail") -> 5 to 1
        name.contains("armistice") -> 11 to 11
        name.contains("assomption") -> 8 to 15
        name.contains("paques") -> easter(year)
        name.contains("ascension") -> easter(year).let { shift(year, it, 39) }
        name.contains("pentecote") -> easter(year).let { shift(year, it, 49) }
        else -> null
    }

    private fun shift(year: Int, md: Pair<Int, Int>, days: Int): Pair<Int, Int> {
        val c = Calendar.getInstance().apply { clear(); set(year, md.first - 1, md.second); add(Calendar.DAY_OF_MONTH, days) }
        return (c.get(Calendar.MONTH) + 1) to c.get(Calendar.DAY_OF_MONTH)
    }

    /** Dimanche de Pâques (calcul grégorien de Meeus). */
    private fun easter(y: Int): Pair<Int, Int> {
        val a = y % 19; val b = y / 100; val c = y % 100; val d = b / 4; val e = b % 4
        val g = (8 * b + 13) / 25; val h = (19 * a + b - d - g + 15) % 30; val i = c / 4; val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7; val m = (a + 11 * h + 22 * l + 90) / 451
        val month = (h + l - 7 * m + 114) / 31; val day = (h + l - 7 * m + 114) % 31 + 1
        return month to day
    }

    private const val HOLIDAYS = "noel|le nouvel an|nouvel an|le jour de l'an|la saint-valentin|la saint valentin|la fete nationale|le 14 juillet|la toussaint|" +
        "halloween|la fete du travail|l'armistice|l'assomption|paques|l'ascension|la pentecote"
    private const val DATE = "(?:le )?(\\d{1,2})(?:er)? ($MONTH_RX)(?: (\\d{4}))?"

    /** « le 14 mars (2027) » ou une fête → jour visé ; l'année en cours, ou la suivante si la date est passée. */
    private fun target(text: String, now: Calendar, keepPast: Boolean = false): Calendar? {
        val today = startOfDay(now)
        Regex(DATE).find(text)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = MONTHS.indexOf(m.groupValues[2])
            val explicitYear = m.groupValues[3].toIntOrNull()
            val c = Calendar.getInstance().apply { clear(); set(explicitYear ?: today.get(Calendar.YEAR), month, 1) }
            if (day !in 1..c.getActualMaximum(Calendar.DAY_OF_MONTH)) return null
            c.set(Calendar.DAY_OF_MONTH, day)
            if (explicitYear == null && !keepPast && c.before(today)) c.add(Calendar.YEAR, 1)
            return c
        }
        Regex("($HOLIDAYS)(?: (\\d{4}))?").find(text)?.let { m ->
            val explicitYear = m.groupValues[2].toIntOrNull()
            var year = explicitYear ?: today.get(Calendar.YEAR)
            var md = holiday(m.groupValues[1], year) ?: return null
            var c = Calendar.getInstance().apply { clear(); set(year, md.first - 1, md.second) }
            if (explicitYear == null && !keepPast && c.before(today)) {
                year++
                md = holiday(m.groupValues[1], year) ?: return null
                c = Calendar.getInstance().apply { clear(); set(year, md.first - 1, md.second) }
            }
            return c
        }
        return null
    }

    private fun startOfDay(now: Calendar) = Calendar.getInstance().apply {
        clear(); set(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))
    }

    private fun daysBetween(a: Calendar, b: Calendar): Int =
        Math.round((startOfDay(b).timeInMillis - startOfDay(a).timeInMillis) / 86_400_000.0).toInt()

    private fun weekday(c: Calendar) = WEEKDAYS[c.get(Calendar.DAY_OF_WEEK) - 1]

    private fun full(c: Calendar) = "${weekday(c)} ${c.get(Calendar.DAY_OF_MONTH).let { if (it == 1) "1er" else "$it" }} ${
        listOf("janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre")[c.get(Calendar.MONTH)]
    } ${c.get(Calendar.YEAR)}"

    private fun dates(f: String, now: Calendar): Answer? {
        val today = startOfDay(now)

        // « Si demain c'est samedi, quel jour était-on hier ? »
        Regex("^si ($REL) (?:c'est|c'etait|ce sera|est|etait|sera|on est|on etait|on sera|nous sommes|nous serons|nous etions) (?:un |le )?(${WEEKDAYS.joinToString("|")}),? " +
            "(?:quel jour (?:etait-on|etions-nous|c'etait|on etait|etait-il|sera-t-on|serons-nous|ce sera|on sera|sera-t-il|sommes-nous|est-on|on est|c'est)|on (?:etait|sera|est) quel jour|ce sera quel jour|c'etait quel jour) ($REL)$")
            .find(f)?.let { m ->
                val known = WEEKDAYS.indexOf(m.groupValues[2])
                val idx = Math.floorMod(known + rel(m.groupValues[3]) - rel(m.groupValues[1]), 7)
                val said = { w: String -> w.replace("apres", "après") }
                val past = rel(m.groupValues[3]) < rel(m.groupValues[1])
                return Answer("Si ${said(m.groupValues[1])} c'est ${m.groupValues[2]}, ${said(m.groupValues[3])} c'${if (past) "était" else "est"} ${WEEKDAYS[idx]}.", "dates")
            }

        // « Quel jour (de la semaine) sera le 14 mars ? », « Noël tombe quel jour ? »
        Regex("^(?:quel jour (?:de la semaine )?(?:sera|tombe|est|etait|c'est|ce sera|c'etait|tombera)|c'est quel jour|ce sera quel jour) (.+)$").find(f)
            ?.takeIf { !Regex("^(?:$REL)$").matches(it.groupValues[1]) && !Regex("^dans |^il y a ").containsMatchIn(it.groupValues[1]) }?.let { m ->
                val c = target(m.groupValues[1], now) ?: return@let
                return Answer("${full(c).replaceFirstChar { it.uppercase() }}.", "dates")
            }
        Regex("^($HOLIDAYS|$DATE)(?: (\\d{4}))? (?:tombe|tombera|sera|est|etait) (?:quel jour|un quel jour)$").find(f)?.let { m ->
            val c = target(m.value, now) ?: return@let
            return Answer("${full(c).replaceFirstChar { it.uppercase() }}.", "dates")
        }

        // « Dans combien de jours est Noël ? », « Combien de jours avant le 14 mars ? »
        Regex("^(?:dans combien de jours (?:est|c'est|sera|tombe|arrive|on sera a|on est a|serons-nous a)?|combien de jours (?:reste-t-il |il reste |restent )?(?:avant|jusqu'a|jusqu'au|d'ici|me separent de|avant d'arriver a)) ?(.+)$")
            .find(f)?.let { m ->
                val c = target(m.groupValues[1], now) ?: return@let
                val n = daysBetween(today, c)
                val text = when (n) {
                    0 -> "C'est aujourd'hui : ${full(c)}."
                    1 -> "C'est demain, ${full(c)}."
                    else -> "Dans $n jours : ${full(c)}."
                }
                return Answer(text, "dates")
            }

        // « Combien de jours entre le 3 mars et le 14 avril ? »
        Regex("^combien de jours (?:y a-t-il |il y a )?entre (.+) et (.+)$").find(f)?.let { m ->
            val a = target(m.groupValues[1], now, keepPast = true) ?: return@let
            val b = target(m.groupValues[2], now, keepPast = true) ?: return@let
            if (b.before(a) && !Regex("\\d{4}").containsMatchIn(m.groupValues[2])) b.add(Calendar.YEAR, 1)
            val n = Math.abs(daysBetween(a, b))
            return Answer("$n jour${if (n > 1) "s" else ""} entre le ${full(a)} et le ${full(b)}.", "dates")
        }

        // « Quel jour serons-nous dans 10 jours ? », « Quelle date était-on il y a 3 semaines ? »
        Regex("^(?:quel jour|quelle date|on sera quel jour|on etait quel jour|quel jour on sera|quel jour on etait)(?: (?:serons-nous|sera-t-on|sera-t-il|etait-on|etions-nous|etait-il|ce sera|c'etait|on sera|on etait|sera|etait|est-on|sommes-nous))? " +
            "(dans|il y a) $N (jours?|semaines?|mois|ans?)$").find(f)?.let { m ->
                val n = num(m.groupValues[2]) ?: return@let
                val sign = if (m.groupValues[1] == "dans") 1 else -1
                val c = (today.clone() as Calendar).apply {
                    when {
                        m.groupValues[3].startsWith("jour") -> add(Calendar.DAY_OF_MONTH, sign * n)
                        m.groupValues[3].startsWith("semaine") -> add(Calendar.DAY_OF_MONTH, sign * n * 7)
                        m.groupValues[3] == "mois" -> add(Calendar.MONTH, sign * n)
                        else -> add(Calendar.YEAR, sign * n)
                    }
                }
                return Answer("${if (sign > 0) "Dans" else "Il y a"} $n ${m.groupValues[3]}, ${if (sign > 0) "nous serons le" else "c'était le"} ${full(c)}.", "dates")
            }

        // « Quel jour serons-nous demain ? », « Hier, c'était quel jour ? »
        Regex("^(?:quel jour (?:serons-nous|sera-t-on|on sera|etait-on|etions-nous|on etait|sera-t-il|etait-il|ce sera|c'etait|sera|etait) ($REL)|($REL),? (?:on sera|on etait|ce sera|c'etait|on est|c'est) quel jour)$")
            .find(f)?.let { m ->
                val word = m.groupValues[1].ifEmpty { m.groupValues[2] }
                if (word == "aujourd'hui") return@let
                val c = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, rel(word)) }
                return Answer("${word.replace("apres", "après").replaceFirstChar { it.uppercase() }}, ${if (rel(word) < 0) "c'était" else "ce sera"} ${full(c)}.", "dates")
            }

        // « On est dans quelle semaine ? », « Quel numéro de semaine ? »
        if (Regex("^(?:on est (?:en|dans) quelle semaine|quelle semaine sommes-nous|quel (?:est le )?numero de (?:la )?semaine|numero de semaine|on est a quelle semaine)$").matches(f)) {
            val c = Calendar.getInstance(Locale.FRANCE).apply { timeInMillis = today.timeInMillis; firstDayOfWeek = Calendar.MONDAY; minimalDaysInFirstWeek = 4 }
            return Answer("Nous sommes en semaine ${c.get(Calendar.WEEK_OF_YEAR)}.", "dates")
        }

        // « 2028 est-elle bissextile ? »
        Regex("^(?:l'annee )?(\\d{4}) (?:est-elle|est|sera-t-elle|sera|etait-elle|etait) (?:une annee )?bissextile$").find(f)?.let { m ->
            val y = m.groupValues[1].toInt()
            val leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
            return Answer(if (leap) "Oui, $y est bissextile : février a 29 jours." else "Non, $y n'est pas bissextile : février a 28 jours.", "dates")
        }
        return null
    }

    // ------------------------------------------------------------------ conversions

    private class Unit(val names: List<String>, val kind: String, val factor: Double, val label: String)

    private val UNITS = listOf(
        Unit(listOf("millimetres", "millimetre", "mm"), "longueur", 0.001, "mm"),
        Unit(listOf("centimetres", "centimetre", "cm"), "longueur", 0.01, "cm"),
        Unit(listOf("kilometres", "kilometre", "km"), "longueur", 1000.0, "km"),
        Unit(listOf("metres", "metre", "m"), "longueur", 1.0, "m"),
        Unit(listOf("pouces", "pouce", "inches", "inch", "in"), "longueur", 0.0254, "pouces"),
        Unit(listOf("pieds", "pied", "feet", "foot", "ft"), "longueur", 0.3048, "pieds"),
        Unit(listOf("yards", "yard", "yd"), "longueur", 0.9144, "yards"),
        Unit(listOf("milles nautiques", "mille nautique", "miles nautiques", "mile nautique", "nautiques"), "longueur", 1852.0, "milles nautiques"),
        Unit(listOf("miles", "mile", "milles", "mille", "mi"), "longueur", 1609.344, "miles"),
        Unit(listOf("milligrammes", "milligramme", "mg"), "masse", 0.001, "mg"),
        Unit(listOf("kilogrammes", "kilogramme", "kilos", "kilo", "kg"), "masse", 1000.0, "kg"),
        Unit(listOf("grammes", "gramme", "g", "gr"), "masse", 1.0, "g"),
        Unit(listOf("tonnes", "tonne", "t"), "masse", 1_000_000.0, "tonnes"),
        Unit(listOf("livres", "livre", "lbs", "lb", "pounds", "pound"), "masse", 453.59237, "livres"),
        Unit(listOf("onces", "once", "oz", "ounces", "ounce"), "masse", 28.349523125, "onces"),
        Unit(listOf("millilitres", "millilitre", "ml"), "volume", 0.001, "ml"),
        Unit(listOf("centilitres", "centilitre", "cl"), "volume", 0.01, "cl"),
        Unit(listOf("decilitres", "decilitre", "dl"), "volume", 0.1, "dl"),
        Unit(listOf("litres", "litre", "l"), "volume", 1.0, "litres"),
        Unit(listOf("gallons", "gallon", "gal"), "volume", 3.785411784, "gallons US"),
        Unit(listOf("tasses", "tasse", "cups", "cup"), "volume", 0.24, "tasses"),
        Unit(listOf("cuilleres a soupe", "cuillere a soupe", "c. a soupe", "cas"), "volume", 0.015, "cuillères à soupe"),
        Unit(listOf("cuilleres a cafe", "cuillere a cafe", "c. a cafe", "cac"), "volume", 0.005, "cuillères à café"),
        Unit(listOf("kilometres heure", "kilometres par heure", "kilometre heure", "km/h", "kmh"), "vitesse", 1 / 3.6, "km/h"),
        Unit(listOf("metres par seconde", "metre par seconde", "m/s"), "vitesse", 1.0, "m/s"),
        Unit(listOf("miles par heure", "miles heure", "mph"), "vitesse", 0.44704, "mph"),
        Unit(listOf("noeuds", "noeud"), "vitesse", 1852.0 / 3600.0, "nœuds"),
        Unit(listOf("hectares", "hectare", "ha"), "surface", 10_000.0, "hectares"),
        Unit(listOf("kilometres carres", "kilometre carre", "km2", "km²"), "surface", 1_000_000.0, "km²"),
        Unit(listOf("metres carres", "metre carre", "m2", "m²"), "surface", 1.0, "m²"),
        Unit(listOf("acres", "acre"), "surface", 4046.8564224, "acres"),
        Unit(listOf("ares", "are"), "surface", 100.0, "ares"),
        Unit(listOf("teraoctets", "teraoctet", "to", "tb"), "donnees", 1e12, "To"),
        Unit(listOf("gigaoctets", "gigaoctet", "giga", "go", "gb"), "donnees", 1e9, "Go"),
        Unit(listOf("megaoctets", "megaoctet", "mega", "mo", "mb"), "donnees", 1e6, "Mo"),
        Unit(listOf("kilooctets", "kilooctet", "ko", "kb"), "donnees", 1e3, "Ko"),
        Unit(listOf("octets", "octet"), "donnees", 1.0, "octets"),
        Unit(listOf("kilocalories", "kilocalorie", "kcal", "calories", "calorie", "cal"), "energie", 4.184, "kcal"),
        Unit(listOf("kilojoules", "kilojoule", "kj"), "energie", 1.0, "kJ"),
        Unit(listOf("secondes", "seconde", "sec", "s"), "duree", 1.0, "secondes"),
        Unit(listOf("minutes", "minute", "min"), "duree", 60.0, "minutes"),
        Unit(listOf("heures", "heure", "h"), "duree", 3600.0, "heures"),
        Unit(listOf("jours", "jour"), "duree", 86_400.0, "jours"),
        Unit(listOf("semaines", "semaine"), "duree", 604_800.0, "semaines"),
        Unit(listOf("degres celsius", "degre celsius", "celsius", "°c", "degres", "degre", "°"), "temperature", 0.0, "°C"),
        Unit(listOf("degres fahrenheit", "degre fahrenheit", "fahrenheit", "°f", "f"), "temperature", 0.0, "°F"),
        Unit(listOf("kelvins", "kelvin", "k"), "temperature", 0.0, "K"),
    )

    private val UNIT_RX = UNITS.flatMap { u -> u.names.map { it to u } }.sortedByDescending { it.first.length }
    private val UNIT_ALT = UNIT_RX.joinToString("|") { Regex.escape(it.first) }
    private fun unitOf(s: String): Unit? = UNIT_RX.firstOrNull { it.first == s.trim() }?.second

    private const val NUMBER = "(-?\\d+(?:[.,]\\d+)?|un|une)"

    private fun convert(f: String): Answer? {
        val pre = "^(?:convertis |convertir |conversion de |transforme |combien (?:font|fait|ca fait|cela fait|de) |ca fait combien |c'est combien |combien vaut |combien valent )?"
        val m = Regex("$pre$NUMBER ?(?:de |d')?($UNIT_ALT) (?:en|=|vers|a combien de|ca fait combien de|font combien de|fait combien de) (?:des |de |d')?($UNIT_ALT)$").find(f)
            ?: Regex("^combien (?:de |d')?($UNIT_ALT) (?:dans|font|fait|y a-t-il dans|il y a dans|pour|en) $NUMBER ($UNIT_ALT)$").find(f)?.let { r ->
                return convertValues(r.groupValues[2], r.groupValues[3], r.groupValues[1])
            }
            ?: return null
        return convertValues(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }

    private fun convertValues(rawValue: String, fromName: String, toName: String): Answer? {
        val value = when (rawValue) { "un", "une" -> 1.0; else -> rawValue.replace(',', '.').toDoubleOrNull() } ?: return null
        val from = unitOf(fromName) ?: return null
        val to = unitOf(toName) ?: return null
        if (from.kind != to.kind || from === to) return null
        val result = if (from.kind == "temperature") {
            val celsius = when (from.label) { "°F" -> (value - 32) * 5 / 9; "K" -> value - 273.15; else -> value }
            when (to.label) { "°F" -> celsius * 9 / 5 + 32; "K" -> celsius + 273.15; else -> celsius }
        } else value * from.factor / to.factor
        return Answer("${fmt(value)} ${label(from, value)} = ${fmt(result)} ${label(to, result)}.", "conversion")
    }

    /** « 1 livre », « 2 livres » : singulier en dessous de 2. */
    private fun label(u: Unit, x: Double): String = if (Math.abs(x) >= 2) u.label else
        u.label.split(' ').mapIndexed { i, w ->
            if ((i == 0 || !u.label.startsWith("cuill")) && w.endsWith("s") && w.length > 2 && w != "US" && !w.contains('/')) w.dropLast(1) else w
        }.joinToString(" ")

    /** Nombre à la française : 3 chiffres significatifs après la virgule au plus, espaces pour les milliers. */
    fun fmt(x: Double): String {
        if (x.isNaN() || x.isInfinite()) return "?"
        val abs = Math.abs(x)
        val decimals = when { abs >= 100 -> 1; abs >= 1 -> 2; abs == 0.0 -> 0; else -> 4 }
        val s = String.format(Locale.FRANCE, "%,.${decimals}f", x).replace('\u202f', ' ').replace('\u00a0', ' ')
        return if (s.contains(',')) s.trimEnd('0').trimEnd(',') else s
    }

    // ------------------------------------------------------------------ météo

    private val WEATHER = Regex("\\b(?:meteo|quel temps|temps (?:fera-t-il|va-t-il faire|fait-il|qu'il fait|qu'il fera|qu'il va faire)|" +
        "va-t-il pleuvoir|il va pleuvoir|pleuvra-t-il|est-ce qu'il (?:va )?pleu|va pleuvoir|pleut-il|il pleut|faut-il (?:un|mon|le) parapluie|besoin d'un parapluie|parapluie|" +
        "va-t-il neiger|il va neiger|neigera-t-il|quelle temperature (?:fait-il|fera-t-il|il fait|il fera|dehors)|il fait combien dehors|il fait quelle temperature|" +
        "fait-il (?:chaud|froid)|il fait (?:chaud|froid) dehors)\\b")
    private val NOT_WEATHER = Regex("\\b(?:cherche|recherche|internet|google|wikipedia|actualite|bulletin|chaine|application|appli|ouvre|lance|histoire|definition|qu'est-ce que la meteo|metier)\\b")
    private val DAY_WORDS = Regex("\\b(aujourd'hui|ce soir|cette nuit|ce matin|cet apres-midi|apres-demain|demain|ce week-end|ce weekend|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)\\b")

    /** Question météo reconnue, ou null. [message] garde ses majuscules pour le nom de ville. */
    fun weather(message: String, now: Calendar = Calendar.getInstance()): WeatherAsk? {
        val original = message.trim().replace('’', '\'').replace(Regex("\\s+"), " ").trimEnd('?', '!', '.', ' ', '…')
        val f = Text.fold(original)
        if (f.length > 100 || !WEATHER.containsMatchIn(f) || NOT_WEATHER.containsMatchIn(f)) return null
        val word = DAY_WORDS.find(f)?.groupValues?.get(1)
        val day = when (word) {
            null, "aujourd'hui", "ce soir", "cette nuit", "ce matin", "cet apres-midi" -> 0
            "demain" -> 1
            "apres-demain" -> 2
            "ce week-end", "ce weekend" -> Math.floorMod(Calendar.SATURDAY - now.get(Calendar.DAY_OF_WEEK), 7)
            else -> Math.floorMod(WEEKDAYS.indexOf(word) + 1 - now.get(Calendar.DAY_OF_WEEK), 7)
        }
        val cityMatch = Regex("\\b(?:a|au|aux|sur|pour|vers|en|de) ((?!demain|aujourd'hui|ce |cette |cet |la semaine|moi|toi|mon |ma |chez moi)[a-z][a-z' -]{1,40}?)(?=$| (?:demain|aujourd'hui|apres-demain|ce |cette |cet |cet|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche|dans |pour |le |la |stp|s'il)|,)")
            .findAll(f).lastOrNull { m -> !Regex("^(?:quel|quelle|combien|la meteo|meteo|temps|pluie|parapluie|neige|chaud|froid|l'exterieur|exterieur|dehors|midi|minuit|\\d)").containsMatchIn(m.groupValues[1]) }
        val city = cityMatch?.groups?.get(1)?.let { g ->
            val raw = if (original.length == f.length) original.substring(g.range) else g.value
            raw.trim().split(' ').joinToString(" ") { w -> w.split('-').joinToString("-") { p -> p.replaceFirstChar { it.uppercase() } } }
                .replace(Regex("^(?:La |Le |Les |L')"), "").ifBlank { null }
        }
        val rain = Regex("pleu|parapluie").containsMatchIn(f)
        return WeatherAsk(city, day.coerceIn(0, 6), rain)
    }
}
