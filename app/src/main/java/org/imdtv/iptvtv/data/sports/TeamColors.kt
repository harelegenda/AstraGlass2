package org.imdtv.iptvtv.data.sports

import java.text.Normalizer
import java.util.Locale

/** Pure display metadata; provider identities, logos and caches remain untouched. */
object TeamColors {
    private fun norm(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace("\u00df", "ss").replace("\u0111", "d")
        .replace(Regex("[^a-z0-9]+"), " ").trim()
    fun valid(raw: String?): String? = raw?.trim()?.removePrefix("#")
        ?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.uppercase(Locale.ROOT)
    private data class Club(val identity: String, val color: String)
    private val clubs = mutableMapOf<Pair<Sport, String>, Club>()
    private fun club(sport: Sport, row: String) {
        val parts = row.split('|'); val entry = Club(norm(parts[1]), parts[0])
        parts.drop(1).forEach { clubs[sport to norm(it)] = entry }
    }
    init {
        club(Sport.FOOTBALL, "7B1735|FK Sarajevo|Sarajevo")
        club(Sport.FOOTBALL, "005BAC|FK Zeljeznicar|Zeljeznicar Sarajevo|Zeljeznicar")
        club(Sport.FOOTBALL, "D71920|HSK Zrinjski Mostar|Zrinjski Mostar|Zrinjski")
        club(Sport.FOOTBALL, "D71920|FK Borac Banja Luka|Borac Banja Luka")
        club(Sport.FOOTBALL, "D71920|FK Velez Mostar|Velez Mostar|Velez")
        club(Sport.FOOTBALL, "0066B3|NK Siroki Brijeg|Siroki Brijeg")
        club(Sport.FOOTBALL, "D71920|FK Sloboda Tuzla|Sloboda Tuzla")
        club(Sport.FOOTBALL, "D71920|FK Sloga Doboj|Sloga Doboj")
        club(Sport.FOOTBALL, "0066B3|HSK Posusje|Posusje")
        club(Sport.FOOTBALL, "0066B3|NK GOSK Gabela|GOSK Gabela")
        club(Sport.FOOTBALL, "D71920|FK Igman Konjic|Igman Konjic")
        club(Sport.FOOTBALL, "0066B3|FK Radnik Bijeljina|Radnik Bijeljina")
        club(Sport.FOOTBALL, "005BAA|GNK Dinamo Zagreb|Dinamo Zagreb|Dinamo")
        club(Sport.FOOTBALL, "005BAA|HNK Hajduk Split|Hajduk Split|Hajduk")
        club(Sport.FOOTBALL, "0076BC|HNK Rijeka|Rijeka")
        club(Sport.FOOTBALL, "005BAA|NK Osijek|Osijek")
        club(Sport.FOOTBALL, "005BAA|NK Lokomotiva Zagreb|Lokomotiva Zagreb")
        club(Sport.FOOTBALL, "005BAA|NK Slaven Belupo|Slaven Belupo|Slaven Koprivnica")
        club(Sport.FOOTBALL, "16834A|NK Istra 1961|Istra 1961")
        club(Sport.FOOTBALL, "D71920|HNK Gorica|Gorica")
        club(Sport.FOOTBALL, "005BAA|NK Varazdin|Varazdin")
        club(Sport.FOOTBALL, "ED6A1C|HNK Sibenik|Sibenik")
        club(Sport.FOOTBALL, "F4C400|Dynamo Dresden|SG Dynamo Dresden")
        club(Sport.FOOTBALL, "005CA9|Arminia Bielefeld|DSC Arminia Bielefeld")
        club(Sport.FOOTBALL, "005CA9|1. FC Saarbrucken|FC Saarbrucken|Saarbrucken")
        club(Sport.FOOTBALL, "005CA9|Hansa Rostock|FC Hansa Rostock")
        club(Sport.FOOTBALL, "48A9DC|TSV 1860 Munchen|1860 Munchen|TSV 1860 Munich")
        club(Sport.FOOTBALL, "D71920|Rot-Weiss Essen|Rot Weiss Essen")
        club(Sport.FOOTBALL, "20252B|SV Sandhausen|Sandhausen")
        club(Sport.FOOTBALL, "D71920|FC Energie Cottbus|Energie Cottbus")
        club(Sport.FOOTBALL, "773B91|Erzgebirge Aue|FC Erzgebirge Aue")
        club(Sport.FOOTBALL, "773B91|VfL Osnabruck|Osnabruck")
        club(Sport.FOOTBALL, "D71920|SV Wehen Wiesbaden|Wehen Wiesbaden")
        club(Sport.FOOTBALL, "D71920|FC Ingolstadt 04|FC Ingolstadt|Ingolstadt")
        club(Sport.FOOTBALL, "005CA9|Waldhof Mannheim|SV Waldhof Mannheim")
        club(Sport.FOOTBALL, "D71920|Viktoria Koln|FC Viktoria Koln")
        club(Sport.FOOTBALL, "20252B|SC Verl|Verl")
        club(Sport.FOOTBALL, "D71920|SpVgg Unterhaching|Unterhaching")
        club(Sport.FOOTBALL, "F4C400|Alemannia Aachen|TSV Alemannia Aachen")
        club(Sport.FOOTBALL, "F4C400|Borussia Dortmund II|Borussia Dortmund U23")
        club(Sport.FOOTBALL, "D71920|VfB Stuttgart II|VfB Stuttgart U23")
        club(Sport.FOOTBALL, "16834A|Hannover 96 II|Hannover 96 U23")
        club(Sport.BASKETBALL, "20252B|KK Partizan|Partizan|Partizan Mozzart Bet|Partizan Mozzart Bet Belgrade")
        club(Sport.BASKETBALL, "D71920|KK Crvena zvezda|Crvena Zvezda|Crvena Zvezda Meridianbet Belgrade|Red Star")
        club(Sport.BASKETBALL, "005BAC|KK Buducnost|Buducnost|Buducnost VOLI|Buducnost VOLI Podgorica")
        club(Sport.BASKETBALL, "16834A|KK Cedevita Olimpija|Cedevita Olimpija|Cedevita Olimpija Ljubljana")
        club(Sport.BASKETBALL, "005BAC|KK Igokea|Igokea|Igokea m:tel")
        club(Sport.BASKETBALL, "E64C97|KK Mega|Mega|Mega MIS|Mega Superbet|Mega Basket")
        club(Sport.BASKETBALL, "D71920|KK Borac Cacak|Borac Cacak|Borac Mozzart")
        club(Sport.BASKETBALL, "D71920|KK FMP|FMP|FMP Meridian|FMP Soccerbet")
        club(Sport.BASKETBALL, "F4C400|KK Split|Split")
        club(Sport.BASKETBALL, "005BAC|KK Zadar|Zadar")
        club(Sport.BASKETBALL, "005BAC|KK Cibona|Cibona")
        club(Sport.BASKETBALL, "7B1735|KK Bosna|Bosna|Bosna Sarajevo|Bosna Visit Sarajevo|KK Bosna Visit Sarajevo|BOSNA BH Telecom Sarajevo")
        club(Sport.BASKETBALL, "005BAC|KK Siroki|Siroki|Siroki Brijeg|HKK Siroki")
        club(Sport.BASKETBALL, "7753A6|Real Madrid|Real Madrid Baloncesto")
        club(Sport.BASKETBALL, "A50044|FC Barcelona|Barcelona|Barca")
        club(Sport.BASKETBALL, "D71920|Olympiacos|Olympiakos|Olympiacos Piraeus")
        club(Sport.BASKETBALL, "008348|Panathinaikos|Panathinaikos AKTOR Athens|Panathinaikos Athens")
        club(Sport.BASKETBALL, "E6B800|Fenerbahce|Fenerbahce Beko Istanbul|Fenerbahce Istanbul")
        club(Sport.BASKETBALL, "005BAC|Anadolu Efes|Anadolu Efes Istanbul|Efes")
        club(Sport.BASKETBALL, "E6B800|Maccabi Tel Aviv|Maccabi Playtika Tel Aviv|Maccabi Rapyd Tel Aviv")
        club(Sport.BASKETBALL, "008348|Zalgiris|Zalgiris Kaunas")
        club(Sport.BASKETBALL, "D71920|Bayern Munchen Basketball|FC Bayern Munich|Bayern Munich|Bayern Munchen|FC Bayern Munich Basketball")
        club(Sport.BASKETBALL, "005BAC|ALBA Berlin|Alba")
        club(Sport.BASKETBALL, "20252B|Virtus Bologna|Virtus Segafredo Bologna|Virtus")
        club(Sport.BASKETBALL, "D71920|Olimpia Milano|EA7 Emporio Armani Milan|EA7 Emporio Armani Milano|Armani Milan|Milano")
        club(Sport.BASKETBALL, "D71920|AS Monaco|AS Monaco Basket|Monaco")
        club(Sport.BASKETBALL, "20252B|Paris Basketball|Paris")
        club(Sport.BASKETBALL, "B01842|Baskonia|Kosner Baskonia Vitoria-Gasteiz|Baskonia Vitoria-Gasteiz")
        club(Sport.BASKETBALL, "ED6A1C|Valencia Basket|Valencia")
        club(Sport.BASKETBALL, "E6B800|Gran Canaria|Dreamland Gran Canaria")
        club(Sport.BASKETBALL, "D71920|Hapoel Tel Aviv|Hapoel IBI Tel Aviv")
        club(Sport.BASKETBALL, "20252B|Besiktas|Besiktas GAIN Istanbul|Besiktas Fibabanka Istanbul")
    }
    private val palette = listOf("2878C8", "C54559", "238467", "8856B4", "C57622", "167F94", "B44983", "677E28", "5264B0", "B65232", "327D78", "8D6040")
    fun resolve(sport: Sport, side: Side): Side {
        val names = listOf(side.name, side.short) + if (sport == Sport.BASKETBALL) euroLeagueAliases(side) else emptyList()
        val club = names.firstNotNullOfOrNull { clubs[sport to norm(it)] }
        val key = sport.key + ":" + (club?.identity ?: side.id.takeIf { it.isNotBlank() } ?: norm(side.name))
        // Explicit FNV-1a, independent of runtime, league, fixture and favourites.
        var hash = 0x811c9dc5L
        for (byte in key.toByteArray(Charsets.UTF_8)) hash = ((hash xor (byte.toInt() and 255).toLong()) * 16777619L) and 0xffffffffL
        return side.copy(color = valid(side.color) ?: club?.color ?: valid(side.altColor) ?: palette[(hash % palette.size).toInt()], altColor = valid(side.altColor))
    }
    fun contrasting(color: String): String = palette.maxBy { candidate ->
        fun channel(s: String, offset: Int) = s.substring(offset, offset + 2).toInt(16)
        listOf(0, 2, 4).sumOf { offset -> val d = channel(candidate, offset) - channel(color, offset); d * d }
    }
}
