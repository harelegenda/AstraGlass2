import { parseHTML } from "npm:linkedom@0.18.12";
import {
  COMPETITIONS, type AdapterResult, type CompetitionId, type Feed, type Game, type Standing, type Team, gameKey,
  object, text, validGame, validRows, validStanding,
} from "./types.ts";

const ABA = "https://www.aba-liga.com";
const ABA2 = "https://druga.aba-liga.com";
const FIBA = "https://www.fiba.basketball/en/events/fiba-basketball-world-cup-2027-european-qualifiers";
const EURO = "https://www.fiba.basketball/en/events/fiba-eurobasket-2029-pre-qualifiers";
const BCL = "https://www.championsleague.basketball/en";
const ESPN = "https://site.api.espn.com/apis/site/v2/sports/basketball/fiba/scoreboard";
const clean = (v: string | null | undefined) => (v ?? "").replace(/\s+/g, " ").trim();
const integer = (v: unknown): number | null => /^\d+$/.test(text(v)) && Number.isSafeInteger(Number(v)) ? Number(v) : null;
function makeTeam(value: unknown): Team | null {
  if (typeof value === "string") value = { name: value };
  const t = object(value);
  const name = text(t.displayName || t.name || t.officialName);
  if (!name) return null;
  return { id: text(t.id || t.code || t.countryCode) || name.toLowerCase().normalize("NFKD")
    .replace(/[\u0300-\u036f]/g, "").replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, ""), name,
    short: text(t.shortName || t.short) || name, abbr: text(t.abbreviation || t.code || t.abbr) || undefined };
}

async function fetchText(url: string, signal: AbortSignal): Promise<string> {
  const response = await fetch(url, { signal, headers: { Accept: "text/html, application/json" } });
  if (!response.ok) { await response.body?.cancel(); throw new Error("Upstream unavailable"); }
  const body = await response.text();
  if (body.length > 8_000_000) throw new Error("Upstream too large");
  return body;
}
function signalFor(parent: AbortSignal): AbortSignal {
  return AbortSignal.any([parent, AbortSignal.timeout(4000)]);
}
// A Genius game ID is unrelated to the ABA/FIBA match ID. Accept only an explicit
// trusted link/embed; never infer it from a match number or a bare numeric field.
export function liveStatsId(html: string): string | null {
  const { document } = parseHTML(html);
  for (const el of document.querySelectorAll("a[href], iframe[src], embed[src]")) {
    const value = el.getAttribute("href") || el.getAttribute("src") || "";
    try {
      const url = new URL(value, ABA);
      if (url.protocol !== "https:" || !/(^|\.)(fibalivestats\.com|geniussports\.com)$/.test(url.hostname)) continue;
      if (url.username || url.password || url.port) continue;
      const match = url.pathname.match(/^\/u\/[A-Za-z0-9_-]+\/(\d+)(?:\/|$)/);
      if (match) return match[1];
    } catch { /* malformed link */ }
  }
  return null;
}

// ABA labels local arena time as CET even during summer. Resolve the explicit
// date AND clock in Europe/Belgrade (including DST), never a date range/midnight.
function abaTime(value: string): number | null {
  const m = value.match(/\b(\d{2})\.(\d{2})\.(\d{4})\.?\s+(\d{2}):(\d{2})(?:\s+(?:CET|CEST|Local time))?\b/);
  if (!m || /\d{2}\.\d{2}\.\d{4}\.?\s*-/.test(value)) return null;
  const [, day, month, year, hour, minute] = m;
  const target = `${year}-${month}-${day} ${hour}:${minute}`;
  const utc = Date.UTC(+year, +month - 1, +day, +hour, +minute);
  const formatter = new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Belgrade",
    year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  const candidates = [utc - 3600000, utc - 7200000].filter(epoch => {
    const parts = Object.fromEntries(formatter.formatToParts(epoch).map(p => [p.type, p.value]));
    return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}` === target;
  });
  return candidates.length === 1 ? candidates[0] : null;
}
function confirmedTime(value: unknown): number | null {
  // Reject date-only and timezone-less values; no server timezone assumptions.
  if (typeof value === "number" && Number.isSafeInteger(value) && value > 1e12 && value < 8.64e15) return value;
  if (typeof value !== "string" || !/^\d{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d(?:\.\d+)?)?(?:Z|[+-]\d\d:\d\d)$/.test(value)) return null;
  const epoch = Date.parse(value);
  return Number.isFinite(epoch) && epoch > 0 ? epoch : null;
}

function abaGames(html: string, competitionId: CompetitionId, matchPages: Record<string, string>): Game[] {
  const { document } = parseHTML(html);
  const games = new Map<string, Game>();
  for (const row of document.querySelectorAll("table.league_calendar_table tbody tr")) {
    const cells = row.querySelectorAll("td");
    const link = cells[0]?.querySelector(".hidden-xs a[href*='/match/']");
    const match = link?.getAttribute("href")?.match(/\/match\/(\d+)\/(\d+)\/(\d+)\//);
    const names = clean(link?.textContent).split(/\s+:\s+/);
    const clock = clean(cells[2]?.textContent);
    const start = /\b00:00\b/.test(clock) ? null : abaTime(clock);
    if (!match || names.length !== 2 || start === null) continue;
    const score = clean(cells[1]?.textContent).match(/^(\d+)\s*:\s*(\d+)$/);
    const live = !!row.querySelector(".live, .inprogress, [data-status='IN']");
    const g: Game = { competitionId, gameId: `${competitionId === "basketball/aba" ? "aba" : "aba2"}-${match[2]}-${match[3]}-${match[1]}`,
      startEpochMillis: start, status: live ? "IN" : score ? "POST" : "PRE",
      statusDetail: live ? "LIVE" : score ? "FT" : "", homeTeam: makeTeam(names[0])!, awayTeam: makeTeam(names[1])!,
      homeScore: score ? +score[1] : null, awayScore: score ? +score[2] : null,
      liveStatsGameId: liveStatsId(row.outerHTML), periods: [] };
    if (validGame(g)) {
      games.set(g.gameId, g);
      matchPages[g.gameId] = new URL(link!.getAttribute("href")!, competitionId === "basketball/aba" ? ABA : ABA2).href;
    }
  }
  return [...games.values()];
}
function abaStandings(html: string, competitionId: CompetitionId): Standing[] {
  const { document } = parseHTML(html);
  const rows: Standing[] = [];
  let group = competitionId === "basketball/aba" ? "ABA Liga" : "ABA League 2";
  for (const node of document.querySelectorAll("h2, table.league_standings_table")) {
    if (node.tagName === "H2") { group = clean(node.textContent); continue; }
    for (const row of node.querySelectorAll("tbody tr")) {
      const cells = [...row.querySelectorAll("td")].map(c => clean(c.textContent));
      const score = cells[5]?.match(/^(\d+)\s*:\s*(\d+)$/);
      const team = makeTeam(cells[1]);
      const r = { competitionId, groupName: group, rank: integer(cells[0]), team,
        played: integer(cells[2]), wins: integer(cells[3]), losses: integer(cells[4]),
        pointsFor: score ? +score[1] : null, pointsAgainst: score ? +score[2] : null };
      if (!validStanding(r)) throw new Error("Invalid ABA standings");
      rows.push(r);
    }
  }
  return rows;
}

// Parse JSON-LD, Next hydration JSON and JSON strings inside Next flight chunks.
// No eval: scripts are data only. Changes to upstream shape fail closed.
function embeddedObjects(html: string, rootsOnly = false): Record<string, unknown>[] {
  const { document } = parseHTML(html);
  const objects: Record<string, unknown>[] = [];
  let visited = 0;
  function walk(value: unknown, depth = 0) {
    if (++visited > 150000 || depth > 60) return;
    if (Array.isArray(value)) { value.forEach(v => walk(v, depth + 1)); return; }
    if (value && typeof value === "object") {
      objects.push(object(value)); Object.values(value).forEach(v => walk(v, depth + 1));
    }
  }
  function parse(value: string) {
    try {
      const parsed: unknown = JSON.parse(value);
      if (rootsOnly) {
        if (Array.isArray(parsed)) parsed.forEach(v => { if (v && typeof v === "object") objects.push(object(v)); });
        else if (parsed && typeof parsed === "object") objects.push(object(parsed));
      } else walk(parsed);
    } catch { /* not JSON */ }
  }
  for (const script of document.querySelectorAll("script")) {
    const body = script.textContent || "";
    if (/json/i.test(script.getAttribute("type") || "") || script.id === "__NEXT_DATA__") parse(body);
    else if (body.includes("self.__next_f.push")) {
      for (const m of body.matchAll(/"(?:[^"\\]|\\.)*"/g)) {
        try {
          const decoded: unknown = JSON.parse(m[0]);
          if (typeof decoded !== "string") continue;
          parse(decoded);
          for (const line of decoded.split("\n")) {
            const start = line.search(/[\[{]/);
            if (start >= 0) parse(line.slice(start));
          }
        } catch { /* incomplete flight chunk */ }
      }
    }
  }
  return objects;
}
function fibaGames(html: string, competitionId: CompetitionId, base: string, matchPages: Record<string, string>): Game[] {
  const games = new Map<string, Game>();
  for (const row of embeddedObjects(html)) {
    const home = makeTeam(row.homeTeam || row.teamA || row.homeCompetitor);
    const away = makeTeam(row.awayTeam || row.teamB || row.awayCompetitor);
    const start = confirmedTime(row.startDate || row.startDateTime || row.dateTime || row.startEpochMillis);
    const id = text(row.gameId || row.id || row.identifier || row.url);
    const rawState = text(row.status || row.gameStatus || row.eventStatus).toUpperCase();
    const state = /^(POST|FINAL|FINISHED|ENDED|COMPLETED)$/.test(rawState) ? "POST" :
      /^(IN|LIVE|IN_PROGRESS|INPROGRESS)$/.test(rawState) ? "IN" :
      /^(PRE|SCHEDULED|NOT_STARTED|EVENTSCHEDULED|HTTPS:\/\/SCHEMA.ORG\/EVENTSCHEDULED)$/.test(rawState) ? "PRE" : null;
    if (!home || !away || start === null || !id || !state) continue;
    const game: Game = { competitionId, gameId: `${competitionId === "basketball/fiba-wc" ? "fiba" : competitionId.split("/")[1]}-${id}`, startEpochMillis: start,
      status: state, statusDetail: text(row.statusDetail) || (state === "POST" ? "FT" : ""), homeTeam: home, awayTeam: away,
      homeScore: state === "PRE" ? null : integer(row.homeScore ?? row.scoreA ?? object(row.homeTeam).score),
      awayScore: state === "PRE" ? null : integer(row.awayScore ?? row.scoreB ?? object(row.awayTeam).score),
      liveStatsGameId: liveStatsId(`<a href="${text(row.liveStatsUrl).replace(/"/g, "&quot;")}"></a>`), periods: [] };
    if (validGame(game)) {
      games.set(game.gameId, game);
      const page = safeMatchUrl(text(row.url || row.gameUrl || row.matchUrl), competitionId, base);
      if (page) matchPages[game.gameId] = page;
    }
  }
  return [...games.values()];
}
function fibaStandings(html: string, competitionId: CompetitionId): Standing[] {
  const rows = new Map<string, Standing>();
  // Group context is kept while descending through hydration objects. Never
  // compute ranks from wins/differential or mix teams from different groups.
  function walk(value: unknown, group = "", depth = 0) {
    if (depth > 60) return;
    if (Array.isArray(value)) { value.forEach(v => walk(v, group, depth + 1)); return; }
    if (!value || typeof value !== "object") return;
    const o = object(value);
    const label = text(o.groupName || object(o.group).name || (Array.isArray(o.standings) || Array.isArray(o.teams) ? o.name : ""));
    const current = label || group;
    const team = makeTeam(o.team || o.participant);
    if (team && current && (o.rank !== undefined || o.position !== undefined)) {
      const r = { competitionId, groupName: current,
        rank: integer(o.rank ?? o.position), team, played: integer(o.played ?? o.gamesPlayed),
        wins: integer(o.wins ?? o.won), losses: integer(o.losses ?? o.lost),
        pointsFor: integer(o.pointsFor ?? o.scored), pointsAgainst: integer(o.pointsAgainst ?? o.conceded) };
      if (!validStanding(r)) throw new Error("Invalid FIBA standings");
      rows.set(`${current}:${team.id}`, r);
    }
    Object.values(o).forEach(v => walk(v, current, depth + 1));
  }
  embeddedObjects(html, true).forEach(o => walk(o));
  if (!rows.size) {
    const { document } = parseHTML(html);
    let group = "";
    for (const node of document.querySelectorAll("h2, h3, h4, table")) {
      if (node.tagName !== "TABLE") {
        const label = clean(node.textContent);
        if (/^(?:Group|Gruppe)\s+[A-Z]\b/i.test(label)) group = label;
        continue;
      }
      const caption = clean(node.querySelector("caption")?.textContent);
      const label = caption || node.getAttribute("data-group-name") || group;
      if (!label) continue;
      const head = [...node.querySelectorAll("thead th, thead td")].map(c => clean(c.textContent).toLowerCase());
      const find = (...names: string[]) => head.findIndex(h => names.includes(h));
      const columns = [find("#", "pos", "rank", "position"), find("team", "teams"), find("gp", "p", "played"),
        find("w", "wins", "won"), find("l", "losses", "lost"), find("pf", "points for"), find("pa", "points against")];
      if (columns.some(i => i < 0)) continue;
      for (const row of node.querySelectorAll("tbody tr")) {
        const cells = [...row.querySelectorAll("td")].map(c => clean(c.textContent));
        const [rank, team, played, wins, losses, pf, pa] = columns.map(i => cells[i]);
        const r = { competitionId, groupName: label, rank: integer(rank), team: makeTeam(team),
          played: integer(played), wins: integer(wins), losses: integer(losses), pointsFor: integer(pf), pointsAgainst: integer(pa) };
        if (!validStanding(r)) throw new Error("Invalid FIBA table");
        rows.set(`${label}:${r.team.id}`, r);
      }
    }
  }
  return [...rows.values()];
}

function espnGames(body: string, competitionId: "basketball/fiba-wc" | "basketball/fiba-eurobasket"): Game[] {
  const root = object(JSON.parse(body));
  const games: Game[] = [];
  for (const event of Array.isArray(root.events) ? root.events : []) {
    const e = object(event);
    const c = object(Array.isArray(e.competitions) ? e.competitions[0] : null);
    // Require event-specific tournament evidence. A generic FIBA league label
    // or a European team pair is insufficient for either independent filter.
    const labels = (value: unknown): string[] => {
      if (Array.isArray(value)) return value.flatMap(labels);
      if (typeof value === "string") return [clean(value).toLowerCase()];
      const o = object(value);
      return [o.name, o.displayName, o.shortName, o.headline, o.text].flatMap(v =>
        typeof v === "string" ? [clean(v).toLowerCase()] : []);
    };
    const titles = [e.name, e.shortName, e.league, e.season, e.tournament, e.notes,
      c.name, c.league, c.season, c.notes, c.groups, c.tournament, c.type].flatMap(labels);
    const metadata = titles.join(" ");
    const worldTitle = /\bworld (?:cup|championship)\b/;
    const euroTitle = /\beuro[ -]?basket\b|\beuropean (?:basketball )?championship\b/;
    const qualifying = /\b(?:pre[ -]?)?qualif\w*\b/;
    // Tournament and qualification evidence must occur in the same title.
    const world = titles.some(t => worldTitle.test(t) && qualifying.test(t));
    const euro = titles.some(t => euroTitle.test(t) && qualifying.test(t));
    if (/women|female|\bgirls\b|\bu[ -]?(?:16|17|18|19|20|21|23)\b|\b3\s*x\s*3\b/.test(metadata)) continue;
    if (competitionId === "basketball/fiba-wc"
      ? !world || !/europ/.test(metadata) || euroTitle.test(metadata)
      : worldTitle.test(metadata) || !euro) continue;
    const competitors = (Array.isArray(c.competitors) ? c.competitors : []).map(object);
    const h = competitors.find(t => t.homeAway === "home"), a = competitors.find(t => t.homeAway === "away");
    const home = makeTeam(h?.team), away = makeTeam(a?.team);
    const start = confirmedTime(e.date || c.date);
    const state = object(object(c.status || e.status).type);
    const status = state.completed === true ? "POST" : state.state === "in" ? "IN" : state.state === "pre" ? "PRE" : null;
    if (!home || !away || !start || !status || !text(e.id) || competitors.length !== 2) continue;
    const hl = Array.isArray(h?.linescores) ? h.linescores : [], al = Array.isArray(a?.linescores) ? a.linescores : [];
    const g: Game = { competitionId, gameId: `espn-${text(e.id)}`, startEpochMillis: start,
      status, statusDetail: text(state.detail), homeTeam: home, awayTeam: away,
      homeScore: status === "PRE" ? null : integer(h?.score), awayScore: status === "PRE" ? null : integer(a?.score),
      liveStatsGameId: null, periods: Array.from({ length: Math.max(hl.length, al.length) }, (_, i) =>
        ({ home: integer(object(hl[i]).value), away: integer(object(al[i]).value) })) };
    if (validGame(g)) games.push(g);
  }
  return games;
}

async function section<T>(load: () => Promise<T[]>, check: (v: unknown) => v is T): Promise<T[] | null> {
  try { const rows = await load(); return validRows(rows, check) ? rows : null; }
  catch { return null; } // Do not log upstream URLs, bodies or credentials.
}

// Match pages are persisted, so validate their origin again on every use.
// Never fetch arbitrary URLs supplied by snapshots, hydration or the extra feed.
export function safeMatchUrl(value: string, id: CompetitionId, base?: string): string | null {
  if (!value) return null;
  try {
    const url = new URL(value, base);
    const hosts: Record<CompetitionId, string[]> = {
      "basketball/aba": ["www.aba-liga.com", "aba-liga.com"],
      "basketball/aba2": ["druga.aba-liga.com"],
      "basketball/bih-liga": ["basket.ba", "hosted.dcd.shared.geniussports.com"],
      "basketball/hr-liga": ["www.hks-cbf.hr", "hks-cbf.hr"],
      "basketball/srb-kls": ["kls.rs", "www.kls.rs", "kss-live.com"],
      "basketball/bcl": ["www.championsleague.basketball", "championsleague.basketball"],
      "basketball/fiba-eurobasket": ["www.fiba.basketball", "fiba.basketball"],
      "basketball/fiba-wc": ["www.fiba.basketball", "fiba.basketball"],
    };
    if (url.protocol !== "https:" || url.username || url.password || url.port || !hosts[id].includes(url.hostname)) return null;
    const route = url.searchParams.get("WHurl") || url.pathname;
    if (!/\/(?:match|game|games|utakmica)\//i.test(route) && !/\/box\.php$/.test(route)) return null;
    // Strip tracking parameters. Keep only identifiers used by the official pages.
    for (const key of [...url.searchParams.keys()]) if (!["id", "WHurl", "lang"].includes(key)) url.searchParams.delete(key);
    url.hash = "";
    return url.href;
  } catch { return null; }
}

async function abaLeagueAdapter(parent: AbortSignal, id: "basketball/aba" | "basketball/aba2", base: string): Promise<AdapterResult> {
  const signal = signalFor(parent), matchPages: Record<string, string> = {};
  const [games, standings] = await Promise.all([
    section(async () => abaGames(await fetchText(`${base}/calendar/`, signal), id, matchPages), v => validGame(v, id)),
    section(async () => abaStandings(await fetchText(`${base}/standings/`, signal), id), v => validStanding(v, id)),
  ]);
  return { games, standings, matchPages, urls: [`${base}/calendar/`, `${base}/standings/`] };
}
export const abaAdapter = (parent: AbortSignal) => abaLeagueAdapter(parent, "basketball/aba", ABA);
export const aba2Adapter = (parent: AbortSignal) => abaLeagueAdapter(parent, "basketball/aba2", ABA2);

async function fibaCompetitionAdapter(parent: AbortSignal, id: CompetitionId, base: string): Promise<AdapterResult> {
  const signal = signalFor(parent), matchPages: Record<string, string> = {};
  const fallback = id === "basketball/fiba-wc" || id === "basketball/fiba-eurobasket"
    ? section(async () => espnGames(await fetchText(ESPN, signal), id), v => validGame(v, id))
    : Promise.resolve(null);
  const [primary, standings, espn] = await Promise.all([
    section(async () => fibaGames(await fetchText(`${base}/games`, signal), id, base, matchPages), v => validGame(v, id)),
    section(async () => fibaStandings(await fetchText(`${base}/standings`, signal), id), v => validStanding(v, id)),
    fallback,
  ]);
  return { games: primary ?? espn, standings, matchPages,
    urls: [`${base}/games`, `${base}/standings`, ...(!primary && espn ? [ESPN] : [])] };
}
export const fibaAdapter = (parent: AbortSignal) => fibaCompetitionAdapter(parent, "basketball/fiba-wc", FIBA);
export const eurobasketAdapter = (parent: AbortSignal) => fibaCompetitionAdapter(parent, "basketball/fiba-eurobasket", EURO);
export const bclAdapter = (parent: AbortSignal) => fibaCompetitionAdapter(parent, "basketball/bcl", BCL);

function payloadHtml(body: string): string {
  if (!body.trimStart().startsWith("{")) return body;
  const html = object(JSON.parse(body)).html;
  if (typeof html !== "string") throw new Error("Missing statistics HTML");
  return html;
}

// Genius hosted schedule/standings markup, shared by KSBiH and HKS. Provider
// fixture IDs are NOT LiveStats IDs, even when both happen to be numeric.
function hostedGames(html: string, id: CompetitionId, base: string, matchPages: Record<string, string>): Game[] {
  const { document } = parseHTML(html), games: Game[] = [];
  const months: Record<string, string> = { sij: "01", velj: "02", ožu: "03", tra: "04", svi: "05", lip: "06",
    srp: "07", kol: "08", ruj: "09", lis: "10", stu: "11", pro: "12" };
  for (const row of document.querySelectorAll(".match-wrap[id]")) {
    const home = makeTeam(clean(row.querySelector(".home-team .team-name-full")?.textContent));
    const away = makeTeam(clean(row.querySelector(".away-team .team-name-full")?.textContent));
    const clock = row.querySelector("time[datetime]")?.getAttribute("datetime");
    const label = clean(row.querySelector(".match-time span")?.textContent);
    const local = label.match(/^(\d{1,2})\.\s*(\S+)\s+(\d{4})\.?,?\s+(\d{2}:\d{2})$/);
    // Croatian site-local times are explicit; 00:00 is a provider placeholder.
    const start = confirmedTime(clock) ?? (local && months[local[2].replace(/\.$/, "")] && local[4] !== "00:00"
      ? abaTime(`${local[1].padStart(2, "0")}.${months[local[2].replace(/\.$/, "")]}.${local[3]} ${local[4]}`) : null);
    const state = row.classList.contains("STATUS_COMPLETE") ? "POST" :
      row.classList.contains("STATUS_INPROGRESS") || row.classList.contains("STATUS_LIVE") ? "IN" :
      row.classList.contains("STATUS_SCHEDULED") ? "PRE" : null;
    if (!home || !away || start === null || !state) continue;
    const game: Game = { competitionId: id, gameId: `${id.split("/")[1]}-${row.id.replace(/^extfix_/, "")}`,
      startEpochMillis: start, status: state, statusDetail: state === "POST" ? "FT" : state === "IN" ? "LIVE" : "",
      homeTeam: home, awayTeam: away, homeScore: state === "PRE" ? null : integer(clean(row.querySelector(".homescore")?.textContent)),
      awayScore: state === "PRE" ? null : integer(clean(row.querySelector(".awayscore")?.textContent)),
      liveStatsGameId: liveStatsId(row.outerHTML), periods: [] };
    if (!validGame(game, id)) throw new Error("Invalid hosted game");
    const page = safeMatchUrl(row.querySelector(".match-center-link a[href]")?.getAttribute("href") || "", id, base);
    if (page) matchPages[game.gameId] = page;
    games.push(game);
  }
  return games;
}
function hostedStandings(html: string, id: CompetitionId, defaultGroup: string): Standing[] {
  const { document } = parseHTML(html), rows: Standing[] = [];
  for (const table of document.querySelectorAll("table.standings")) {
    const group = clean(table.querySelector("caption")?.textContent) ||
      clean(table.closest(".dblock")?.querySelector("h2, h3, h4")?.textContent) || defaultGroup;
    for (const row of table.querySelectorAll("tbody tr")) {
      const val = (selector: string) => integer(clean(row.querySelector(selector)?.textContent));
      const r = { competitionId: id, groupName: group, rank: val("td:first-child"),
        team: makeTeam(clean(row.querySelector(".team-name-full")?.textContent)),
        played: val(".STANDINGS_played"), wins: val(".STANDINGS_won"), losses: val(".STANDINGS_lost"),
        pointsFor: val(".STANDINGS_scoredFor"), pointsAgainst: val(".STANDINGS_scoredAgainst") };
      if (!validStanding(r, id)) throw new Error("Invalid hosted standings");
      rows.push(r);
    }
  }
  return rows;
}

export async function hrAdapter(parent: AbortSignal): Promise<AdapterResult> {
  const id = "basketball/hr-liga", base = "https://www.hks-cbf.hr", signal = signalFor(parent);
  const matchPages: Record<string, string> = {}, urls = [`${base}/statistika/`];
  // Discover the current men's competition from HKS configuration, not a
  // hardcoded season/competition ID. This configuration is data, never eval.
  let competition = "";
  try {
    const { document } = parseHTML(await fetchText(urls[0], signal));
    const body = document.querySelector("#hks-instant-settings")?.textContent || "";
    const json = body.slice(body.indexOf("{"), body.lastIndexOf("}") + 1);
    competition = text(object(object(JSON.parse(json)).defaults)["/statistika/"]);
    if (!/^\d+$/.test(competition)) throw new Error("Unknown HKS competition");
  } catch { return { games: null, standings: null, urls }; }
  const endpoint = `${base}/hks-statistika-podaci/${competition}`;
  const [games, standings] = await Promise.all([
    section(async () => hostedGames(payloadHtml(await fetchText(`${endpoint}/schedule.json?lang=hr`, signal)), id, base, matchPages), v => validGame(v, id)),
    section(async () => hostedStandings(payloadHtml(await fetchText(`${endpoint}/standings.json?lang=hr`, signal)), id, "Premijer liga"), v => validStanding(v, id)),
  ]);
  return { games, standings, urls, matchPages };
}

// KSBiH uses English dates and different status/rank markup from HKS.
function bihTime(value: string): number | null {
  const m = clean(value).match(/^([A-Za-z]+)\s+(\d{1,2}),\s+(\d{4}),\s+(\d{1,2}):(\d{2})\s+(AM|PM)$/i);
  if (!m) return null; // A date without an explicit clock is not a fixture time.
  const months = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"];
  const month = months.findIndex(name => name === m[1].toLowerCase() || name.slice(0, 3) === m[1].toLowerCase());
  if (month < 0 || +m[4] < 1 || +m[4] > 12 || +m[5] > 59) return null;
  const hour = +m[4] % 12 + (m[6].toUpperCase() === "PM" ? 12 : 0);
  const utc = Date.UTC(+m[3], month, +m[2], hour, +m[5]);
  const target = `${m[3]}-${String(month + 1).padStart(2, "0")}-${m[2].padStart(2, "0")} ${String(hour).padStart(2, "0")}:${m[5]}`;
  const formatter = new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Sarajevo",
    year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
  const candidates = [utc - 3600000, utc - 7200000].filter(epoch => {
    const parts = Object.fromEntries(formatter.formatToParts(epoch).map(p => [p.type, p.value]));
    return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}` === target;
  });
  // Reject invalid dates and ambiguous/nonexistent clocks at DST transitions.
  return candidates.length === 1 ? candidates[0] : null;
}
function bihTeam(html: string, base: string): Team | null {
  const { document } = parseHTML(html);
  const team = makeTeam({ name: clean(document.querySelector(".team-name-full")?.textContent),
    code: clean(document.querySelector(".team-name-code")?.textContent) });
  if (!team) return null;
  const src = document.querySelector(".team-logo img[src]")?.getAttribute("src");
  if (src) {
    try {
      const url = new URL(src, base);
      if (url.protocol === "https:" && !url.username && !url.password && !url.port) team.logo = url.href;
    } catch { /* malformed logo */ }
  }
  return team;
}
function bihGames(html: string, base: string, matchPages: Record<string, string>): Game[] {
  const id = "basketball/bih-liga", { document } = parseHTML(html), games: Game[] = [];
  for (const row of document.querySelectorAll(".match-wrap[id]")) {
    const home = bihTeam(row.querySelector(".home-team")?.outerHTML || "", base);
    const away = bihTeam(row.querySelector(".away-team")?.outerHTML || "", base);
    const start = bihTime(clean((row.querySelector(".match-time span") || row.querySelector(".match-time"))?.textContent));
    const state = row.classList.contains("STATUS_FINAL") || row.classList.contains("STATUS_COMPLETE") ? "POST" :
      row.classList.contains("STATUS_INPROGRESS") || row.classList.contains("STATUS_LIVE") || row.classList.contains("live") ||
        !!row.querySelector(".live") ? "IN" : row.classList.contains("STATUS_SCHEDULED") ? "PRE" : null;
    if (!home || !away || start === null || !state) continue;
    const game: Game = { competitionId: id, gameId: `bih-liga-${row.id.replace(/^extfix_/, "")}`,
      startEpochMillis: start, status: state, statusDetail: state === "POST" ? "FT" : state === "IN" ? "LIVE" : "",
      homeTeam: home, awayTeam: away,
      homeScore: state === "PRE" ? null : integer(clean(row.querySelector(".homescore")?.textContent)),
      awayScore: state === "PRE" ? null : integer(clean(row.querySelector(".awayscore")?.textContent)),
      liveStatsGameId: liveStatsId(row.outerHTML), periods: [] };
    if (!validGame(game, id)) throw new Error("Invalid BiH game");
    const page = safeMatchUrl(row.querySelector(".detail-r-link[href]")?.getAttribute("href") || "", id, base);
    if (page) matchPages[game.gameId] = page;
    games.push(game);
  }
  return games;
}
function bihStandings(html: string, base: string, defaultGroup: string): Standing[] {
  const id = "basketball/bih-liga", { document } = parseHTML(html), rows: Standing[] = [];
  for (const table of document.querySelectorAll("table.standings")) {
    const group = clean(table.querySelector("caption")?.textContent) ||
      clean(table.closest(".dblock")?.querySelector("h2, h3, h4")?.textContent) || defaultGroup;
    let rank = 0;
    for (const row of table.querySelectorAll("tbody tr")) {
      const val = (selector: string) => integer(clean(row.querySelector(selector)?.textContent));
      const wins = val(".STANDINGS_won"), losses = val(".STANDINGS_lost");
      const standing = { competitionId: id, groupName: group, rank: ++rank, team: bihTeam(row.outerHTML, base),
        played: wins !== null && losses !== null ? wins + losses : null, wins, losses,
        pointsFor: val(".STANDINGS_scoredFor"), pointsAgainst: val(".STANDINGS_scoredAgainst") };
      if (!validStanding(standing, id)) throw new Error("Invalid BiH standings");
      rows.push(standing);
    }
  }
  return rows;
}

export async function bihAdapter(parent: AbortSignal): Promise<AdapterResult> {
  const id = "basketball/bih-liga", base = "https://basket.ba/prvenstvo/statistika/", signal = signalFor(parent);
  const urls = ["https://basket.ba/prvenstvo/raspored-takmicenja-m/", base], matchPages: Record<string, string> = {};
  try {
    const html = await fetchText(base, signal);
    // KSBiH explicitly embeds the ksrs hosted tenant. Require that evidence
    // and an explicitly men's BiH championship selection; never mix women's,
    // youth or Republika Srpska competitions from the same provider account.
    if (!html.includes("ksrs|spilWHH")) throw new Error("Unknown KSBiH provider");
    const provider = "https://hosted.dcd.shared.geniussports.com/embednf/ksrs/en";
    const discovery = payloadHtml(await fetchText(`${provider}/schedule?_cc=1`, signal));
    const { document } = parseHTML(discovery);
    const options = [...document.querySelectorAll("select option")].filter(o =>
      /(?:prvenstvo|liga)\s*(?:bosne|bih)|(?:bih).*?(?:prvenstvo|liga)/i.test(clean(o.textContent)) &&
      !/žen|women|female|omlad|junior|kadet|u\d{2}/i.test(clean(o.textContent)));
    // Ambiguous phase/season choices are unavailable, rather than guessed.
    const selected = options.filter(o => o.hasAttribute("selected"));
    const option = selected.length === 1 ? selected[0] : options.length === 1 ? options[0] : null;
    const raw = option?.getAttribute("value") || "";
    const competition = raw.match(/^(?:\d+)$|\/competition\/(\d+)/);
    const number = competition?.[1] || competition?.[0];
    if (!number || !/^\d+$/.test(number)) throw new Error("Unknown men's BiH competition");
    const [games, standings] = await Promise.all([
      section(async () => bihGames(payloadHtml(await fetchText(`${provider}/competition/${number}/schedule`, signal)), `${provider}/competition/${number}/schedule`, matchPages), v => validGame(v, id)),
      section(async () => bihStandings(payloadHtml(await fetchText(`${provider}/competition/${number}/standings`, signal)), `${provider}/competition/${number}/standings`, clean(option?.textContent) || "Prvenstvo BiH"), v => validStanding(v, id)),
    ]);
    return { games, standings, urls, matchPages };
  } catch { return { games: null, standings: null, urls }; }
}

async function klsPage(url: string, signal: AbortSignal): Promise<{ html: string; base: string }> {
  const html = await fetchText(url, signal), { document } = parseHTML(html);
  for (const frame of document.querySelectorAll("iframe[src]")) {
    const embedded = new URL(frame.getAttribute("src")!, url);
    if (embedded.protocol === "https:" && embedded.hostname === "kss-live.com" &&
      /^\/s\d{4}\/ukkls\/(?:kalendar|rezultati|tabela)\.php$/.test(embedded.pathname) && !embedded.search) {
      return { html: await fetchText(embedded.href, signal), base: embedded.href };
    }
  }
  return { html, base: url };
}
function klsGames(calendar: { html: string; base: string }, results: string, matchPages: Record<string, string>): Game[] {
  const id = "basketball/srb-kls", season = new URL(calendar.base).pathname.match(/\/s(\d{4})\//)?.[1];
  if (!season) return []; // Stable round/team identity must include the season.
  const collect = (html: string) => {
    const { document } = parseHTML(html);
    const rows = new Map<string, { row: Element; home: Team; away: Team; cell: string }>();
    for (const table of document.querySelectorAll("table")) {
      const round = clean(table.querySelector("tr:first-child")?.textContent).match(/^(\d+)\.\s*kolo/i)?.[1];
      if (!round) continue;
      for (const row of table.querySelectorAll("tr")) {
        const links = [...row.querySelectorAll("td:first-child a[href*='/tim/']")];
        if (links.length !== 2) continue;
        const teams = links.map(link => makeTeam({ name: clean(link.textContent), id: new URL(link.getAttribute("href")!, "https://kls.rs").searchParams.get("id") }));
        if (!teams[0] || !teams[1]) continue;
        rows.set(`kls-${season}-${round}-${teams[0].id}-${teams[1].id}`, { row: row as unknown as Element,
          home: teams[0], away: teams[1], cell: clean(row.querySelectorAll("td")[1]?.textContent) });
      }
    }
    return rows;
  };
  const scores = collect(results), games: Game[] = [];
  for (const [gameId, entry] of collect(calendar.html)) {
    const start = abaTime(entry.cell);
    if (start === null || /\b00:00\b/.test(entry.cell)) continue;
    const result = scores.get(gameId), score = result?.cell.match(/^(\d+)\s*:\s*(\d+)$/);
    // Results, not wall clock, decide whether a scheduled match has ended.
    const live = entry.row.getAttribute("data-status") === "IN" || !!result?.row.querySelector(".live");
    const game: Game = { competitionId: id, gameId, startEpochMillis: start, status: live ? "IN" : score ? "POST" : "PRE",
      statusDetail: live ? "LIVE" : score ? "FT" : "", homeTeam: entry.home, awayTeam: entry.away,
      homeScore: score ? +score[1] : null, awayScore: score ? +score[2] : null,
      liveStatsGameId: liveStatsId(result?.row.outerHTML || entry.row.outerHTML), periods: [] };
    const page = safeMatchUrl(result?.row.querySelector("a[href*='/utakmica/']")?.getAttribute("href") || "", id, "https://kls.rs");
    if (page) {
      const matchId = new URL(page).searchParams.get("id");
      // KLS embeds box.php on the same officially discovered season tenant.
      // Address that match page directly so wrappers do not consume the budget.
      // This match ID is used ONLY as a page locator, never as a Genius ID.
      const direct = matchId && /^\d+$/.test(matchId)
        ? safeMatchUrl(`box.php?id=${matchId}`, id, calendar.base) : null;
      matchPages[gameId] = direct ?? page;
    }
    if (!validGame(game, id)) throw new Error("Invalid KLS game");
    games.push(game);
  }
  return games;
}
function klsStandings(html: string): Standing[] {
  const { document } = parseHTML(html), rows: Standing[] = [];
  for (const row of document.querySelectorAll("table.table-stats tbody tr")) {
    const cells = [...row.querySelectorAll("td")].map(c => clean(c.textContent));
    const rank = cells[0]?.match(/^(\d+)\./), wl = cells[2]?.match(/^(\d+)\/(\d+)$/), pf = cells[3]?.match(/^(\d+):(\d+)$/);
    const link = row.querySelector("td:first-child a[href]");
    const r = { competitionId: "basketball/srb-kls", groupName: "KLS", rank: rank ? +rank[1] : null,
      team: makeTeam({ name: clean(link?.textContent), id: link ? new URL(link.getAttribute("href")!, "https://kls.rs").searchParams.get("id") : "" }),
      played: integer(cells[1]), wins: wl ? +wl[1] : null, losses: wl ? +wl[2] : null,
      pointsFor: pf ? +pf[1] : null, pointsAgainst: pf ? +pf[2] : null };
    if (!validStanding(r, "basketball/srb-kls")) throw new Error("Invalid KLS standings");
    rows.push(r);
  }
  return rows;
}
export async function klsAdapter(parent: AbortSignal): Promise<AdapterResult> {
  const signal = signalFor(parent), matchPages: Record<string, string> = {};
  const urls = ["https://kls.rs/kalendar/", "https://kls.rs/rezultati/", "https://kls.rs/tabela/"];
  const [games, standings] = await Promise.all([
    section(async () => {
      const [calendar, results] = await Promise.all([klsPage(urls[0], signal), klsPage(urls[1], signal)]);
      // A season rollover must not attach last season's scores to new fixtures.
      if (new URL(calendar.base).pathname.split("/")[1] !== new URL(results.base).pathname.split("/")[1]) return [];
      return klsGames(calendar, results.html, matchPages);
    }, v => validGame(v, "basketball/srb-kls")),
    section(async () => klsStandings((await klsPage(urls[2], signal)).html), v => validStanding(v, "basketball/srb-kls")),
  ]);
  return { games, standings, matchPages, urls };
}

export const ADAPTERS: Record<CompetitionId, (signal: AbortSignal) => Promise<AdapterResult>> = {
  "basketball/aba": abaAdapter,
  "basketball/aba2": aba2Adapter,
  "basketball/bih-liga": bihAdapter,
  "basketball/hr-liga": hrAdapter,
  "basketball/srb-kls": klsAdapter,
  "basketball/bcl": bclAdapter,
  "basketball/fiba-eurobasket": eurobasketAdapter,
  "basketball/fiba-wc": fibaAdapter,
};

// Only POST calls this routine. Eight HTTP page requests in total, including
// optional KLS match embeds; one shared deadline, deduplication and persisted
// cooldowns. No future PRE games consume the match-page budget.
export async function enrichLiveStats(feed: Feed, parent: AbortSignal): Promise<void> {
  const now = Date.now(), state = feed.meta.liveStats ??= { pages: {} };
  for (const game of feed.games) {
    const key = gameKey(game);
    if (game.liveStatsGameId) { delete state.pages[key]; continue; }
    if (!state.pages[key] && (game.competitionId === "basketball/aba" || game.competitionId === "basketball/aba2")) {
      const m = game.gameId.match(/^aba2?-(\d+)-(\d+)-(\d+)$/);
      if (m) state.pages[key] = { url: `${game.competitionId === "basketball/aba" ? ABA : ABA2}/match/${m[3]}/${m[1]}/${m[2]}/`, retryAfter: 0, attempts: 0 };
    }
  }
  const eligible = feed.games.filter(g => !g.liveStatsGameId && g.status !== "PRE" &&
    (state.pages[gameKey(g)]?.retryAfter ?? Infinity) <= now && safeMatchUrl(state.pages[gameKey(g)].url, g.competitionId));
  const live = eligible.filter(g => g.status === "IN").sort((a, b) => b.startEpochMillis - a.startEpochMillis);
  const recent = eligible.filter(g => g.status === "POST" && g.startEpochMillis >= now - 3 * 86400000)
    .sort((a, b) => b.startEpochMillis - a.startEpochMillis);
  const backlog = eligible.filter(g => g.status === "POST" && g.startEpochMillis < now - 3 * 86400000)
    .sort((a, b) => gameKey(a).localeCompare(gameKey(b)));
  const cursor = state.backlogCursor || "";
  const after = backlog.filter(g => gameKey(g).localeCompare(cursor) > 0);
  const rotated = [...after, ...backlog.filter(g => gameKey(g).localeCompare(cursor) <= 0)];
  const signal = signalFor(parent), requests = new Map<string, Promise<string | null>>();
  let budget = 8;
  const load = (url: string): Promise<string | null> | null => {
    const existing = requests.get(url);
    if (existing) return existing;
    if (budget <= 0) return null;
    budget--;
    const request = (async () => {
      try {
        const response = await fetch(url, { signal, redirect: "error", headers: { Accept: "text/html, application/json" } });
        if (!response.ok) { await response.body?.cancel(); return null; }
        const html = await response.text();
        return html.length <= 8_000_000 ? payloadHtml(html) : null;
      } catch { return null; }
    })();
    requests.set(url, request);
    return request;
  };
  // Select in priority order before starting concurrent I/O. This prevents a
  // slow high-priority page from allowing lower-priority pages to take its slot.
  const selected: { game: Game; page: Promise<string | null> }[] = [];
  const oldKeys = new Set(backlog.map(gameKey));
  for (const game of [...live, ...recent, ...rotated]) {
    const entry = state.pages[gameKey(game)], url = safeMatchUrl(entry.url, game.competitionId)!;
    const page = load(url);
    if (!page) continue;
    selected.push({ game, page });
    if (oldKeys.has(gameKey(game))) state.backlogCursor = gameKey(game);
  }
  await Promise.allSettled(selected.map(async ({ game, page }) => {
    const html = await page, entry = state.pages[gameKey(game)];
    let found = html ? liveStatsId(html) : null;
    if (!found && html && game.competitionId === "basketball/srb-kls") {
      const { document } = parseHTML(html);
      const embedded = document.querySelector("iframe[src*='kss-live.com/']")?.getAttribute("src");
      const url = safeMatchUrl(embedded || "", game.competitionId);
      const nested = url ? load(url) : null;
      if (nested) { const body = await nested; if (body) found = liveStatsId(body); }
    }
    if (found) { game.liveStatsGameId = found; delete state.pages[gameKey(game)]; }
    else {
      entry.attempts = Math.min(entry.attempts + 1, 16);
      // Missing tickers: >=30 minutes (live), >=6 hours (finished).
      // Network failures also back off, rather than retrying every cron tick.
      entry.retryAfter = now + Math.min(7 * 86400000,
        (game.status === "IN" ? 30 * 60000 : 6 * 3600000) * 2 ** Math.min(entry.attempts - 1, 5));
    }
  }));
  const keys = new Set(feed.games.filter(g => !g.liveStatsGameId).map(gameKey));
  for (const key of Object.keys(state.pages)) if (!keys.has(key)) delete state.pages[key];
}

export async function extraAdapter(parent: AbortSignal): Promise<Partial<Record<CompetitionId, AdapterResult>>> {
  const configured = Deno.env.get("BASKETBALL_EXTRA_FEED_URL");
  if (!configured) return {};
  try {
    const url = new URL(configured);
    if (url.protocol !== "https:" || url.username || url.password) return {};
    const root = object(JSON.parse(await fetchText(url.href, signalFor(parent))));
    const result: Partial<Record<CompetitionId, AdapterResult>> = {};
    for (const id of COMPETITIONS) {
      const select = (v: unknown) => Array.isArray(v) ? v.filter(r => object(r).competitionId === id) : null;
      const games = select(root.games), standings = select(root.standings);
      // Curated numeric IDs alone are not proof. Require the same explicit
      // Genius link evidence as the official adapters.
      const normalized = games?.map(value => {
        const g = object(value);
        return { ...g, liveStatsGameId: liveStatsId(`<a href="${text(g.liveStatsUrl).replace(/"/g, "&quot;")}"></a>`) };
      });
      result[id] = { games: validRows(normalized, v => validGame(v, id)) ? normalized : null,
        standings: validRows(standings, v => validStanding(v, id)) ? standings : null,
        urls: [] }; // Configured URLs may carry credentials in their query.
    }
    return result;
  } catch { return {}; }
}
