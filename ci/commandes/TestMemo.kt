package com.application.nox

/** Petite conversation sans Gemma et mémoire des réponses. */
fun testMemo(): Int {
    var bad = 0
    fun talk(q: String, want: String?, hour: Int = 15, name: String = "Patrice") {
        val got = Smalltalk.answer(q, hour, name) { 0 }
        val ok = if (want == null) got == null else got != null && got.contains(want)
        if (!ok) bad++
        println("${if (ok) "✓" else "✗"} conversation · %-42s → %s".format(q, got ?: "Gemma"))
    }
    talk("Merci !", "Avec plaisir, Patrice !")
    talk("merci beaucoup Nox", "Avec plaisir")
    talk("Ça va ?", "Ça va très bien")
    talk("Salut, ça va ?", "Ça va très bien")
    talk("Comment vas-tu ?", "Ça va très bien")
    talk("Bonsoir", "Salut, Patrice")
    talk("Bonsoir", "Bonsoir, Patrice", hour = 20)
    talk("Bonne nuit Nox", "Bonne nuit, Patrice")
    talk("Merci, bonne nuit", "Avec plaisir, Patrice ! Bonne nuit")
    talk("D'accord", "Parfait")
    talk("T'es qui ?", "Je suis Nox")
    talk("Nox ?", "je suis là")
    talk("Au revoir", "À bientôt")
    talk("Merci, et rappelle-moi demain d'appeler Paul", null)
    talk("Ça va, mais j'ai mal au dos", null)
    talk("Merci de m'expliquer la photosynthèse", null)
    talk("Quelle est la capitale du Japon ?", null)
    talk("Bonjour, peux-tu ouvrir WhatsApp ?", null)
    talk("Ok Google", null)

    fun key(q: String, eligible: Boolean) {
        val k = Memo.key(q, false)
        val ok = (k != null) == eligible
        if (!ok) bad++
        println("${if (ok) "✓" else "✗"} mémoire · %-52s → %s".format(q, k ?: "jamais gardée"))
    }
    key("C'est quoi la photosynthèse ?", true)
    key("Explique-moi la photosynthèse", true)
    key("Pourquoi le ciel est bleu ?", true)
    key("Qui était Napoléon ?", true)
    key("Comment fonctionne un moteur à explosion ?", true)
    key("Quelle heure est-il ?", false)
    key("Quel temps fait-il demain ?", false)
    key("Qui est le président de la France ?", false)
    key("Raconte-moi une blague", false)
    key("Quel est mon prénom ?", false)
    key("Comment vas-tu ?", false)
    key("Quelles sont les dernières actualités ?", false)
    key("Ouvre WhatsApp", false)

    val m = Memo(null)
    m.put("C'est quoi la photosynthèse ?", false, "La photosynthèse permet aux plantes de fabriquer leur sucre avec la lumière.", 1000L)
    val same = m.get("c'est quoi la photosynthese", false, 2000L)?.answer?.startsWith("La photosynthèse") == true
    val oral = m.get("C'est quoi la photosynthèse ?", true, 2000L) == null
    val old = m.get("C'est quoi la photosynthèse ?", false, 1000L + Memo.TTL_MS + 1) == null
    m.put("Pourquoi le ciel est bleu ?", false, "La lumière bleue est davantage diffusée par l'air.", 1000L)
    m.forget("Pourquoi le ciel est bleu", false)
    val forgot = m.get("Pourquoi le ciel est bleu ?", false, 2000L) == null
    val again = Memo.isReask("Redemande à Gemma") && Memo.isReask("redemande") && !Memo.isReask("Redemande-moi l'heure")
    for ((label, ok) in listOf("même question retrouvée" to same, "oral et écrit séparés" to oral, "réponse trop ancienne oubliée" to old,
        "« redemande » oublie la réponse" to forgot, "« redemande » reconnu" to again)) {
        if (!ok) bad++
        println("${if (ok) "✓" else "✗"} mémoire · $label")
    }
    return bad
}
