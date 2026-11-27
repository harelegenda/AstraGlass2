// No third-party runtime dependencies. Service credentials never leave the function.
export class HttpError extends Error {
  constructor(public status: number, public code: string) { super(code); }
}

export function json(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), { status, headers: {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    ...(status === 429 ? { "Retry-After": "900" } : {}),
  } });
}

export function secret(name: string): string {
  const value = Deno.env.get(name);
  if (!value) throw new Error("Missing server configuration");
  return value;
}

export async function body(request: Request): Promise<Record<string, unknown>> {
  if (request.method !== "POST") throw new HttpError(405, "method_not_allowed");
  if (!request.headers.get("content-type")?.toLowerCase().startsWith("application/json")) {
    throw new HttpError(415, "json_required");
  }
  try {
    const value = await request.json();
    if (!value || typeof value !== "object" || Array.isArray(value)) throw new Error();
    return value;
  } catch { throw new HttpError(400, "invalid_request"); }
}

export function device(value: Record<string, unknown>): { id: string; key: string } {
  if (value.schema_version !== 1 || typeof value.device_id !== "string" || typeof value.device_key !== "string") {
    throw new HttpError(400, "invalid_request");
  }
  const id = value.device_id.toUpperCase();
  if (!/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(id) || !/^[0-9]{6}$/.test(value.device_key)) {
    throw new HttpError(400, "invalid_request");
  }
  return { id, key: value.device_key };
}

export async function hmac(value: string): Promise<string> {
  const pepper = secret("DEVICE_KEY_PEPPER");
  if (pepper.length < 32) throw new Error("Invalid server configuration");
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(pepper),
    { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const bytes = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(value)));
  return Array.from(bytes, b => b.toString(16).padStart(2, "0")).join("");
}

export async function equal(a: string, b: string): Promise<boolean> {
  const digest = (v: string) => crypto.subtle.digest("SHA-256", new TextEncoder().encode(v));
  const [x, y] = await Promise.all([digest(a), digest(b)]);
  const left = new Uint8Array(x), right = new Uint8Array(y);
  let difference = 0;
  for (let i = 0; i < left.length; i++) difference |= left[i] ^ right[i];
  return difference === 0;
}

export async function database(path: string, init: RequestInit = {}): Promise<Response> {
  const key = secret("SUPABASE_SERVICE_ROLE_KEY");
  const response = await fetch(`${secret("SUPABASE_URL")}/rest/v1/${path}`, {
    ...init, headers: { "apikey": key, "Authorization": `Bearer ${key}`,
      "Content-Type": "application/json", ...init.headers }, signal: AbortSignal.timeout(10000),
  });
  if (!response.ok) {
    // The SQL upsert rechecks the key under a lock, including concurrent first registrations.
    const error = await response.json().catch(() => null);
    if (error?.code === "28000") throw new HttpError(401, "invalid_device_credentials");
    throw new HttpError(503, "temporarily_unavailable");
  }
  return response;
}

export async function rateLimit(request: Request, id: string, operation: string): Promise<void> {
  const ip = request.headers.get("x-forwarded-for")?.split(",")[0]?.trim() || "unknown";
  for (const [scope, limit] of [[`ip:${ip}`, 120], [`device:${id}`, 30]] as const) {
    const bucket = `${operation}:${await hmac(`rate:${scope}`)}`;
    const response = await database("rpc/consume_device_playlist_limit", { method: "POST", body: JSON.stringify({
      p_bucket: bucket, p_max: limit, p_seconds: 900,
    }) });
    if (await response.json() !== true) throw new HttpError(429, "rate_limited");
  }
}

export interface Playlist {
  type: "xtream" | "m3u";
  name: string;
  url: string;
  username: string | null;
  password: string | null;
  user_agent: string | null;
  stream_format: "ts" | "hls";
  epg_urls: string[];
}

/** Transport provider fields without a separate playlist validation policy.
 * The TV applies the same normalization and host check as its manual form.
 */
export function playlist(value: unknown): Playlist {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new HttpError(400, "invalid_playlist");
  const p = value as Record<string, unknown>;
  const address = typeof p.url === "string" ? p.url.trim() : p.url;
  const url = typeof address === "string" && address.length > 0 && !address.includes("://") ? `http://${address}` : address;
  const optional = (value: unknown, trim: boolean) => typeof value === "string"
    ? (trim ? value.trim() : value) || null : value ?? null;
  return { type: p.type, name: typeof p.name === "string" ? p.name.trim() : p.name ?? "", url,
    username: optional(p.username, true), password: optional(p.password, false),
    user_agent: optional(p.user_agent, true), stream_format: p.stream_format ?? "ts", epg_urls: p.epg_urls ?? [],
  } as Playlist;
}

function b64(bytes: Uint8Array): string { return btoa(Array.from(bytes, b => String.fromCharCode(b)).join("")); }
function unb64(value: string): ArrayBuffer { return Uint8Array.from(atob(value), c => c.charCodeAt(0)).buffer; }
async function encryptionKey(): Promise<CryptoKey> {
  const bytes = unb64(secret("PLAYLIST_ENCRYPTION_KEY"));
  if (bytes.byteLength !== 32) throw new Error("Invalid server configuration");
  return await crypto.subtle.importKey("raw", bytes, "AES-GCM", false, ["encrypt", "decrypt"]);
}

export async function encrypt(id: string, value: Playlist): Promise<string> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const encrypted = await crypto.subtle.encrypt({ name: "AES-GCM", iv, additionalData: new TextEncoder().encode(id) },
    await encryptionKey(), new TextEncoder().encode(JSON.stringify(value)));
  return `v1:${b64(iv)}:${b64(new Uint8Array(encrypted))}`;
}

export async function decrypt(id: string, ciphertext: string): Promise<Playlist> {
  const [version, iv, payload, extra] = ciphertext.split(":");
  if (version !== "v1" || !iv || !payload || extra) throw new Error("Invalid encrypted configuration");
  const plain = await crypto.subtle.decrypt({ name: "AES-GCM", iv: unb64(iv), additionalData: new TextEncoder().encode(id) },
    await encryptionKey(), unb64(payload));
  return playlist(JSON.parse(new TextDecoder().decode(plain)));
}

export function failure(error: unknown): Response {
  // No exception text, request bodies or credentials in logs/responses.
  return error instanceof HttpError ? json({ error: { code: error.code } }, error.status)
    : json({ error: { code: "temporarily_unavailable" } }, 503);
}
