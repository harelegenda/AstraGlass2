import { body, database, device, encrypt, equal, failure, hmac, HttpError, json, playlist, rateLimit } from "../_shared/device-playlist.ts";

export async function handler(request: Request): Promise<Response> {
  const origin = request.headers.get("origin");
  let allowed = origin === "https://astraflow.stream" || origin === "https://www.astraflow.stream";
  if (origin) {
    try {
      const url = new URL(origin);
      allowed ||= url.protocol === "http:" && url.hostname === "localhost" && url.origin === origin;
    } catch { /* invalid origin */ }
  }
  const cors = new Headers({ "Vary": "Origin", "Cache-Control": "no-store" });
  if (allowed) {
    cors.set("Access-Control-Allow-Origin", origin!);
    cors.set("Access-Control-Allow-Methods", "POST, OPTIONS");
    cors.set("Access-Control-Allow-Headers", "Content-Type");
    cors.set("Access-Control-Expose-Headers", "Retry-After");
  }
  let response: Response;
  if (origin && !allowed) response = json({ error: { code: "origin_not_allowed" } }, 403);
  else if (request.method === "OPTIONS") {
    const method = request.headers.get("access-control-request-method");
    const headers = request.headers.get("access-control-request-headers")?.split(",").map(h => h.trim().toLowerCase()) ?? [];
    response = method && method !== "POST" || headers.some(h => h !== "content-type")
      ? json({ error: { code: "invalid_preflight" } }, 403) : new Response(null, { status: 204 });
  } else response = await upload(request);
  cors.forEach((value, name) => response.headers.set(name, value));
  return response;
}

async function upload(request: Request): Promise<Response> {
  try {
    const input = await body(request);
    const { id, key } = device(input);
    await rateLimit(request, id, "set");
    if (input.enabled !== undefined && typeof input.enabled !== "boolean") throw new HttpError(400, "invalid_request");
    const config = playlist(input.playlist);
    const verifier = await hmac(`${id}:${key}`);
    // Never overwrite an existing device with a different key.
    const current = await database(`device_playlists?device_id=eq.${encodeURIComponent(id)}&select=device_key_verifier`);
    const rows = await current.json();
    if (rows[0] && !await equal(verifier, rows[0].device_key_verifier)) throw new HttpError(401, "invalid_device_credentials");
    const result = await database("rpc/put_device_playlist", { method: "POST", body: JSON.stringify({
      p_device_id: id, p_verifier: verifier, p_type: config.type,
      p_ciphertext: await encrypt(id, config), p_enabled: input.enabled ?? true,
    }) });
    const saved = (await result.json())[0];
    return json({ schema_version: 1, status: "saved", playlist_id: saved.playlist_id,
      revision: saved.revision, updated_at: saved.updated_at });
  } catch (error) { return failure(error); }
}

