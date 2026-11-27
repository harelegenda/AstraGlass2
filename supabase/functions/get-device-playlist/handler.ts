import { body, database, decrypt, device, equal, failure, hmac, HttpError, json, rateLimit } from "../_shared/device-playlist.ts";

export async function handler(request: Request): Promise<Response> {
  try {
    const input = await body(request);
    const { id, key } = device(input);
    await rateLimit(request, id, "get");
    const result = await database(`device_playlists?device_id=eq.${encodeURIComponent(id)}&select=device_key_verifier,playlist_id,revision,updated_at,enabled,playlist_ciphertext,encryption_key_version`);
    const rows = await result.json();
    const row = rows[0];
    const verifier = await hmac(`${id}:${key}`);
    const matches = await equal(verifier, row?.device_key_verifier ?? "0".repeat(64));
    if (!row || !matches) throw new HttpError(401, "invalid_device_credentials");
    if (!row.enabled) return json({ schema_version: 1, status: "not_configured" });
    if (input.known_playlist_id === row.playlist_id && input.known_revision === row.revision) {
      return json({ schema_version: 1, status: "unchanged" });
    }
    if (row.encryption_key_version !== 1) throw new Error("Unsupported encryption version");
    const config = await decrypt(id, row.playlist_ciphertext);
    return json({ schema_version: 1, status: "configured", playlist: {
      ...config, id: row.playlist_id, revision: row.revision, updated_at: row.updated_at,
    } });
  } catch (error) { return failure(error); }
}

