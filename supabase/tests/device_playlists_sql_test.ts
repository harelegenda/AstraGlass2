// Local PostgreSQL/WASM validation only; PGlite is not a deployed Edge Function dependency.
import { PGlite } from "npm:@electric-sql/pglite@0.3.14";

function assert(value: unknown): asserts value { if (!value) throw new Error("Assertion failed"); }

Deno.test("SQL migration, protected upsert, revisions, type switch, RLS and persistent rate buckets", async () => {
  const db = new PGlite();
  try {
    await db.exec("CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role BYPASSRLS;");
    await db.exec(await Deno.readTextFile(new URL("../device_playlists.sql", import.meta.url)));
    const id = "AA:BB:CC:DD:EE:FF";
    const verifier = "a".repeat(64);
    type Saved = { playlist_id: string; revision: number; updated_at: Date };
    const put = async (key: string, type: string) => (await db.query<Saved>(
      "select * from public.put_device_playlist($1,$2,$3,$4,$5)", [id, key, type, "v1:encrypted", true])).rows[0];
    const first = await put(verifier, "m3u");
    assert(Number(first.revision) === 1);
    const second = await put(verifier, "m3u");
    assert(Number(second.revision) === 2 && first.playlist_id === second.playlist_id);
    let rejected = false;
    try { await put("b".repeat(64), "m3u"); } catch { rejected = true; }
    assert(rejected);
    const switched = await put(verifier, "xtream");
    assert(Number(switched.revision) === 3 && switched.playlist_id !== first.playlist_id);
    for (const expected of [true, true, false]) {
      const result = await db.query<{ allowed: boolean }>(
        "select public.consume_device_playlist_limit('test-bucket',2,900) as allowed");
      assert(result.rows[0].allowed === expected);
    }
    await db.exec("SET ROLE anon");
    rejected = false;
    try { await db.query("select * from public.device_playlists"); } catch { rejected = true; }
    assert(rejected);
    rejected = false;
    try { await db.query("select public.consume_device_playlist_limit('x',2,900)"); } catch { rejected = true; }
    assert(rejected);
    await db.exec("RESET ROLE");
  } finally { await db.close(); }
});
