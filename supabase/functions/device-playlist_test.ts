import { body, decrypt, encrypt, hmac, playlist } from "./_shared/device-playlist.ts";
import { handler as get } from "./get-device-playlist/handler.ts";
import { handler as set } from "./set-device-playlist/handler.ts";

function assert(value: unknown, message = "Assertion failed"): asserts value { if (!value) throw new Error(message); }
const id = "AA:BB:CC:DD:EE:FF", key = "001234";
const config = { type: "m3u", name: "Test", url: "https://provider.test/list.m3u?token=secret", epg_urls: [] };
function request(input: unknown) {
  return new Request("https://example.test", { method: "POST", headers: {
    "Content-Type": "application/json", "Origin": "https://astraflow.stream",
  }, body: JSON.stringify(input) });
}
function environment() {
  Deno.env.set("DEVICE_KEY_PEPPER", "p".repeat(40));
  Deno.env.set("PLAYLIST_ENCRYPTION_KEY", btoa("k".repeat(32)));
  Deno.env.set("SUPABASE_URL", "https://database.test");
  Deno.env.set("SUPABASE_SERVICE_ROLE_KEY", "service-test-key");
}

Deno.test("provider URLs preserve HTTP/HTTPS exactly and bare addresses default to HTTP", async () => {
  environment();
  for (const type of ["m3u", "xtream"]) for (const url of [
    "http://provider.test:8080/path/?token=a%2Fb+z&empty=",
    "https://provider.test:8443/path/?token=a%2Fb+z&empty=",
    "provider.test:8080/path/?token=a%2Fb+z&empty=",
  ]) {
    const value = playlist({ ...config, type, url, ...(type === "xtream" ? { username: "u", password: "p" } : {}) });
    const expected = url.includes("://") ? url : `http://${url}`;
    assert(value.url === expected);
    assert((await decrypt(id, await encrypt(id, value))).url === expected);
  }
  // Playlist policy belongs to the shared TV form logic, not this transport.
  assert(playlist({ ...config, url: "ftp://provider.test/list" }).url === "ftp://provider.test/list");
});

Deno.test("encrypted configuration roundtrips, binds to device and has random nonces", async () => {
  environment();
  const value = playlist(config);
  const cipher = await encrypt(id, value);
  assert(!cipher.includes("secret"));
  assert(cipher !== await encrypt(id, value));
  assert(JSON.stringify(await decrypt(id, cipher)) === JSON.stringify(value));
  let rejected = false;
  try { await decrypt("00:00:00:00:00:00", cipher); } catch { rejected = true; }
  assert(rejected);
  assert(await hmac(`${id}:${key}`) !== await hmac(`${id}:1234`));
});

Deno.test("upload then retrieve, unchanged, wrong key, disabled and rate limited", async () => {
  environment();
  const originalFetch = globalThis.fetch;
  let row: Record<string, unknown> | undefined;
  let limited = false;
  globalThis.fetch = async (input, init) => {
    const url = String(input);
    if (url.includes("consume_device_playlist_limit")) return Response.json(!limited);
    if (url.includes("rpc/put_device_playlist")) {
      const params = JSON.parse(String(init?.body));
      row = { device_key_verifier: params.p_verifier, playlist_ciphertext: params.p_ciphertext,
        playlist_id: "6bc172a4-4f54-43a1-9ef3-7fcd734f578c", revision: 1,
        updated_at: "2026-11-27T12:00:00.123456Z", enabled: true, encryption_key_version: 1 };
      return Response.json([row]);
    }
    return Response.json(row ? [row] : []);
  };
  try {
    const base = { schema_version: 1, device_id: id, device_key: key };
    assert((await get(request(base))).status === 401);
    const uploaded = await set(request({ ...base, playlist: config }));
    assert(uploaded.status === 200);
    assert(uploaded.headers.get("access-control-allow-origin") === "https://astraflow.stream");
    const saved = await uploaded.json();
    assert(saved.status === "saved");
    const response = await get(request(base));
    assert(response.headers.get("cache-control") === "no-store");
    const result = await response.json();
    assert(result.status === "configured" && result.playlist.url === config.url);
    assert(result.playlist.id === saved.playlist_id);
    assert(!JSON.stringify(result).includes("device_key_verifier"));
    const unchanged = await get(request({ ...base, known_playlist_id: saved.playlist_id, known_revision: 1 }));
    assert((await unchanged.json()).status === "unchanged");
    assert((await get(request({ ...base, device_key: "999999" }))).status === 401);
    assert((await set(request({ ...base, device_key: "999999", playlist: config }))).status === 401);
    assert(row!.device_key_verifier === await hmac(`${id}:${key}`));
    row!.enabled = false;
    assert((await (await get(request(base))).json()).status === "not_configured");
    limited = true;
    const limitResponse = await get(request(base));
    assert(limitResponse.status === 429 && limitResponse.headers.has("retry-after"));
    const uploadLimit = await set(request({ ...base, playlist: config }));
    assert(uploadLimit.status === 429);
    assert(uploadLimit.headers.get("access-control-allow-origin") === "https://astraflow.stream");
  } finally { globalThis.fetch = originalFetch; }
});

Deno.test("upload CORS preflight restricts origins, methods and headers without database access", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = () => { throw new Error("Preflight must not query database"); };
  try {
    for (const origin of ["https://www.astraflow.stream", "https://astraflow.stream", "http://localhost", "http://localhost:5173"]) {
      const response = await set(new Request("https://example.test", { method: "OPTIONS", headers: {
        Origin: origin, "Access-Control-Request-Method": "POST", "Access-Control-Request-Headers": "content-type",
      } }));
      assert(response.status === 204);
      assert(response.headers.get("access-control-allow-origin") === origin);
      assert(response.headers.get("vary") === "Origin");
    }
    for (const origin of ["https://evil.test", "https://astraflow.stream.evil.test", "https://www.astraflow.stream.evil.test", "http://localhost.evil.test", "null"]) {
      const response = await set(new Request("https://example.test", { method: "OPTIONS", headers: { Origin: origin } }));
      assert(response.status === 403 && !response.headers.has("access-control-allow-origin"));
    }
    const denied = await set(new Request("https://example.test", { method: "OPTIONS", headers: {
      Origin: "https://astraflow.stream", "Access-Control-Request-Method": "DELETE",
    } }));
    assert(denied.status === 403);
    const invalid = await set(request({ schema_version: 1, device_id: id, device_key: 123456, playlist: config }));
    assert(invalid.status === 400 && invalid.headers.has("access-control-allow-origin"));
  } finally { globalThis.fetch = originalFetch; }
});

Deno.test("concurrent first-registration key conflict maps to 401 with CORS", async () => {
  environment();
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input) => {
    const url = String(input);
    if (url.includes("consume_device_playlist_limit")) return Response.json(true);
    if (url.includes("rpc/put_device_playlist")) return Response.json({ code: "28000" }, { status: 403 });
    return Response.json([]);
  };
  try {
    const response = await set(request({ schema_version: 1, device_id: id, device_key: key, playlist: config }));
    assert(response.status === 401);
    assert(response.headers.has("access-control-allow-origin"));
  } finally { globalThis.fetch = originalFetch; }
});

Deno.test("invalid input and backend failure do not expose secrets", async () => {
  environment();
  assert((await get(new Request("https://example.test"))).status === 405);
  assert((await get(request({ schema_version: 1, device_id: id, device_key: 1234 }))).status === 400);
  assert(playlist({ ...config, url: "file:///etc/passwd" }).url === "file:///etc/passwd");
  const originalFetch = globalThis.fetch;
  globalThis.fetch = () => { throw new Error("secret password connection error"); };
  try {
    const response = await get(request({ schema_version: 1, device_id: id, device_key: key }));
    assert(response.status === 503);
    assert(!(await response.text()).includes("password"));
  } finally { globalThis.fetch = originalFetch; }
});

Deno.test("no independent playlist restrictions on names, userinfo, credentials or sizes", async () => {
  environment();
  for (const type of ["m3u", "xtream"]) {
    const url = `http://user:p%40ss@192.0.2.1:8080/list?password=a%26b+z&token=${"x".repeat(70000)}`;
    const value = playlist({ type, name: "", url: `  ${url}  `, username: "", password: "",
      user_agent: "", stream_format: null, epg_urls: null });
    assert(value.name === "" && value.url === url);
    assert(value.username === null && value.password === null && value.user_agent === null);
    assert(value.stream_format === "ts" && value.epg_urls.length === 0);
    assert((await decrypt(id, await encrypt(id, value))).url === url);
  }
  const value = playlist({ ...config, name: "n".repeat(201), user_agent: "a".repeat(1025) + "\r\n",
    epg_urls: Array(21).fill("http://u:p@guide.test/"), stream_format: "provider-format" });
  assert(value.name.length === 201 && value.epg_urls.length === 21);
});

Deno.test("request transport accepts playlist content exceeding the previous body limit", async () => {
  const url = `http://192.0.2.1:8080/list?password=${"x".repeat(70000)}`;
  const input = await body(request({ schema_version: 1, device_id: id, device_key: key,
    playlist: { ...config, url } }));
  assert(playlist(input.playlist).url === url);
});
