package com.application.nox

import java.util.Calendar

/** Spécialistes sans modèle : dates, conversions, questions météo. Date de référence : dimanche 20 décembre 2026. */
fun testExperts(): Int {
    var bad = 0
    val now = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 20, 10, 0) }
    fun answer(q: String, want: String?) {
        val got = Experts.answer(q, now)
        val ok = if (want == null) got == null else got != null && Text.fold(got.text).contains(Text.fold(want))
        if (!ok) bad++
        println("${if (ok) "✓" else "✗"} spécialiste · %-58s → %s".format(q, got?.text ?: "modèle"))
    }
    fun weather(q: String, city: String?, day: Int?, rain: Boolean = false) {
        val got = Experts.weather(q, now)
        val ok = if (day == null) got == null else got != null && got.city == city && got.day == day && got.rain == rain
        if (!ok) bad++
        println("${if (ok) "✓" else "✗"} météo · %-62s → %s".format(q, got ?: "pas météo"))
    }
    answer("Si demain c'est samedi, quel jour était-on hier ?", "jeudi")
    answer("Si aujourd'hui c'est lundi, quel jour sera-t-on après-demain ?", "mercredi")
    answer("Quel jour sera le 14 mars 2027 ?", "dimanche 14 mars 2027")
    answer("Quel jour de la semaine tombe le 14 juillet 2027 ?", "mercredi 14 juillet 2027")
    answer("Noël tombe quel jour ?", "vendredi 25 decembre 2026")
    answer("Quel jour tombe Pâques ?", "dimanche 28 mars 2027")
    answer("Dans combien de jours est Noël ?", "dans 5 jours")
    answer("Combien de jours avant le 14 mars ?", "dans 84 jours")
    answer("Combien de jours entre le 1er janvier 2027 et le 14 mars 2027 ?", "72 jours")
    answer("Quel jour serons-nous dans 10 jours ?", "mercredi 30 decembre 2026")
    answer("Quelle date était-on il y a 10 jours ?", "jeudi 10 decembre 2026")
    answer("Quel jour serons-nous demain ?", "lundi 21 decembre 2026")
    answer("On est dans quelle semaine ?", "semaine 51")
    answer("2028 est-elle bissextile ?", "oui")
    answer("Quelle est la date d'aujourd'hui ?", null)
    answer("Quel jour est la fête des mères ?", null)
    answer("Combien font 5 miles en kilomètres ?", "8,05 km")
    answer("Convertis 30 degrés en fahrenheit", "86 °f")
    answer("100 °F en celsius", "37,78 °c")
    answer("Combien de grammes dans une livre ?", "1 livre = 453,6 g")
    answer("2,5 litres en tasses", "10,42 tasses")
    answer("120 km/h en mph", "74,56 mph")
    answer("Combien font 3 Go en Mo ?", "3 000 mo")
    answer("Je vais faire 5 km en vélo", null)
    answer("Combien font 12 fois 7 ?", null)
    answer("Combien de calories dans une pomme ?", null)
    weather("Quelle est la météo à Pau demain ?", "Pau", 1)
    weather("Quel temps fera-t-il demain ?", null, 1)
    weather("Va-t-il pleuvoir à Lescar cet après-midi ?", "Lescar", 0, rain = true)
    weather("Météo à Saint-Jean-de-Luz samedi", "Saint-Jean-De-Luz", 6)
    weather("Il fait combien dehors ?", null, 0)
    weather("Faut-il un parapluie ce week-end à Bordeaux ?", "Bordeaux", 6, rain = true)
    weather("Cherche sur internet la météo à Pau", null, null)
    weather("Raconte-moi l'histoire de la météo", null, null)
    weather("Il fait beau aujourd'hui, je suis content", null, null)
    return bad
}
