import { ADAPTERS, enrichLiveStats, extraAdapter, safeMatchUrl } from "./adapters.ts";
import { COMPETITIONS, type Feed, type Game, type Standing, type AdapterResult, type CompetitionId, gameKey, object, validFeed, validGame, validRows, validStanding } from "./types.ts";

const BUCKET = "sports-feeds";
const FILE = "basketball-feed.json";
const TTL = 60_000;
const headers = {
  "Content-Type": "application/json; charset=utf-8",
  "Cache-Control": "public, max-age=60, s-maxage=300",
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS, POST",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, If-None-Match",
  "Access-Control-Expose-Headers": "ETag",
};
interface Cached { feed: Feed; body: string; etag: string; expires: number }
let memory: Cached | undefined;
let readFlight: Promise<Cached> | undefined;
let refreshFlight: Promise<Cached> | undefined;
let cacheRevision = 0;

function storageConfig() {
  const base = Deno.env.get("SUPABASE_URL");
  const key = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!base || !key) throw new Error("Storage configuration unavailable");
  return { base: `${base.replace(/\/$/, "")}/storage/v1`, key };
}
async function storage(path: string, init: RequestInit = {}): Promise<Response> {
  const { base, key } = storageConfig();
  return await fetch(`${base}${path}`, { ...init, signal: AbortSignal.timeout(4500),
    headers: { apikey: key, Authorization: `Bearer ${key}`, ...init.headers } });
}
async function loadSnapshot(): Promise<Feed | null> {
  const response = await storage(`/object/authenticated/${BUCKET}/${FILE}`);
  if (!response.ok) {
    // Storage may use HTTP 400 with a JSON statusCode of 404 for missing
    // objects/buckets. Authentication and infrastructure errors are not misses.
    const error = await response.json().catch(() => ({}));
    if (response.status === 404 || String(error.statusCode) === "404" ||
      ["NoSuchKey", "NoSuchBucket"].includes(error.code)) return null;
    throw new Error("Snapshot read failed");
  }
  const value = normalizeSnapshot(await response.json());
  if (!value) throw new Error("Invalid stored snapshot");
  return value;
}
async function ensureBucket(): Promise<void> {
  const current = await storage(`/bucket/${BUCKET}`);
  if (current.ok) { await current.body?.cancel(); return; }
  const error = await current.json().catch(() => ({}));
  if (current.status !== 404 && String(error.statusCode) !== "404" && error.code !== "NoSuchBucket") {
    throw new Error("Bucket read failed");
  }
  const created = await storage("/bucket", { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ id: BUCKET, name: BUCKET, public: false, allowed_mime_types: ["application/json"] }) });
  if (created.ok) { await created.body?.cancel(); return; }
  const failure = await created.json().catch(() => ({}));
  // Concurrent cold starts can both attempt creation.
  if (created.status !== 409 && !["409", "Duplicate"].includes(String(failure.statusCode)) &&
    failure.code !== "ResourceAlreadyExists") throw new Error("Bucket creation failed");
}
async function saveSnapshot(feed: Feed): Promise<void> {
  if (!validFeed(feed)) throw new Error("Invalid snapshot");
  await ensureBucket();
  // One object upload with upsert: readers see either the previous complete
  // JSON object or the new complete JSON object, never a delete/write gap.
  const response = await storage(`/object/${BUCKET}/${FILE}`, { method: "POST",
    headers: { "Content-Type": "application/json", "x-upsert": "true", "Cache-Control": "60" },
    body: JSON.stringify(feed) });
  if (!response.ok) { await response.body?.cancel(); throw new Error("Snapshot write failed"); }
  await response.body?.cancel();
}
function emptyFeed(): Feed {
  return { games: [], standings: [], meta: { generatedAt: new Date().toISOString(),
    sources: Object.fromEntries(COMPETITIONS.map(id => [id,
      { stale: true, gamesStale: true, standingsStale: true, urls: [] }])) } };
}
function mergeRows<T>(primary: T[] | null, extra: T[] | null | undefined, key: (r: T) => string): T[] | null {
  if (!primary && !extra) return null;
  // Official rows win on collisions, especially official ranks.
  return [...new Map([...(extra ?? []), ...(primary ?? [])].map(r => [key(r), r])).values()];
}
// Old two-competition snapshots remain readable without any upstream calls.
function normalizeSnapshot(value: unknown): Feed | null {
  const root = object(value), meta = object(root.meta), sources = object(meta.sources);
  const normalized = { ...root, meta: { ...meta, sources: Object.fromEntries(COMPETITIONS.map(id => {
    const prior = object(sources[id]);
    return [id, { ...prior,
      stale: typeof prior.stale === "boolean" ? prior.stale : true,
      gamesStale: typeof prior.gamesStale === "boolean" ? prior.gamesStale : true,
      standingsStale: typeof prior.standingsStale === "boolean" ? prior.standingsStale : true,
      urls: prior.urls ?? [],
    }];
  })) } };
  return validFeed(normalized) ? normalized : null;
}
async function refresh(previous: Feed): Promise<Feed> {
  // Index BEFORE merging: a fresh null must never erase a persisted ID.
  const previousGames = new Map(previous.games.map(g => [gameKey(g), g]));
  const signal = AbortSignal.timeout(4200);
  const entries = Object.entries(ADAPTERS) as [CompetitionId, (s: AbortSignal) => Promise<AdapterResult>][];
  const [settled, extra] = await Promise.all([
    Promise.allSettled(entries.map(async ([id, adapter]) => [id, await adapter(signal)] as const)),
    extraAdapter(signal).catch(() => ({} as Partial<Record<CompetitionId, AdapterResult>>)),
  ]);
  const updates = new Map<CompetitionId, AdapterResult>();
  for (const outcome of settled) if (outcome.status === "fulfilled") updates.set(outcome.value[0], outcome.value[1]);
  const result: Feed = structuredClone(previous), now = new Date().toISOString();
  const state = result.meta.liveStats ??= { pages: {} };
  for (const id of COMPETITIONS) {
    const update = updates.get(id), addition = extra[id];
    const officialGames = validRows(update?.games, (v): v is Game => validGame(v, id));
    const officialStandings = validRows(update?.standings, (v): v is Standing => validStanding(v, id));
    const extraGames = validRows(addition?.games, (v): v is Game => validGame(v, id)) ? addition!.games : null;
    const extraStandings = validRows(addition?.standings, (v): v is Standing => validStanding(v, id)) ? addition!.standings : null;
    const oldGames = previous.games.filter(g => g.competitionId === id);
    const oldStandings = previous.standings.filter(r => r.competitionId === id);
    // Keep played history for durable IDs and rotating enrichment of older games.
    const freshGames = mergeRows<Game>(officialGames ? update!.games : oldGames.length ? oldGames : null, extraGames, g => g.gameId);
    const games = mergeRows<Game>(freshGames, oldGames, g => g.gameId);
    const standings = mergeRows<Standing>(officialStandings ? update!.standings : oldStandings, extraStandings,
      r => `${r.groupName}:${r.team.id}`);
    const extraIds = new Map((extraGames ?? []).map(g => [gameKey(g), g.liveStatsGameId]));
    if (validRows(games, (v): v is Game => validGame(v, id))) {
      result.games = [...result.games.filter(g => g.competitionId !== id), ...games.map(game => ({ ...game,
        liveStatsGameId: game.liveStatsGameId ?? extraIds.get(gameKey(game)) ?? previousGames.get(gameKey(game))?.liveStatsGameId ?? null,
      }))];
    }
    if (validRows(standings, (v): v is Standing => validStanding(v, id))) {
      result.standings = [...result.standings.filter(r => r.competitionId !== id), ...standings];
    }
    if (officialGames) for (const game of update!.games!) {
      const url = safeMatchUrl(update!.matchPages?.[game.gameId] || "", id);
      if (!url) continue;
      const prior = state.pages[gameKey(game)];
      state.pages[gameKey(game)] = { url, retryAfter: prior?.retryAfter ?? 0, attempts: prior?.attempts ?? 0 };
    }
    const prior = previous.meta.sources[id];
    result.meta.sources[id] = { ...prior,
      stale: !officialGames || !officialStandings, gamesStale: !officialGames, standingsStale: !officialStandings,
      gamesUpdatedAt: officialGames ? now : prior?.gamesUpdatedAt,
      standingsUpdatedAt: officialStandings ? now : prior?.standingsUpdatedAt,
      urls: update?.urls ?? prior?.urls ?? [] };
  }
  // Separate, bounded phase: expired source deadlines cannot starve enrichment.
  await enrichLiveStats(result, AbortSignal.timeout(4200));
  result.meta.generatedAt = now;
  return result;
}
async function cache(feed: Feed, observedRevision?: number): Promise<Cached> {
  const body = JSON.stringify(feed);
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(body));
  const etag = `"${[...new Uint8Array(digest)].map(v => v.toString(16).padStart(2, "0")).join("")}"`;
  // A storage read started before a successful POST must not regress memory.
  if (observedRevision !== undefined && observedRevision !== cacheRevision && memory) return memory;
  if (observedRevision === undefined) cacheRevision++;
  memory = { feed, body, etag, expires: Date.now() + TTL };
  return memory;
}
function read(): Promise<Cached> {
  if (memory && Date.now() < memory.expires) return Promise.resolve(memory);
  const observedRevision = cacheRevision;
  if (!readFlight) readFlight = (async () => {
    try {
      const stored = await loadSnapshot();
      // Bootstrap and all writes are POST-only, including bucket creation.
      return await cache(stored ?? memory?.feed ?? emptyFeed(), observedRevision);
    } catch {
      if (memory) {
        const stale = structuredClone(memory.feed);
        Object.values(stale.meta.sources).forEach(s => { s.stale = s.gamesStale = s.standingsStale = true; });
        return await cache(stale, observedRevision);
      }
      throw new Error("Feed unavailable");
    }
  })().finally(() => { readFlight = undefined; });
  return readFlight;
}
async function authorized(request: Request): Promise<boolean> {
  const match = request.headers.get("Authorization")?.match(/^Bearer (\S+)$/i);
  if (!match) return false;
  // Hash comparison avoids secret-length and prefix-dependent comparisons.
  const hash = async (s: string) => new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
  const supplied = await hash(match[1]);
  let accepted = 0;
  for (const name of ["SUPABASE_SERVICE_ROLE_KEY", "BASKETBALL_REFRESH_SECRET"]) {
    const secret = Deno.env.get(name);
    if (!secret) continue;
    const expected = await hash(secret);
    let difference = 0;
    for (let i = 0; i < expected.length; i++) difference |= supplied[i] ^ expected[i];
    accepted |= Number(difference === 0);
  }
  return accepted !== 0;
}
function error(status: number, message: string, head = false): Response {
  return new Response(head ? null : JSON.stringify({ error: message }), { status,
    headers: { ...headers, "Cache-Control": "no-store", ...(status === 401 ? { "WWW-Authenticate": "Bearer" } : {}) } });
}
export async function handler(request: Request): Promise<Response> {
  const method = request.method;
  if (method === "OPTIONS") return new Response(null, { status: 204, headers });
  if (!["GET", "HEAD", "POST"].includes(method)) return new Response(null, { status: 405,
    headers: { ...headers, Allow: "GET, HEAD, OPTIONS, POST", "Cache-Control": "no-store" } });
  if (method === "POST" && !await authorized(request)) return error(401, "Unauthorized");
  try {
    let value: Cached;
    if (method === "POST") {
      if (!refreshFlight) refreshFlight = (async () => {
        const previous = await loadSnapshot() ?? memory?.feed ?? emptyFeed();
        const updated = await refresh(previous);
        await saveSnapshot(updated);
        return await cache(updated);
      })().finally(() => { refreshFlight = undefined; });
      value = await refreshFlight;
    } else value = await read();
    const responseHeaders = { ...headers, ETag: value.etag,
      ...(method === "POST" ? { "Cache-Control": "no-store" } : {}) };
    const validators = request.headers.get("If-None-Match")?.split(",").map(v => v.trim().replace(/^W\//, ""));
    if (method !== "POST" && (validators?.includes(value.etag) || validators?.includes("*"))) {
      return new Response(null, { status: 304, headers: responseHeaders });
    }
    return new Response(method === "HEAD" ? null : value.body, { status: 200, headers: responseHeaders });
  } catch { return error(503, "Feed temporarily unavailable", method === "HEAD"); }
}
