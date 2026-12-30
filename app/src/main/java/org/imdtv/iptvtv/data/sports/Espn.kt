package org.imdtv.iptvtv.data.sports

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.text.Normalizer

/** SportsHub: ESPN feeds, with TheSportsDB for boxing, darts and handball, which ESPN does not provide. */
enum class Sport(val key: String) {
    FOOTBALL("soccer"), AMERICAN_FOOTBALL("football"), BASKETBALL("basketball"), HOCKEY("hockey"), TENNIS("tennis"), F1("racing"),
    BOXING("boxing"), DARTS("darts"), HANDBALL("handball"),
    GOLF("golf"), RUGBY_UNION("rugby-union"), RUGBY_LEAGUE("rugby-league"), CYCLING("cycling"), SNOOKER("snooker"),
}

/**
 * [slug] is ESPN's league path or a TheSportsDB league ID; [id] is the stable key the form settings keep.
 * [region] groups Followed competitions ("" = no heading); [cup] puts it in the cup column; [table] = ESPN has standings for it.
 */
data class League(val sport: Sport, val slug: String, val name: String, val region: Region = Region.NONE, val cup: Boolean = false, val table: Boolean = !cup,
                  /** Fetch daily games only when this competition is followed or explicitly selected. */
                  val optIn: Boolean = false,
                  /** TheSportsDB league ID and words used to find its broadcasts in the guide. */
                  val sdbWords: List<String>? = null,
                  val fixtureSlug: String? = null) {
    val sdb get() = sdbWords != null
    val id get() = "${sport.key}/$slug"
}

/** A favourite team alone does not enable opt-in competitions. */
fun League.fetchDaily(followed: Set<String>, selected: String? = null) = !optIn || id in followed || id == selected

enum class Region { NONE, ENGLAND, AUSTRIA, SPAIN, GERMANY, ITALY, FRANCE, CROATIA, BOSNIA_HERZEGOVINA, EUROPE, INTERNATIONAL, ADRIATIC_BALKAN, SERBIA }

private fun soccer(slug: String, name: String, r: Region, cup: Boolean = false, table: Boolean = !cup) = League(Sport.FOOTBALL, slug, name, r, cup, table)
private fun extra(slug: String, name: String, r: Region, cup: Boolean = false, table: Boolean = !cup) = League(Sport.FOOTBALL, slug, name, r, cup, table, optIn = true)
private fun sdb(sport: Sport, id: String, name: String, vararg words: String) =
    League(sport, id, name, table = false, sdbWords = words.toList())

private fun calendar(sport: Sport, slug: String, name: String) =
    League(sport, slug, name, table = false, optIn = true, fixtureSlug = slug)

val LEAGUES = listOf(
    soccer("eng.1", "Premier League", Region.ENGLAND), extra("eng.2", "Championship", Region.ENGLAND),
    extra("eng.w.1", "Women's Super League", Region.ENGLAND),
    soccer("eng.fa", "FA Cup", Region.ENGLAND, cup = true), soccer("eng.league_cup", "League Cup", Region.ENGLAND, cup = true),
    soccer("eng.trophy", "EFL Trophy", Region.ENGLAND, cup = true), soccer("eng.charity", "Community Shield", Region.ENGLAND, cup = true),
    extra("aut.1", "Austrian Bundesliga", Region.AUSTRIA, table = true),
    soccer("esp.1", "LaLiga", Region.SPAIN), soccer("esp.copa_del_rey", "Copa del Rey", Region.SPAIN, cup = true), soccer("esp.super_cup", "Supercopa", Region.SPAIN, cup = true),
    extra("esp.2", "LaLiga 2", Region.SPAIN),
    soccer("ger.1", "Bundesliga", Region.GERMANY), soccer("ger.dfb_pokal", "DFB-Pokal", Region.GERMANY, cup = true), soccer("ger.super_cup", "Supercup", Region.GERMANY, cup = true),
    extra("ger.2", "2. Bundesliga", Region.GERMANY, table = true),
    extra("ger.3", "3. Liga", Region.GERMANY, table = true),
    soccer("ita.1", "Serie A", Region.ITALY), soccer("ita.coppa_italia", "Coppa Italia", Region.ITALY, cup = true), soccer("ita.super_cup", "Supercoppa", Region.ITALY, cup = true),
    extra("ita.2", "Serie B", Region.ITALY),
    soccer("fra.1", "Ligue 1", Region.FRANCE), soccer("fra.coupe_de_france", "Coupe de France", Region.FRANCE, cup = true),
    extra("fra.2", "Ligue 2", Region.FRANCE),
    soccer("fra.super_cup", "Trophée des Champions", Region.FRANCE, cup = true),
    extra("bih.1", "Premier League of Bosnia and Herzegovina", Region.BOSNIA_HERZEGOVINA, table = true),
    extra("cro.1", "Croatian HNL", Region.CROATIA, table = true),
    extra("ned.1", "Eredivisie", Region.EUROPE),
    extra("por.1", "Primeira Liga", Region.EUROPE),
    extra("bel.1", "Belgian Pro League", Region.EUROPE),
    extra("tur.1", "Süper Lig", Region.EUROPE),
    extra("gre.1", "Greek Super League", Region.EUROPE),
    extra("sco.1", "Scottish Premiership", Region.EUROPE),
    extra("usa.1", "MLS", Region.INTERNATIONAL),
    extra("ksa.1", "Saudi Pro League", Region.INTERNATIONAL),
    soccer("uefa.champions", "Champions League", Region.EUROPE, cup = true, table = true), soccer("uefa.europa", "Europa League", Region.EUROPE, cup = true, table = true),
    soccer("uefa.europa.conf", "Conference League", Region.EUROPE, cup = true, table = true),
    extra("uefa.super_cup", "UEFA Super Cup", Region.EUROPE, cup = true, table = false),
    extra("uefa.wchampions", "Women's Champions League", Region.EUROPE, cup = true, table = true),
    extra("conmebol.libertadores", "Copa Libertadores", Region.INTERNATIONAL, cup = true, table = true),
    extra("conmebol.sudamericana", "Copa Sudamericana", Region.INTERNATIONAL, cup = true, table = true),
    extra("fifa.cwc", "FIFA Club World Cup", Region.INTERNATIONAL, cup = true, table = false),
    extra("fifa.wwc", "Women's World Cup", Region.INTERNATIONAL, cup = true, table = true),
    // International football: fetched only when followed.
    extra("fifa.world", "World Cup", Region.INTERNATIONAL, cup = true, table = true),
    extra("fifa.worldq.uefa", "World Cup Qualifying (Europe)", Region.INTERNATIONAL, cup = true, table = true),
    extra("uefa.euro", "European Championship", Region.INTERNATIONAL, cup = true, table = true),
    extra("uefa.euroq", "Euro Qualifying", Region.INTERNATIONAL, cup = true, table = true),
    extra("uefa.nations", "Nations League", Region.INTERNATIONAL, cup = true, table = true),
    extra("fifa.friendly", "International Friendlies", Region.INTERNATIONAL, cup = true),
    extra("concacaf.gold", "Gold Cup", Region.INTERNATIONAL, cup = true, table = true),
    extra("concacaf.nations.league", "CONCACAF Nations League", Region.INTERNATIONAL, cup = true, table = true),
    extra("conmebol.america", "Copa América", Region.INTERNATIONAL, cup = true, table = true),
    extra("afc.asian.cup", "AFC Asian Cup", Region.INTERNATIONAL, cup = true, table = true),
    extra("caf.nations", "Africa Cup of Nations", Region.INTERNATIONAL, cup = true, table = true),
    League(Sport.AMERICAN_FOOTBALL, "nfl", "NFL"), League(Sport.BASKETBALL, "nba", "NBA"),
    League(Sport.BASKETBALL, "wnba", "WNBA", optIn = true),
    League(Sport.BASKETBALL, "nbl", "NBL", optIn = true),
    League(Sport.BASKETBALL, "euroleague", "EuroLeague", Region.EUROPE, table = true, optIn = true), League(Sport.BASKETBALL, "eurocup", "EuroCup", Region.EUROPE, table = true, optIn = true), League(Sport.HOCKEY, "nhl", "NHL"),
    League(Sport.BASKETBALL, "aba", "ABA Liga", Region.ADRIATIC_BALKAN, table = true, optIn = true),
    League(Sport.BASKETBALL, "aba2", "ABA League 2", Region.ADRIATIC_BALKAN, table = true, optIn = true),
    League(Sport.BASKETBALL, "bih-liga", "Prvenstvo BiH", Region.BOSNIA_HERZEGOVINA, table = true, optIn = true),
    League(Sport.BASKETBALL, "hr-liga", "Premijer liga", Region.CROATIA, table = true, optIn = true),
    League(Sport.BASKETBALL, "srb-kls", "KLS (Serbia)", Region.SERBIA, table = true, optIn = true),
    League(Sport.BASKETBALL, "bcl", "Basketball Champions League", Region.EUROPE, table = true, optIn = true),
    League(Sport.BASKETBALL, "fiba-eurobasket", "FIBA EuroBasket & Qualifiers", Region.EUROPE, table = true, optIn = true),
    League(Sport.BASKETBALL, "fiba-wc", "FIBA World Cup & Qualifiers", Region.INTERNATIONAL, table = true, optIn = true),
    League(Sport.TENNIS, "atp", "ATP", table = false), League(Sport.TENNIS, "wta", "WTA", table = false),
    League(Sport.F1, "f1", "Formula 1", table = true),
    calendar(Sport.GOLF, "golf", "Golf"),
    calendar(Sport.RUGBY_UNION, "rugby-union", "Rugby Union"),
    calendar(Sport.RUGBY_LEAGUE, "rugby-league", "Rugby League"),
    calendar(Sport.CYCLING, "cycling", "Cycling"),
    calendar(Sport.SNOOKER, "snooker", "Snooker"),
    calendar(Sport.F1, "motogp", "MotoGP"),
    sdb(Sport.BOXING, "4445", "Boxing", "boxing"),
    sdb(Sport.DARTS, "4554", "PDC Darts", "darts", "pikado", "\u043f\u0438\u043a\u0430\u0434\u043e"),
    sdb(Sport.HANDBALL, "4533", "Handball-Bundesliga", "handball"),
    sdb(Sport.HANDBALL, "4536", "French LNH Division 1", "handball"),
    sdb(Sport.HANDBALL, "4980", "EHF Champions League", "handball"),
    sdb(Sport.HANDBALL, "5275", "EHF European League", "handball"),
)

fun activeSports(keys: Set<String>) = Sport.entries.filter { it.key in keys }.ifEmpty { listOf(Sport.FOOTBALL) }

fun leagueById(id: String) = LEAGUES.find { it.id == id }

enum class GameState { PRE, IN, POST }

/** A programme being on air does not confirm a live competition. */
enum class BroadcastState { LIVE, ON_AIR, REPLAY, FINAL, AIRED, SCHEDULED }

/** [color] / [altColor]: ESPN's home and away colours, "660e36" (lineup tags, see [kitColours]). */
/** [form]: ESPN's last results, newest first ("DWWLW", all competitions). */
data class Side(val id: String, val name: String, val short: String, val abbr: String, val logo: String?, val score: String?,
                val color: String? = null, val altColor: String? = null, val form: String? = null)

data class Game(
    val id: String, val league: League, val leagueName: String, val leagueLogo: String?, val start: Long, val state: GameState,
    /** "FT", "63'", "Q3 4:12"; for PRE the screen shows the local kick-off time instead. */
    val detail: String, val home: Side, val away: Side, val broadcasts: List<String>,
    /** F1 session or single-participant event result; [home] and [away] are then the same event. */
    val race: Race? = null,
    val tennis: TennisResult? = null,
    val basketball: BasketballResult? = null,
    val timed: Boolean = true,
    /** False when a source inferred the state only from the scheduled time. */
    val stateConfirmed: Boolean = true,
    val schedule: ScheduleEvent? = null,
) {
    // Every followed participant is present in each event result.
    fun has(teamKey: String) = if (schedule != null) false else if (race != null) teamKey.startsWith(league.sport.key + ":") else teamKey == teamKey(league.sport, home.id) || teamKey == teamKey(league.sport, away.id)
}

/** Scores retain each set and both tie-break point totals; no invented team score. */
data class TennisSet(val games: Int, val tiebreak: Int? = null)
data class TennisResult(val tournamentId: String, val matchId: String, val homeSets: List<TennisSet>,
                        val awaySets: List<TennisSet>, val round: String, val court: String?) {
    fun score(home: Boolean): String = (if (home) homeSets else awaySets).joinToString("  ") {
        it.games.toString() + (it.tiebreak?.let { n -> "($n)" } ?: "")
    }
}

// ESPN tournament IDs (independent of sponsor names). Separate tours deliberately exclude
// ATP Beijing (500) while allowing WTA Beijing (1000). Unknown tournaments fail closed.
private val SLAMS = setOf("154", "172", "188", "189")
private val ATP_MAIN = SLAMS + setOf("411", "713", "42", "413", "414", "421", "718", "315", "13", "339")
private val WTA_MAIN = SLAMS + setOf("256", "25", "411", "713", "413", "414", "421", "718", "959", "381", "382")

internal fun tennisTournamentAllowed(id: String, tour: String) =
    id.substringBefore('-') in (if (tour == "atp") ATP_MAIN else if (tour == "wta") WTA_MAIN else emptySet())

fun deduplicateTennis(games: List<Game>): List<Game> {
    val seen = HashSet<Pair<String, String>>()
    return games.filter { g -> g.tennis?.let { seen.add(it.tournamentId to it.matchId) } ?: true }
}

/** Tournament -> singles group -> main-draw matches. ESPN may return the entire fortnight. */
fun parseTennis(root: JsonElement, league: League, day: LocalDate? = null,
                zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<Game> {
    if (league.sport != Sport.TENNIS) return emptyList()
    val category = if (league.slug == "atp") "mens-singles" else "womens-singles"
    return deduplicateTennis(root.a("events").flatMap { event ->
        val tournament = event.s("id") ?: return@flatMap emptyList()
        if (!tennisTournamentAllowed(tournament, league.slug)) return@flatMap emptyList()
        event.a("groupings").filter { it.o("grouping").s("slug") == category }.flatMap { group ->
            group.a("competitions").mapNotNull { comp -> runCatching {
                val round = comp.o("round")
                val roundName = round.s("displayName").orEmpty()
                // Qualifying rounds are 11/12/14 in this feed; also reject labelled qualifying.
                if (roundName.isBlank() || roundName.contains("qual", ignoreCase = true) ||
                    (round.s("id")?.toIntOrNull() ?: 0) in 11..14) return@runCatching null
                val type = comp.o("type").s("slug")
                if (type != null && type != category) return@runCatching null
                val start = time(comp.s("date") ?: comp.s("startDate")) ?: return@runCatching null
                if (day != null && Instant.ofEpochMilli(start).atZone(zone).toLocalDate() != day) return@runCatching null
                val competitors = comp.a("competitors")
                if (competitors.size != 2 || competitors.any { it.s("type") != "athlete" }) return@runCatching null
                val hc = competitors.find { it.s("homeAway") == "home" } ?: competitors[0]
                val ac = competitors.first { it !== hc }
                fun sets(c: JsonElement) = c.a("linescores").mapNotNull { line ->
                    line.s("value")?.toDoubleOrNull()?.toInt()?.let { TennisSet(it, line.s("tiebreak")?.toIntOrNull()) }
                }
                val home = side(hc) ?: return@runCatching null
                val away = side(ac) ?: return@runCatching null
                val id = comp.s("id") ?: return@runCatching null
                val result = TennisResult(tournament, id, sets(hc), sets(ac), roundName, comp.o("venue").s("court"))
                val status = comp.o("status").o("type")
                Game("tennis:$tournament:$id", league, event.s("name") ?: league.name, null, start,
                    state(status.s("state")), status.s("shortDetail").orEmpty(),
                    home.copy(score = result.score(true)), away.copy(score = result.score(false)),
                    comp.a("broadcasts").flatMap { b -> b.a("names").mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }, tennis = result)
            }.getOrNull() }
        }
    })
}

data class ScheduleEvent(val title: String, val date: LocalDate, val location: String,
    val participants: List<String>, val sourceUrl: String, val generated: String,
    val cancelled: Boolean = false, val postponed: Boolean = false)

/** Only this competition uses F1 sessions, Jolpica and F1 guide vocabulary. */
val Game.isF1 get() = league.id == "racing/f1"

/** Exact calendar title match, without inventing evidence of a live contest. */
fun scheduleMatch(text: String, game: Game): Int? {
    val title = game.schedule?.title ?: return null
    val normalized = normTeam(title)
    return if (normalized.length >= 5 && (" " + normTeam(text) + " ").contains(" $normalized ")) 0 else null
}

data class BasketballPeriod(val home: Int?, val away: Int?)
data class BasketballResult(val periods: List<BasketballPeriod>)

fun usesBasketballPointsTable(l: League) = usesEuroLeague(l) || usesBalkanBasketball(l)

fun tableColumns(l: League): List<String> = if (usesBasketballPointsTable(l))
    listOf("gamesPlayed", "wins", "losses", "pointsFor", "pointsAgainst", "pointDifferential") else tableColumns(l.sport)

enum class RaceSession { FP1, FP2, FP3, SPRINT_QUALIFYING, SPRINT, QUALIFYING, RACE }
/** One session of a race weekend: [gp] "Qatar Grand Prix", [place] the words a guide may name it by, [order] the drivers in finishing (or running) order. */
data class Race(val gp: String, val session: RaceSession, val place: Set<String>, val order: List<Driver>)
data class Driver(val id: String, val name: String, val short: String, val flag: String?)

/** An F1 driver's team and number (Jolpica: ESPN's feed has no teams for drivers). */
data class DriverTeam(val name: String, val code: String, val number: String?, val team: String, val points: String)

/** Favourite teams are kept as "soccer:362:Aston Villa" (ESPN team ids are per sport). */
fun teamKey(sport: Sport, id: String) = "${sport.key}:$id"
fun favouriteKey(sport: Sport, id: String, name: String) = "${teamKey(sport, id)}:$name"
fun favouriteName(fav: String) = fav.split(':', limit = 3).getOrNull(2).orEmpty()
fun favouriteTeamKey(fav: String) = fav.split(':', limit = 3).take(2).joinToString(":")

data class Player(val jersey: String, val name: String, val position: String, val starter: Boolean, val place: Int, val subbedIn: Boolean, val subbedOut: Boolean)
fun Game.spoilerFree(): Game = copy(home = home.copy(score = null, form = null), away = away.copy(score = null, form = null),
    detail = if (state == GameState.POST) "FT" else detail.takeIf { state == GameState.IN && race == null && !detail.any { it.isLetter() && it.isLowerCase() } } ?: "",
    race = race?.copy(order = emptyList()), tennis = null, basketball = null)
fun Match.spoilerFree(): Match = copy(game = game?.spoilerFree(), stats = emptyList(), events = emptyList(), teams = teams.map { it.copy(side = it.side.copy(score = null, form = null), form = emptyList()) })

data class FormGame(val result: String, val score: String, val opponent: String, val atVs: String, val league: String, val date: Long)
data class TeamSheet(val side: Side, val formation: String?, val starters: List<Player>, val subs: List<Player>, val form: List<FormGame>)
data class StatLine(val label: String, val home: String, val away: String)
data class Match(val game: Game?, val teams: List<TeamSheet>, val stats: List<StatLine>, val venue: String?, val events: List<KeyEvent> = emptyList())

enum class EventKind { KICKOFF, HALFTIME, SECOND_HALF, FULLTIME, GOAL, YELLOW, RED, SUB }
/** One line of the match page's events panel; [who] = scorer / booked player, or (in, out) for a substitution. */
data class KeyEvent(val kind: EventKind, val minute: String, val teamId: String?, val who: List<String>)

/** ESPN `keyEvents` (football), newest first; delays and other noise left out. */
fun parseKeyEvents(root: JsonElement): List<KeyEvent> = root.a("keyEvents").mapNotNull { e ->
    val type = e.o("type").s("type").orEmpty()
    val kind = when {
        e.s("scoringPlay") == "true" || type.startsWith("goal") || type == "own-goal" -> EventKind.GOAL
        type == "kickoff" -> EventKind.KICKOFF
        type == "halftime" -> EventKind.HALFTIME
        type == "start-2nd-half" -> EventKind.SECOND_HALF
        type == "end-regular-time" || type == "full-time" -> EventKind.FULLTIME
        type == "yellow-card" -> EventKind.YELLOW
        type == "red-card" || type == "second-yellow-card" -> EventKind.RED
        type == "substitution" -> EventKind.SUB
        else -> return@mapNotNull null
    }
    KeyEvent(kind, e.o("clock").s("displayValue").orEmpty(), e.o("team").s("id"),
        e.a("participants").mapNotNull { it.o("athlete").s("displayName") })
}.reversed()

/** [stats]: ESPN's figures by name ("wins", "points"); [zone]: its colour for the place ("81D6AC", Champions League; "FF7F84", relegation). */
data class TableRow(val rank: Int, val team: Side, val stats: Map<String, String>, val zone: String? = null)

/** The standings columns for [s]: ESPN stat names in order (each sport's own table, as its fans know it). */
fun tableColumns(s: Sport): List<String> = when (s) {
    Sport.FOOTBALL -> listOf("gamesPlayed", "wins", "ties", "losses", "pointsFor", "pointsAgainst", "pointDifferential", "points")
    Sport.AMERICAN_FOOTBALL -> listOf("wins", "losses", "ties", "winPercent", "pointsFor", "pointsAgainst", "differential")
    Sport.BASKETBALL -> listOf("wins", "losses", "winPercent", "gamesBehind", "streak")
    Sport.HOCKEY -> listOf("gamesPlayed", "wins", "losses", "otLosses", "pointsFor", "pointsAgainst", "points")
    Sport.F1 -> listOf("championshipPts")
    Sport.TENNIS, Sport.BOXING, Sport.DARTS, Sport.HANDBALL,
    Sport.GOLF, Sport.RUGBY_UNION, Sport.RUGBY_LEAGUE, Sport.CYCLING, Sport.SNOOKER -> emptyList()
}
/** [abbr]: ESPN's short heading for each stat name ("winPercent" → "PCT"). */
data class Table(val name: String, val rows: List<TableRow>, val abbr: Map<String, String> = emptyMap())

/** A cached or fresh answer; [stale] = the network failed and this is the last good copy from [updatedAt]. */
data class Fetched<T>(val value: T, val updatedAt: Long, val stale: Boolean)

// --- JSON helpers: anything of the wrong shape reads as null/empty. ---
private fun JsonElement?.o(key: String) = (this as? JsonObject)?.get(key)
private fun JsonElement?.s(key: String) = (o(key) as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.a(key: String) = (o(key) as? JsonArray).orEmpty()
private fun JsonElement?.first(key: String) = a(key).firstOrNull()

private fun time(iso: String?): Long? = iso?.let { runCatching { Instant.parse(it.replace(Regex("T(\\d\\d:\\d\\d)Z$"), "T$1:00Z")).toEpochMilli() }.getOrNull() }

private fun hex(s: String?) = s?.takeIf { it.length == 6 && it.toLongOrNull(16) != null }

private fun rgb(h: String) = h.toLong(16).let { Triple(it shr 16 and 255, it shr 8 and 255, it and 255) }
/** Near enough the same colour that the kits would clash (white vs off-white). */
fun clash(a: String?, b: String?): Boolean {
    if (a == null || b == null) return false
    val (r1, g1, b1) = rgb(a); val (r2, g2, b2) = rgb(b)
    return (r1 - r2) * (r1 - r2) + (g1 - g2) * (g1 - g2) + (b1 - b2) * (b1 - b2) < 60 * 60
}

/** Kit colours for the lineups: home in its home colour, away in its away colour, or its home colour if that would clash. */
fun kitColours(home: Side, away: Side): Pair<String?, String?> {
    val h = TeamColors.valid(home.color)
    val a = TeamColors.valid(away.altColor)?.takeIf { !clash(it, h) } ?: TeamColors.valid(away.color)
    return h to (if (h != null && (a == null || clash(h, a))) TeamColors.contrasting(h) else a)
}

private fun state(s: String?) = when (s) { "in" -> GameState.IN; "post" -> GameState.POST; else -> GameState.PRE }

private fun side(c: JsonElement): Side? {
    val t = c.o("team") ?: c.o("athlete") ?: c // F1 standings and tennis matches have athletes
    val id = t.s("id") ?: c.s("id") ?: return null
    val name = t.s("displayName") ?: t.s("name") ?: return null
    return Side(id, name, t.s("shortDisplayName") ?: t.s("shortName") ?: name, t.s("abbreviation") ?: name.take(3).uppercase(),
        t.s("logo") ?: t.first("logos").s("href") ?: c.s("logo") ?: t.o("flag").s("href"), c.s("score") ?: (c.o("score") as? JsonObject).s("displayValue"),
        hex(t.s("color")), hex(t.s("alternateColor")), c.s("form"))
}

/** One scoreboard response → its games; a game that doesn't parse is skipped. */
fun parseScoreboard(root: JsonElement, league: League): List<Game> {
    val l = root.first("leagues")
    val leagueName = l.s("name") ?: league.name
    val leagueLogo = l.first("logos").s("href")
    return root.a("events").mapNotNull { e -> runCatching { game(e, e.first("competitions"), league, leagueName, leagueLogo) }.getOrNull() }
}

private fun game(e: JsonElement, comp: JsonElement?, league: League, leagueName: String, leagueLogo: String?): Game? {
    val cs = comp.a("competitors").ifEmpty { e.a("competitors") }
    val sides = cs.mapNotNull { c -> side(c)?.let { (c.s("homeAway") ?: "") to it } }
    if (sides.size != 2) return null
    val home = sides.find { it.first == "home" }?.second ?: sides[0].second
    val away = sides.find { it.second !== home }?.second ?: return null
    val st = e.o("status") ?: comp.o("status")
    val type = st.o("type")
    val stateStr = type.s("state") ?: (st as? JsonPrimitive)?.contentOrNull
    return Game(e.s("id") ?: return null, league, leagueName, leagueLogo, time(e.s("date") ?: comp.s("date")) ?: return null, state(stateStr),
        type.s("shortDetail") ?: e.s("summary") ?: "", home, away,
        comp.a("broadcasts").flatMap { b -> b.a("names").mapNotNull { (it as? JsonPrimitive)?.contentOrNull } })
}

private val SESSIONS = mapOf("FP1" to RaceSession.FP1, "FP2" to RaceSession.FP2, "FP3" to RaceSession.FP3, "SS" to RaceSession.SPRINT_QUALIFYING,
    "SR" to RaceSession.SPRINT, "Qual" to RaceSession.QUALIFYING, "Race" to RaceSession.RACE)
// The first word of a two-word place ("Las Vegas"): ESPN puts the sponsor first, so the name is cut back to the place.
private val PLACE_FIRST = setOf("saudi", "united", "mexico", "são", "sao", "las", "abu", "emilia")

/** "Qatar Airways Qatar Grand Prix" → "Qatar Grand Prix"; anything after ("… in Malaysia") stays. */
fun gpName(name: String): String {
    val m = Regex("(\\S+ )?(\\S+) Grand Prix").findAll(name).lastOrNull() ?: return name
    val first = m.groupValues[1].trim()
    val start = if (first.lowercase() in PLACE_FIRST) m.range.first else m.groups[2]!!.range.first
    return name.substring(start)
}

/** An F1 weekend's scoreboard → one game per session. */
fun parseRacing(root: JsonElement, league: League): List<Game> {
    if (league.id != "racing/f1") return emptyList()
    val l = root.first("leagues")
    val leagueName = l.s("name") ?: league.name
    val leagueLogo = l.first("logos").s("href")
    return root.a("events").flatMap { e ->
        val gp = gpName(e.s("name").orEmpty())
        val addr = e.o("circuit").o("address")
        val place = (listOfNotNull(gp.removeSuffix(" Grand Prix").substringBefore(" Grand Prix"), addr.s("city"), addr.s("country"))).map(::normTeam).filter { it.length >= 3 }.toSet()
        val side = Side(e.s("id").orEmpty(), gp, gp, "F1", leagueLogo, null)
        e.a("competitions").mapNotNull { c ->
            runCatching {
                val session = SESSIONS[c.o("type").s("abbreviation")] ?: return@runCatching null
                val type = c.o("status").o("type")
                val order = c.a("competitors").sortedBy { it.s("order")?.toIntOrNull() ?: 99 }.mapNotNull { d ->
                    val a = d.o("athlete"); val name = a.s("displayName") ?: return@mapNotNull null
                    Driver(d.s("id").orEmpty(), name, a.s("shortName") ?: name, a.o("flag").s("href"))
                }
                Game(c.s("id") ?: return@runCatching null, league, leagueName, leagueLogo, time(c.s("date")) ?: return@runCatching null, state(type.s("state")),
                    type.s("shortDetail").orEmpty(), side, side, c.a("broadcasts").flatMap { b -> b.a("names").mapNotNull { (it as? JsonPrimitive)?.contentOrNull } },
                    Race(gp, session, place, order))
            }.getOrNull()
        }
    }
}

private val DB_DONE = setOf("FT", "AET", "AP", "AOT", "PEN", "Match Finished", "Race Finished", "CANC", "Cancelled", "ABD", "PST", "Postponed")
private val DB_NOT_STARTED = setOf("", "NS", "Not Started", "TBD")

fun parseSportsDb(root: JsonElement, league: League, now: Long = System.currentTimeMillis()): List<Game> =
    root.a("events").mapNotNull { event ->
        runCatching {
            val id = "sdb" + (event.s("idEvent") ?: return@runCatching null)
            val name = event.s("strEvent") ?: return@runCatching null
            val timestamp = (event.s("strTimestamp") ?: (event.s("dateEvent") + "T00:00:00"))
                .removeSuffix("Z").removeSuffix("+00:00") + "Z"
            val start = time(timestamp) ?: return@runCatching null
            fun side(name: String, key: String, score: String) =
                Side(event.s(key) ?: "sdb$name", name, name, name.take(3).uppercase(), null, event.s(score))
            val home = event.s("strHomeTeam").orEmpty().ifEmpty {
                if (league.sport == Sport.BOXING) name.substringBefore(" vs ", "") else ""
            }
            val away = event.s("strAwayTeam").orEmpty().ifEmpty {
                if (league.sport == Sport.BOXING) name.substringAfter(" vs ", "") else ""
            }
            val pair = home.isNotEmpty() && away.isNotEmpty()
            val eventSide = Side(id, name, name, league.name, null, null)
            val order = if (pair) emptyList() else event.s("strResult").orEmpty().lines().mapNotNull { line ->
                val fields = line.split(Regex("\\t+/?")).map(String::trim)
                if (fields.size < 2 || fields[0].toIntOrNull() == null || fields[1].isEmpty()) null
                else Driver(fields[1], fields[1], fields[1], null)
            }.distinctBy { it.id }
            val status = event.s("strStatus").orEmpty()
            val timed = event.s("strTime") != "00:00:00" && event.s("strTimestamp") != null
            val game = Game(
                id, league, league.name, null, start, GameState.PRE,
                if (status in DB_NOT_STARTED) "" else status,
                if (pair) side(home, "idHomeTeam", "intHomeScore") else eventSide,
                if (pair) side(away, "idAwayTeam", "intAwayScore") else eventSide,
                emptyList(),
                if (pair) null else Race(name, RaceSession.RACE, setOf(normTeam(name)), order),
                timed = timed,
                stateConfirmed = status.isNotBlank() && status !in DB_NOT_STARTED,
            )
            game.copy(state = when {
                status in DB_DONE || (if (timed) now > usualEnd(game) else now > start + 86_400_000L) -> GameState.POST
                status !in DB_NOT_STARTED -> GameState.IN
                timed && now >= start -> GameState.IN
                else -> GameState.PRE
            })
        }.getOrNull()
    }

private val DB_COMMON = setOf("final", "finals", "round", "championship", "world", "darts", "boxing")

fun sdbMatch(text: String, game: Game): Int? {
    val darts = game.league.sport == Sport.DARTS
    val normalized = " ${normTeam(if (darts) org.imdtv.iptvtv.data.search.foldForDarts(text) else text)} "
    if (darts) {
        if (!normalized.contains(" darts ")) return null
        val event = " ${normTeam(org.imdtv.iptvtv.data.search.foldForDarts(game.home.name))} "
        val named = event.split(' ').any { it.length >= 4 && it.toIntOrNull() == null && it !in DB_COMMON && normalized.contains(" $it ") }
        val championship = event.contains(" world ") && event.contains(" championship ") && normalized.contains(" world championship ")
        return if (named || championship) 0 else null
    }
    if (game.league.sdbWords.orEmpty().none { normalized.contains(" $it ") }) return null
    return if (normTeam(game.home.name).split(' ').any {
            it.length >= 4 && it.toIntOrNull() == null && it !in DB_COMMON && normalized.contains(" $it ")
        }) 0 else 1
}

/** Jolpica's driver standings → each driver's current team (the last one listed). */
fun parseDriverTeams(root: JsonElement): List<DriverTeam> = root.o("MRData").o("StandingsTable").first("StandingsLists").a("DriverStandings").mapNotNull { x ->
    val d = x.o("Driver")
    DriverTeam("${d.s("givenName").orEmpty()} ${d.s("familyName") ?: return@mapNotNull null}".trim(), d.s("code").orEmpty(), d.s("permanentNumber"),
        x.a("Constructors").lastOrNull().s("name") ?: return@mapNotNull null, x.s("points").orEmpty())
}

private val TEAM_ALIASES = mapOf("rb" to "racing bulls", "visa cash app rb" to "racing bulls", "kick sauber" to "sauber")
/** "Haas F1 Team" (Jolpica) and "Haas" (ESPN) are the same team. */
fun sameTeam(a: String, b: String): Boolean {
    fun n(s: String) = normTeam(s).removeSuffix(" f1 team").removeSuffix(" team").let { TEAM_ALIASES[it] ?: it }
    return n(a) == n(b)
}

/** The ESPN driver [d] in Jolpica's list: same surname (accents aside), and the first name too when two share it. */
fun driverTeam(d: Driver, teams: List<DriverTeam>): DriverTeam? {
    val name = normTeam(d.name)
    return teams.filter { name.endsWith(normTeam(it.name).substringAfterLast(' ')) }.let { m -> m.singleOrNull() ?: m.find { normTeam(it.name) == name } }
}

private val F1_WORDS = listOf("formula 1", "formula one", "f1", "grand prix")
private val SESSION_WORDS = mapOf(
    RaceSession.FP1 to listOf("practice 1", "first practice", "fp1", "practice one"), RaceSession.FP2 to listOf("practice 2", "second practice", "fp2", "practice two"),
    RaceSession.FP3 to listOf("practice 3", "third practice", "fp3", "practice three"),
    RaceSession.SPRINT_QUALIFYING to listOf("sprint qualifying", "sprint shootout"), RaceSession.SPRINT to listOf("sprint"),
    RaceSession.QUALIFYING to listOf("qualifying"), RaceSession.RACE to listOf("race"))

/**
 * How well [text] names the session: null = not F1 at this place, or another session; 0 = this session; 1 = the weekend only
 * ("Formula 1: Qatar Grand Prix"). The longest session words win ("Sprint Qualifying" isn't the sprint); "race" only when no other.
 */
fun raceMatch(text: String, r: Race): Int? {
    val t = " ${normTeam(text)} "
    if (F1_WORDS.none { t.contains(" $it ") } || r.place.none { t.contains(" $it ") }) return null
    val found = SESSION_WORDS.mapValues { (_, ws) -> ws.filter { t.contains(" $it ") }.maxOfOrNull { it.length } ?: 0 }.filterValues { it > 0 }
    val named = found.filterKeys { it != RaceSession.RACE }.maxByOrNull { it.value }?.key ?: RaceSession.RACE.takeIf { it in found }
    return when (named) { null -> 1; r.session -> 0; else -> null }
}

/** ESPN marks a level game settled on penalties W or L ("1-1 L"); football counts it as a draw (#68). */
internal fun formResult(result: String, score: String): String =
    score.split('-').map { it.trim() }.let { if (it.size == 2 && it[0].isNotEmpty() && it[0] == it[1]) "D" else result }

fun parseSummary(root: JsonElement, league: League): Match {
    val header = root.o("header")
    val comp = header.first("competitions")
    val hl = header.o("league")
    val game = runCatching { game(header ?: JsonObject(emptyMap()), comp, league, hl.s("name") ?: league.name, hl.first("logos").s("href")) }.getOrNull()
    val sides = comp.a("competitors").mapNotNull { side(it) }
    val forms = root.a("lastFiveGames").associate { f ->
        f.o("team").s("id") to f.a("events").mapNotNull { e ->
            FormGame(formResult(e.s("gameResult") ?: return@mapNotNull null, e.s("score").orEmpty()), e.s("score").orEmpty(), e.o("opponent").s("displayName").orEmpty(),
                e.s("atVs").orEmpty(), e.s("leagueAbbreviation").orEmpty(), time(e.s("gameDate")) ?: 0)
        }
    }
    val rosters = root.a("rosters").associateBy { it.o("team").s("id") }
    val teams = sides.map { side ->
        val r = rosters[side.id]
        val players = r.a("roster").mapNotNull { p ->
            Player(p.s("jersey").orEmpty(), p.o("athlete").s("shortName") ?: p.o("athlete").s("displayName") ?: return@mapNotNull null,
                p.o("position").s("abbreviation").orEmpty(), p.s("starter") == "true", p.s("formationPlace")?.toIntOrNull() ?: 0,
                p.s("subbedIn") == "true", p.s("subbedOut") == "true")
        }
        TeamSheet(side, r.s("formation")?.takeIf { it.isNotBlank() }, players.filter { it.starter }, players.filter { !it.starter }, forms[side.id].orEmpty())
    }
    val box = root.o("boxscore").a("teams")
    val byTeam = box.associate { it.o("team").s("id") to it.a("statistics").associate { s -> (s.s("label") ?: "") to (s.s("displayValue") ?: "") } }
    val home = byTeam[sides.getOrNull(0)?.id].orEmpty(); val away = byTeam[sides.getOrNull(1)?.id].orEmpty()
    val stats = home.keys.filter { it.isNotEmpty() && it in away }.map { StatLine(it, home.getValue(it), away.getValue(it)) }
    val venue = root.o("gameInfo").o("venue").s("fullName")
    return Match(game, teams, stats, venue, parseKeyEvents(root))
}

fun parseStandings(root: JsonElement): List<Table> = root.a("children").ifEmpty { listOf(root) }.mapNotNull { child ->
    val entries = child.o("standings").a("entries")
    if (entries.isEmpty()) return@mapNotNull null
    val abbr = HashMap<String, String>()
    val rows = entries.mapNotNull { e ->
        val team = side(e) ?: return@mapNotNull null
        e.a("stats").forEach { st -> val n = st.s("name") ?: return@forEach; st.s("abbreviation")?.let { abbr.putIfAbsent(n, it) } }
        val st = e.a("stats").associate { (it.s("name") ?: "") to (it.s("displayValue") ?: "") }
        // NBA/NFL have no rank: their playoff seed orders the conference.
        TableRow((st["rank"] ?: st["playoffSeed"])?.toIntOrNull() ?: 0, team, st, hex(e.o("note").s("color")?.trimStart('#')))
    }.sortedBy { if (it.rank == 0) Int.MAX_VALUE else it.rank }
    Table(child.s("name") ?: root.s("name").orEmpty(), rows, abbr)
}

fun parseTeams(root: JsonElement): List<Side> = root.first("sports").first("leagues").a("teams").mapNotNull { side(it.o("team") ?: return@mapNotNull null) }

/**
 * When a finished game most likely ended: kick-off plus the sport's usual length with breaks.
 * shortcut: ESPN's feeds give no end time; a long game (extra time, a rain delay) loses Where to watch early — record when POST is first seen if that matters.
 */
fun usualEnd(g: Game): Long = g.start + 60_000L * if (g.race != null && g.league.sdb && g.league.sport != Sport.DARTS) {
    120 // Preserve the existing duration of single-event TheSportsDB cards, independently of F1 sessions.
} else when (g.race?.session.takeIf { g.isF1 }) {
    RaceSession.RACE -> 120; RaceSession.SPRINT -> 45; null -> when (g.league.sport) {
        Sport.FOOTBALL -> 115; Sport.AMERICAN_FOOTBALL -> 195; Sport.BASKETBALL, Sport.HOCKEY -> 150
        Sport.TENNIS -> 180; Sport.F1 -> 120
        Sport.BOXING -> 240; Sport.DARTS -> 240; Sport.HANDBALL -> 100
        Sport.GOLF, Sport.CYCLING, Sport.SNOOKER -> 240
        Sport.RUGBY_UNION, Sport.RUGBY_LEAGUE -> 120
    }
    else -> 60 // practice and qualifying
}

// --- Order and matching (pure, unit-tested). ---

/** Favourites panel: games of a favourite team first, then the followed leagues'; live before upcoming before finished, then by kick-off. */
/** [teamResults] false: a favourite team's finished game is not a favourite (only its followed league can keep it up top). */
fun favouritesFirst(games: List<Game>, teams: Set<String>, leagues: Set<String>, teamResults: Boolean = true): Pair<List<Game>, List<Game>> {
    val teamKeys = teams.map(::favouriteTeamKey).toSet()
    val fav = games.filter { g -> (teamKeys.any(g::has) && (teamResults || g.state != GameState.POST)) || g.league.id in leagues }
        .sortedWith(compareBy<Game>({ g -> if (teamKeys.any(g::has)) 0 else 1 }, { when (it.state) { GameState.IN -> 0; GameState.PRE -> 1; GameState.POST -> 2 } }, { it.start }))
    val ids = fav.map { it.id }.toSet()
    return fav to games.filter { it.id !in ids }.sortedBy { it.start }
}

private val depthOf = listOf("G" to 0, "CD" to 1, "CB" to 1, "LB" to 1, "RB" to 1, "SW" to 1, "D" to 1, "LWB" to 2, "RWB" to 2, "DM" to 2,
    "CM" to 3, "LM" to 3, "RM" to 3, "M" to 3, "AM" to 4, "LW" to 4, "RW" to 4, "CF" to 5, "F" to 5, "ST" to 5)

/**
 * Before kick-off ESPN gives only "D"/"M"/"F", so side and depth come from the formation place, which follows the usual
 * numbering (checked against full positions after a game): 2 right-back, 3 left-back, 5/6 right/left centre-back,
 * 4/8 the deeper midfielders (left/right), 7/11 right/left wide, 9/10 the front.
 */
private val PLACE_SIDE = mapOf(2 to 2, 3 to -2, 4 to -1, 5 to 1, 6 to -1, 7 to 2, 8 to 1, 9 to 0, 10 to 0, 11 to -2)
private fun generic(pos: String) = pos == "D" || pos == "M" || pos == "F"

private fun depth(p: Player): Int {
    val d = depthOf.firstOrNull { p.position.substringBefore('-') == it.first }?.second ?: 3
    // A generic midfielder at 7, 10 or 11 is the attacking line in a 4-2-3-1 (one midfield line either way in 4-3-3 / 4-4-2).
    return if (p.position == "M" && p.place in setOf(7, 10, 11)) 4 else d
}

/** Wide (LB, LM, RW...) ±2, inside (CD-L, AM-R...) ±1, centre 0: left of the team to its right. */
private fun lateral(p: Player): Int {
    val pos = p.position
    return when {
        generic(pos) -> PLACE_SIDE[p.place] ?: 0
        pos.endsWith("-L") -> -1
        pos.endsWith("-R") -> 1
        pos.startsWith("L") && pos.length > 1 -> -2
        pos.startsWith("R") && pos.length > 1 -> 2
        else -> 0
    }
}

/**
 * Starters in formation lines, keeper first, each line ordered from the team's left to its right.
 * Lines come from sorting starters by position depth and cutting them by the formation's line sizes ("4-2-3-1").
 */
fun lineup(formation: String?, starters: List<Player>): List<List<Player>> {
    if (starters.isEmpty()) return emptyList()
    val sorted = starters.sortedWith(compareBy({ depth(it) }, { it.place }))
    val sizes = formation?.split('-')?.mapNotNull { it.trim().toIntOrNull() }.orEmpty()
    val keeper = sorted.take(1)
    val rest = sorted.drop(1)
    val lines = if (sizes.sum() == rest.size) {
        var at = 0
        sizes.map { n -> rest.subList(at, at + n).also { at += n } }
    } else rest.groupBy { depth(it) }.toSortedMap().values.toList() // formation missing or odd: one line per depth
    return listOf(keeper) + lines.map { line -> line.sortedWith(compareBy({ lateral(it) }, { it.place })) }
}

private val ALIASES = mapOf(
    "manchester united" to listOf("man utd", "man united"), "manchester city" to listOf("man city"),
    "tottenham hotspur" to listOf("spurs", "tottenham"), "wolverhampton wanderers" to listOf("wolves"),
    "brighton & hove albion" to listOf("brighton"), "nottingham forest" to listOf("nott'm forest", "forest"),
    "paris saint-germain" to listOf("psg", "paris sg"), "internazionale" to listOf("inter milan", "inter"),
    "afc bournemouth" to listOf("bournemouth"), "west ham united" to listOf("west ham"), "newcastle united" to listOf("newcastle"),
    "sheffield united" to listOf("sheff utd"), "sheffield wednesday" to listOf("sheff wed"), "queens park rangers" to listOf("qpr"),
    "west bromwich albion" to listOf("west brom"), "bayern munich" to listOf("bayern"), "borussia dortmund" to listOf("dortmund"),
)

/** Lower case, no accents, no "&"/"FC"/"AFC" and no punctuation: how team names are compared with programme titles. */
private val TEAM_MARKS = Regex("\\p{M}+")
private val TEAM_NOT_NAME = Regex("[^a-z0-9' ]")
fun normTeam(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(TEAM_MARKS, "")
    .replace("&", " and ").replace(TEAM_NOT_NAME, " ").split(' ').filter { it.isNotEmpty() && it != "fc" && it != "afc" && it != "cf" }.joinToString(" ")

/** Extra naming rules are opt-in so other competitions retain their matching behaviour. */
fun regionalTvNames(l: League) = l.id in setOf("soccer/ger.3", "soccer/cro.1", "soccer/bih.1")
private fun regionalNorm(s: String) = normTeam(org.imdtv.iptvtv.data.search.foldForSports(s))
private val CLUB_PREFIXES = setOf("nk", "fk", "hnk", "gnk", "tsv", "sv", "fc", "sc", "vfl", "vfb", "1", "cf", "afc")
private fun clubName(s: String) = regionalNorm(s).split(' ').dropWhile { it in CLUB_PREFIXES }.joinToString(" ")
private val REGIONAL_ALIASES = listOf(
    "1860 M\u00fcnchen|TSV 1860|1860 Munich|1860 Munchen", "Dynamo Dresden|SG Dynamo Dresden", "Hansa Rostock|FC Hansa Rostock",
    "Energie Cottbus|FC Energie Cottbus", "Rot-Weiss Essen|Rot Weiss Essen|Rot-Wei\u00df Essen|RW Essen|RWE",
    "Arminia Bielefeld|DSC Arminia Bielefeld", "Preu\u00dfen M\u00fcnster|Preussen Muenster|Preussen Munster|SC Preu\u00dfen M\u00fcnster",
    "Erzgebirge Aue|FC Erzgebirge Aue", "Waldhof Mannheim|SV Waldhof Mannheim", "Saarbr\u00fccken|1. FC Saarbr\u00fccken|Saarbrucken",
    "Ingolstadt|FC Ingolstadt 04", "Osnabr\u00fcck|VfL Osnabr\u00fcck|Osnabruck", "Unterhaching|SpVgg Unterhaching",
    "Viktoria K\u00f6ln|FC Viktoria K\u00f6ln|Viktoria Koeln|Viktoria Koln", "Sandhausen|SV Sandhausen", "Verl|SC Verl",
    "Wehen Wiesbaden|SV Wehen Wiesbaden", "Dinamo Zagreb|GNK Dinamo Zagreb|Dinamo", "Hajduk Split|HNK Hajduk Split|Hajduk",
    "Rijeka|HNK Rijeka", "Osijek|NK Osijek", "Lokomotiva|NK Lokomotiva Zagreb|Lokomotiva Zagreb",
    "Slaven Belupo|NK Slaven Belupo", "Istra 1961|NK Istra 1961", "Vara\u017edin|NK Vara\u017edin", "Gorica|HNK Gorica", "\u0160ibenik|HNK \u0160ibenik",
    "\u017deljezni\u010dar|FK \u017deljezni\u010dar|Zeljeznicar Sarajevo", "Sarajevo|FK Sarajevo", "Zrinjski Mostar|H\u0160K Zrinjski Mostar|Zrinjski",
    "Borac Banja Luka|FK Borac Banja Luka", "Vele\u017e Mostar|FK Vele\u017e Mostar|Velez", "\u0160iroki Brijeg|NK \u0160iroki Brijeg|Siroki",
    "Posu\u0161je|H\u0160K Posu\u0161je", "Sloga Doboj|FK Sloga Doboj", "Igman Konjic|FK Igman Konjic", "GO\u0160K Gabela|NK GO\u0160K Gabela",
    "Radnik Bijeljina|FK Radnik Bijeljina", "Sloboda Tuzla|FK Sloboda Tuzla"
).map { row -> row.split('|') }

/** The names a team may go by in a programme title, normalised. */
private fun legacyTeamNames(side: Side): Set<String> = (listOf(side.name, side.short) + euroLeagueAliases(side) + ALIASES[side.name.lowercase()].orEmpty()).map(::normTeam)
    .let { n -> n + n.mapNotNull { it.substringAfterLast(' ', "").takeIf { w -> w.length >= 4 && w !in GENERIC_TEAM_WORDS } } } // "CSU Craiova" → "craiova"
    .filter { it.length >= 3 }.toSet()

fun teamNames(side: Side, regional: Boolean = false, basketball: Boolean = false): Set<String> {
    if (basketball) return legacyTeamNames(side) + basketballAliases(side).map(::normTeam).filter { it.length >= 3 }
    if (!regional) return legacyTeamNames(side)
    val source = listOf(side.name, side.short)
    val aliases = REGIONAL_ALIASES.filter { group -> group.any { alias -> source.any { clubName(it) == clubName(alias) } } }.flatten()
    val names = (source + aliases).flatMap { listOf(regionalNorm(it), normTeam(it)) }
    val cores = names.map { it.split(' ').dropWhile { word -> word in CLUB_PREFIXES }.joinToString(" ") }
    return (names + cores + cores.mapNotNull { it.split(' ').firstOrNull()?.takeIf { w -> w.length >= 4 && w !in CLUB_PREFIXES && (w !in GENERIC_TEAM_WORDS || w == "dinamo") } } +
        cores.mapNotNull { it.substringAfterLast(' ', "").takeIf { w -> w.length >= 4 && w !in GENERIC_TEAM_WORDS && w !in CLUB_PREFIXES } })
        .filter { it.length >= 3 && it !in CLUB_PREFIXES }.toSet()
}

/** Last words many clubs share: on their own they'd name the wrong team ("Leeds United" isn't any "... United"). */
private val GENERIC_TEAM_WORDS = setOf("united", "city", "town", "county", "albion", "rovers", "wanderers", "athletic", "rangers",
    "hotspur", "wednesday", "forest", "sporting", "club", "milan", "real", "athletico", "atletico", "olympique", "dynamo", "dinamo")

/** A programme title names both teams (whole words). */
fun titleNamesGame(title: String, home: Side, away: Side): Boolean = gameMatch(title, home, away) != null

// After normTeam ("-", "@", ":" are spaces by then): what may stand between two team names in a fixture.
private val VERSUS = setOf("", "v", "vs", "versus", "x", "at", "gegen", "contra", "contre")

/**
 * How well [text] names the game: null = not both teams; 0 = as a fixture ("Arsenal v Dortmund", either order) and the
 * only fixture named; 1 = both teams loosely, or among several fixtures (a goals show listing the night's games).
 */
fun gameMatch(text: String, home: Side, away: Side, regional: Boolean = false, basketball: Boolean = false): Int? {
    if (basketball && Regex("\\b(hajduk|football|soccer|nogomet|fudbal)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null
    val t = " ${if (regional) regionalNorm(text) else normTeam(text)} "
    val h = teamNames(home, regional, basketball).filter { t.contains(" $it ") }
    val a = teamNames(away, regional, basketball).filter { t.contains(" $it ") }
    if (h.isEmpty() || a.isEmpty()) return null
    // Up to two words between "v" and [y]: [y] may be the club's last word only ("Brighton vs Universitatea Craiova").
    fun pair(x: String, y: String) = Regex(" ${Regex.escape(x)} (\\S* )?((\\S+ ){0,2})${Regex.escape(y)} ").findAll(t)
        .any { m -> m.groupValues[1].trim().let { it in VERSUS && (it.isNotEmpty() || m.groupValues[2].isEmpty()) } }
    val fixture = h.any { x -> a.any { y -> pair(x, y) || pair(y, x) } }
    val fixtures = Regex(" (v|vs|versus) ").findAll(t).count()
    return if (fixture && fixtures <= 1) 0 else 1
}

// --- Network + cache. ---

private val DAY = DateTimeFormatter.BASIC_ISO_DATE
private const val ESPN_API = "https://site.api.espn.com"
private const val ESPN_WEB = "https://site.web.api.espn.com"
private val USER_AGENT = "AstraGlass2/${org.imdtv.iptvtv.BuildConfig.VERSION_NAME} (Android)"
private const val SDB = "https://www.thesportsdb.com/api/v1/json/123"

internal class RequestLimit(private val max: Int = 8, private val windowMs: Long = 60_000) {
    private val asked = java.util.ArrayDeque<Long>()
    @Volatile var until = 0L
        private set

    @Synchronized fun take(now: Long): Boolean {
        while (asked.isNotEmpty() && asked.first() <= now - windowMs) asked.removeFirst()
        if (now < until) return false
        if (asked.size >= max) {
            until = asked.first() + windowMs + 1
            return false
        }
        asked.addLast(now)
        return true
    }

    @Synchronized fun refused(now: Long, seconds: Long) {
        until = maxOf(until, now + seconds * 1000)
    }
}

internal fun sdbMaxAge(games: List<Game>?, day: LocalDate, today: LocalDate): Long = when {
    games == null -> 0L
    day < today.minusDays(1) -> Long.MAX_VALUE
    day > today || games.all { it.state == GameState.POST && it.detail in DB_DONE } -> 6 * 3_600_000L
    else -> 30 * 60_000L
}

internal fun sdbMayPlay(next: JsonElement, day: LocalDate): Boolean =
    next.a("events").any { event ->
        event.s("dateEvent")?.let { date ->
            runCatching { LocalDate.parse(date) <= day.plusDays(3) }.getOrDefault(true)
        } ?: true
    }

internal fun sdbRounds(day: JsonElement): List<Pair<String, String>> =
    day.a("events").takeIf { it.size >= 3 }.orEmpty().mapNotNull { event ->
        val round = event.s("intRound")?.takeIf { it.isNotEmpty() && it != "0" }
        val season = event.s("strSeason")?.takeIf { it.isNotEmpty() }
        if (round == null || season == null) null else round to season
    }.distinct()

internal fun roundPerEvent(rounds: List<Pair<String, String>>) = rounds.size >= 3

private const val SDB_MORE_CARDS = 4

class EspnClient(private val http: OkHttpClient, private val json: Json, private val cacheDir: File) {
    private val site = "$ESPN_WEB/apis/site/v2/sports"
    private val sdbLimit = RequestLimit()

    /** The URL's body, cached per URL; on failure the last good copy (stale), else the error. */
    /** [cacheOnly]: the last saved answer (stale), no network; throws when there is none. */
    private suspend fun get(url: String, cacheOnly: Boolean = false, maxAgeMs: Long = 0): Fetched<JsonElement> = withContext(Dispatchers.IO) {
        val file = File(cacheDir, "%08x".format(url.hashCode()) + ".json")
        try {
            if (cacheOnly) throw java.io.IOException("cache only")
            val saved = file.lastModified()
            if (saved > 0 && System.currentTimeMillis() - saved < maxAgeMs) return@withContext Fetched(json.parseToJsonElement(file.readText()), saved, false)
            val sdb = url.startsWith(SDB)
            val now = System.currentTimeMillis()
            if (sdb && !sdbLimit.take(now)) throw java.io.IOException("request limit")
            fun ask(u: String) = http.newCall(Request.Builder().url(u).header("User-Agent", USER_AGENT).build()).execute()
            // ESPN may refuse VPN addresses on either host; retry the same path on the other host on 403.
            val other = when {
                url.startsWith("$ESPN_WEB/") -> ESPN_API + url.removePrefix(ESPN_WEB)
                url.startsWith("$ESPN_API/") -> ESPN_WEB + url.removePrefix(ESPN_API)
                else -> null
            }
            val body = ask(url).let { r -> if (r.code == 403 && other != null) { r.close(); ask(other) } else r }.use { r ->
                if (r.code == 429 && sdb) sdbLimit.refused(now, r.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 600) ?: 120)
                if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                r.body!!.string()
            }
            val parsed = json.parseToJsonElement(body)
            cacheDir.mkdirs(); file.writeText(body)
            Fetched(parsed, System.currentTimeMillis(), false)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (!file.exists()) throw e
            Fetched(json.parseToJsonElement(file.readText()), file.lastModified(), true)
        }
    }

    /** One day's games of [leagues], fetched in parallel; a league that fails (and has no cache) is left out. Null = all failed. */
    // shortcut: ESPN's dates= is its own (US Eastern) day, so a US game after midnight UK shows on the day before; ranges 400 on some sports
    /** [cacheOnly]: the last saved answers only, to show at once while the network answers. */
    suspend fun day(leagues: List<League>, day: LocalDate, cacheOnly: Boolean = false): Fetched<List<Game>>? = coroutineScope {
        val maxAge = if (day < LocalDate.now().minusDays(1)) Long.MAX_VALUE else 0L
        val parts = leagues.map { l ->
            async {
                runCatching {
                    if (l.id == "racing/f1") get("$site/${l.sport.key}/${l.slug}/scoreboard?dates=${DAY.format(day)}", cacheOnly, maxAge).let { f ->
                        // The weekend comes whole: keep the sessions on this (local) day.
                        Fetched(parseRacing(f.value, l).filter { java.time.Instant.ofEpochMilli(it.start).atZone(java.time.ZoneId.systemDefault()).toLocalDate() == day }, f.updatedAt, f.stale)
                    } else if (l.sdb) sdbDay(l, day, cacheOnly)
                    else get("$site/${l.sport.key}/${l.slug}/scoreboard?dates=${DAY.format(day)}", cacheOnly, maxAge).let { Fetched(if (l.sport == Sport.TENNIS) parseTennis(it.value, l, day) else parseScoreboard(it.value, l), it.updatedAt, it.stale) }
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
        if (parts.isEmpty()) null else Fetched(deduplicateTennis(parts.flatMap { it.value }), parts.minOf { it.updatedAt }, parts.any { it.stale })
    }

    private suspend fun sdbDay(league: League, day: LocalDate, cacheOnly: Boolean): Fetched<List<Game>> {
        val url = "$SDB/eventsday.php?d=$day&l=${league.slug}"
        val today = LocalDate.now()
        val saved = runCatching { get(url, cacheOnly = true) }.getOrNull()?.let { parseSportsDb(it.value, league) }
        if (!cacheOnly && day > today && saved.isNullOrEmpty()) {
            val next = runCatching { get("$SDB/eventsnextleague.php?id=${league.slug}", maxAgeMs = 12 * 3_600_000L) }.getOrNull()
            if (next != null && !next.stale && !sdbMayPlay(next.value, day)) return Fetched(emptyList(), next.updatedAt, false)
        }
        val age = sdbMaxAge(saved, day, today)
        val fetched = get(url, cacheOnly, age)
        suspend fun round(number: Any, season: String) =
            runCatching { get("$SDB/eventsround.php?id=${league.slug}&r=$number&s=$season", cacheOnly, age) }
                .getOrNull()?.value.a("events").filter { it.s("dateEvent") == day.toString() }
        val full = sdbRounds(fetched.value)
        val extraEvents = if (!roundPerEvent(full) || full.any { it.first.toIntOrNull() == null }) {
            full.flatMap { (number, season) -> round(number, season) }
        } else {
            val known = full.mapNotNull { it.first.toIntOrNull() }
            fun numbers(from: Int, step: Int) = generateSequence(from + step) { it + step }.take(SDB_MORE_CARDS)
            val found = ((known.min()..known.max()) - known.toSet()).take(SDB_MORE_CARDS)
                .flatMap { round(it, full.first().second) }.toMutableList()
            for (sequence in listOf(numbers(known.max(), 1), numbers(known.min(), -1))) {
                for (number in sequence) {
                    val cards = if (number > 0) round(number, full.first().second) else emptyList()
                    if (cards.isEmpty()) break
                    found += cards
                }
            }
            found
        }
        val events = JsonArray(fetched.value.a("events") + extraEvents)
        return Fetched(parseSportsDb(JsonObject(mapOf("events" to events)), league).distinctBy { it.id }, fetched.updatedAt, fetched.stale)
    }

    suspend fun match(g: Game): Fetched<Match> {
        if (g.tennis != null) {
            val date = Instant.ofEpochMilli(g.start).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val fresh = day(listOf(g.league), date) ?: throw java.io.IOException("No tennis scoreboard")
            val updated = fresh.value.find { it.id == g.id } ?: throw java.io.IOException("Tennis match missing")
            return Fetched(Match(updated, emptyList(), emptyList(), updated.tennis?.court), fresh.updatedAt, fresh.stale)
        }
        if (g.league.sdb) {
            val date = Instant.ofEpochMilli(g.start).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val fresh = day(listOf(g.league), date) ?: throw java.io.IOException("No SportsDB scoreboard")
            val updated = fresh.value.find { it.id == g.id } ?: throw java.io.IOException("SportsDB event missing")
            return Fetched(Match(updated, emptyList(), emptyList(), null), fresh.updatedAt, fresh.stale)
        }
        return get("$site/${g.league.sport.key}/${g.league.slug}/summary?event=${g.id}").let { Fetched(parseSummary(it.value, g.league), it.updatedAt, it.stale) }
    }

    suspend fun standings(l: League): Fetched<List<Table>> =
        get("$ESPN_WEB/apis/v2/sports/${l.sport.key}/${l.slug}/standings", maxAgeMs = 15 * 60_000L).let { Fetched(parseStandings(it.value), it.updatedAt, it.stale) }

    suspend fun teams(l: League): List<Side> =
        if (l.sport == Sport.TENNIS || l.sdb) emptyList() else parseTeams(get("$site/${l.sport.key}/${l.slug}/teams", maxAgeMs = 24 * 3_600_000L).value)

    /** F1 drivers' teams (Jolpica, the open Ergast successor), cached like the rest. */
    suspend fun driverTeams(): List<DriverTeam> = parseDriverTeams(get("https://api.jolpi.ca/ergast/f1/current/driverStandings.json", maxAgeMs = 12 * 3_600_000L).value)
}

/** ESPN's image resizer: badges come as 500 px PNGs; the screens draw them at ~40 dp. */
fun smallLogo(url: String?, px: Int = 96): String? = url?.let {
    val path = it.substringAfter("https://a.espncdn.com", "")
    if (path.startsWith("/i/")) "https://a.espncdn.com/combiner/i?img=$path&w=$px&h=$px" else it
}
