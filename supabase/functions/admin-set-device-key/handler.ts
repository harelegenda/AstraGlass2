import { body, database, device, equal, failure, hmac, HttpError, json, rateLimit, secret } from "../_shared/device-playlist.ts";

/** Server-to-server only. The website backend must authenticate/authorize its admin first. */
export async function handler(request: Request): Promise<Response> {
  try {
    // No browser access and no CORS: never send the admin secret to frontend code.
    if (request.headers.has("origin")) throw new HttpError(403, "origin_not_allowed");
    const adminSecret = secret("DEVICE_ADMIN_SECRET");
    if (adminSecret.length < 32) throw new Error("Invalid server configuration");
    const authorization = request.headers.get("authorization") ?? "";
    if (!await equal(authorization, `Bearer ${adminSecret}`)) throw new HttpError(401, "unauthorized");
    const input = await body(request);
    const { id, key } = device(input);
    if (input.confirm !== true) throw new HttpError(400, "confirmation_required");
    await rateLimit(request, id, "admin-key");
    const result = await database("rpc/admin_set_device_key", { method: "POST", body: JSON.stringify({
      p_device_id: id, p_verifier: await hmac(`${id}:${key}`),
    }) });
    const saved = (await result.json())[0];
    if (!saved) throw new HttpError(404, "device_not_found");
    return json({ schema_version: 1, status: "saved", playlist_id: saved.playlist_id,
      revision: saved.revision, updated_at: saved.updated_at });
  } catch (error) { return failure(error); }
}
