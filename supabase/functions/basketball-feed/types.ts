export const COMPETITIONS = [
  "basketball/aba", "basketball/aba2", "basketball/bih-liga", "basketball/hr-liga",
  "basketball/srb-kls", "basketball/bcl", "basketball/fiba-eurobasket", "basketball/fiba-wc",
] as const;
export type CompetitionId = typeof COMPETITIONS[number];
export interface Team {
  id: string;
  name: string;
  short?: string;
  abbr?: string;
  logo?: string | null;
}
export interface Game {
  competitionId: CompetitionId;
  gameId: string;
  startEpochMillis: number;
  status: "PRE" | "IN" | "POST";
  statusDetail: string;
  homeTeam: Team;
  awayTeam: Team;
  homeScore: number | null;
  awayScore: number | null;
  liveStatsGameId: string | null;
  periods: { home: number | null; away: number | null }[];
}
export interface Standing {
  competitionId: CompetitionId;
  groupName: string;
  rank: number;
  team: Team;
  played: number;
  wins: number;
  losses: number;
  pointsFor: number;
  pointsAgainst: number;
}
export interface Source {
  stale: boolean;
  gamesStale: boolean;
  standingsStale: boolean;
  gamesUpdatedAt?: string;
  standingsUpdatedAt?: string;
  urls: string[];
}
export interface Feed {
  games: Game[];
  standings: Standing[];
  meta: { generatedAt: string; sources: Record<string, Source>; liveStats?: LiveStatsState };
}
export interface LiveStatsPage { url: string; retryAfter: number; attempts: number }
export interface LiveStatsState {
  pages: Record<string, LiveStatsPage>;
  backlogCursor?: string;
}
export const gameKey = (g: Pick<Game, "competitionId" | "gameId">): string => `${g.competitionId}:${g.gameId}`;
export interface AdapterResult {
  // null means unavailable/invalid, never an authoritative empty replacement.
  games: Game[] | null;
  standings: Standing[] | null;
  urls: string[];
  matchPages?: Record<string, string>; // gameId -> public, allowlisted match page
}
export type Obj = Record<string, unknown>;
export function object(value: unknown): Obj {
  return value !== null && typeof value === "object" && !Array.isArray(value) ? value as Obj : {};
}
export function text(value: unknown): string {
  return typeof value === "string" || typeof value === "number" ? String(value).trim() : "";
}
const nonnegative = (v: unknown): v is number => Number.isSafeInteger(v) && (v as number) >= 0;
const team = (v: unknown): boolean => {
  const t = object(v);
  return typeof t.id === "string" && !!t.id.trim() && typeof t.name === "string" && !!t.name.trim() &&
    [t.short, t.abbr].every(v => v === undefined || typeof v === "string") &&
    (t.logo === undefined || t.logo === null || typeof t.logo === "string" && /^https:\/\//.test(t.logo));
};
export function validGame(v: unknown, id?: CompetitionId): v is Game {
  const g = object(v);
  return COMPETITIONS.includes(g.competitionId as CompetitionId) && (!id || g.competitionId === id) &&
    typeof g.gameId === "string" && !!g.gameId.trim() &&
    Number.isSafeInteger(g.startEpochMillis) && (g.startEpochMillis as number) > 0 &&
    (g.startEpochMillis as number) < 8.64e15 && ["PRE", "IN", "POST"].includes(text(g.status)) &&
    typeof g.statusDetail === "string" && team(g.homeTeam) && team(g.awayTeam) &&
    [g.homeScore, g.awayScore].every(v => v === null || nonnegative(v)) &&
    (g.liveStatsGameId === null || typeof g.liveStatsGameId === "string" && /^\d+$/.test(g.liveStatsGameId)) &&
    Array.isArray(g.periods) && g.periods.every(p => {
      const row = object(p);
      return [row.home, row.away].every(v => v === null || nonnegative(v));
    });
}
export function validStanding(v: unknown, id?: CompetitionId): v is Standing {
  const r = object(v);
  return COMPETITIONS.includes(r.competitionId as CompetitionId) && (!id || r.competitionId === id) &&
    typeof r.groupName === "string" && !!r.groupName.trim() && team(r.team) &&
    nonnegative(r.rank) && r.rank > 0 &&
    [r.played, r.wins, r.losses, r.pointsFor, r.pointsAgainst].every(nonnegative) &&
    (r.wins as number) + (r.losses as number) === r.played;
}
export function validRows<T>(rows: unknown, check: (v: unknown) => v is T): rows is T[] {
  return Array.isArray(rows) && rows.length > 0 && rows.every(check);
}
export function validFeed(v: unknown): v is Feed {
  const f = object(v), meta = object(f.meta), sources = object(meta.sources);
  return Array.isArray(f.games) && f.games.every(g => validGame(g)) &&
    Array.isArray(f.standings) && f.standings.every(r => validStanding(r)) &&
    typeof meta.generatedAt === "string" && Number.isFinite(Date.parse(meta.generatedAt)) &&
    (meta.liveStats === undefined || (() => {
      const state = object(meta.liveStats);
      return state.pages !== null && typeof state.pages === "object" && !Array.isArray(state.pages) &&
        (state.backlogCursor === undefined || typeof state.backlogCursor === "string") &&
        Object.values(object(state.pages)).every(value => {
          const page = object(value);
          return typeof page.url === "string" && nonnegative(page.retryAfter) && nonnegative(page.attempts);
        });
    })()) && COMPETITIONS.every(id => {
      const s = object(sources[id]);
      return typeof s.stale === "boolean" && typeof s.gamesStale === "boolean" &&
        typeof s.standingsStale === "boolean" && Array.isArray(s.urls) && s.urls.every(u => typeof u === "string");
    });
}
