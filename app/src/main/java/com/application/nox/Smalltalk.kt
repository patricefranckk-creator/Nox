package com.application.nox

import kotlin.random.Random

/**
 * Petite conversation sans Gemma : merci, bonjour, ça va, bonne nuit, au revoir, d'accord…
 * Seulement quand la phrase n'est QUE de la politesse (une ou plusieurs formules) ; sinon Gemma répond.
 */
object Smalltalk {

    private class Kind(val rx: Regex, val replies: List<String>)

    private val THANKS = Kind(Regex("^(?:merci(?: (?:beaucoup|bien|infiniment|encore|a toi|pour tout|c'est gentil))?|mille mercis?|un grand merci|" +
        "(?:c'est|trop|tu es|t'es|vraiment) (?:gentil|sympa)|c'est sympa)$"),
        listOf("Avec plaisir{n} !", "De rien{n} !", "Je t'en prie.", "À ton service{n} !", "Toujours là pour toi."))

    private val HOW = Kind(Regex("^(?:(?:bonjour|salut|coucou|hello|bonsoir),? )?(?:ca va|comment ca va|comment vas tu|comment tu vas|tu vas bien|ca va bien|" +
        "comment allez vous|vous allez bien|ca roule|la forme|tu as la forme|t'as la forme|quoi de neuf|comment ca se passe)(?: toi| aujourd'hui| ce matin| ce soir)?$"),
        listOf("Ça va très bien, merci ! Et toi{n} ?", "Toujours en forme, prêt à t'aider. Et toi, ça va ?", "Très bien, merci de demander ! Et de ton côté ?"))

    private val NIGHT = Kind(Regex("^(?:bonne nuit|dors bien|fais de beaux reves|beaux reves|bonne soiree)$"),
        listOf("Bonne nuit{n}, dors bien !", "Fais de beaux rêves{n} !", "Bonne nuit, à demain !"))

    private val BYE = Kind(Regex("^(?:au revoir|a plus(?: tard)?|a bientot|a tout a l'heure|a tout de suite|a demain|a la prochaine|ciao|bye|salut a plus|" +
        "bonne journee|bon apres midi|bonne fin de journee|bon week end|bonne semaine)$"),
        listOf("À bientôt{n} !", "À plus tard, je reste là si tu as besoin.", "Bonne continuation{n} !"))

    private val GREET = Kind(Regex("^(?:bonjour|rebonjour|re bonjour|salut|coucou|hello|hey|bonsoir|bien le bonjour|re)(?: a toi| mon ami| toi)?$"), emptyList())

    private val OK = Kind(Regex("^(?:ok|okay|d'accord|dac|ca marche|parfait|super|cool|genial|top|tres bien|entendu|compris|nickel|impeccable|bravo|" +
        "bien joue|excellent|c'est note|ok merci|super merci|parfait merci|d'accord merci)$"),
        listOf("Parfait !", "Très bien.", "Super{n} !", "C'est noté."))

    private val WHO = Kind(Regex("^(?:t'es qui|tu es qui|qui es tu|qui est tu|qui t'es|tu t'appelles comment|comment tu t'appelles|comment t'appelles tu|" +
        "c'est quoi ton nom|quel est ton nom|tu es quoi|t'es quoi|presente toi)$"),
        listOf("Je suis Nox, ton assistant. Je tourne entièrement sur ton téléphone : rien ne part sur internet sans que tu le demandes."))

    private val HERE = Kind(Regex("^(?:tu es la|t'es la|es tu la|tu m'entends|tu m'ecoutes|tu me recois|allo|il y a quelqu'un|nox)$"),
        listOf("Oui, je suis là. Je t'écoute{n}.", "Je suis là, vas-y !"))

    private val SORRY = Kind(Regex("^(?:pardon|desole|desolee|excuse moi|excuse|oups|je me suis trompe|je me suis trompee|laisse tomber|c'est rien|rien|non rien)$"),
        listOf("Pas de souci !", "Aucun problème{n}.", "Ce n'est rien, je reste là."))

    private val KIND = Kind(Regex("^(?:je t'aime(?: bien)?|tu es (?:genial|geniale|super|le meilleur|la meilleure|fort|top|trop fort)|t'es (?:genial|super|le meilleur|top|trop fort)|" +
        "bonne reponse|bien vu|c'est ca|exactement)$"),
        listOf("Merci, ça me fait plaisir{n} !", "Content de t'aider !", "C'est gentil, merci !"))

    private val ALL = listOf(THANKS, HOW, NIGHT, BYE, OK, WHO, HERE, SORRY, KIND, GREET)

    /** Réponse toute prête, ou null si la phrase demande autre chose que de la politesse. */
    fun answer(message: String, hour: Int, name: String = "", pick: (Int) -> Int = { Random.nextInt(it) }): String? {
        val f = norm(message)
        if (f.isEmpty() || f.length > 80) return null
        // la phrase entière, sinon chaque formule séparée (« merci, bonne nuit »)
        val kinds = kindOf(f)?.let { listOf(it) } ?: run {
            val pieces = f.split(SPLIT).map { it.trim() }.filter { it.isNotEmpty() }
            if (pieces.size !in 2..3) return null
            pieces.map { kindOf(it) ?: return null }.distinct()
        }
        val n = name.trim().takeIf { it.isNotEmpty() }?.let { ", $it" } ?: ""
        return kinds.joinToString(" ") { k ->
            val line = if (k === GREET) greeting(hour) else k.replies[pick(k.replies.size).coerceIn(0, k.replies.size - 1)]
            line.replace("{n}", n)
        }
    }

    private fun kindOf(f: String): Kind? = ALL.firstOrNull { it.rx.matches(f) }

    private fun greeting(hour: Int) = when (hour) {
        in 5..11 -> "Bonjour{n} ! Je t'écoute."
        in 12..17 -> "Salut{n} ! Qu'est-ce que je peux faire pour toi ?"
        in 18..22 -> "Bonsoir{n} ! Je t'écoute."
        else -> "Encore debout{n} ? Je t'écoute."
    }

    private val SPLIT = Regex(",| et | puis ")
    private val NOX = Regex("^(?:(?:ok|dis|hey|he|eh) )?nox[ ,]+|[ ,]+nox$")

    private fun norm(message: String): String {
        var f = Text.fold(message.replace('’', '\'')).replace('-', ' ')
        f = f.replace(Regex("[!?.…;:]+"), " ").replace(Regex("\\s+"), " ").trim().trim(',').trim()
        if (f == "nox") return f
        f = f.replace(NOX, "").trim().trim(',').trim()
        return f.replace(Regex("\\s*,\\s*"), ", ").replace(Regex(",\\s*$"), "")
    }
}
