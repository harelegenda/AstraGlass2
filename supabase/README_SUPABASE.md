# Supabase-Fern-Einrichtung

## Installation

1. `device_playlists.sql` einmal im SQL-Editor des Projekts `rgbkxreqwyqgfrhuvlps` ausführen.
2. Unter **Edge Functions → Secrets** zwei unabhängige Secrets setzen:
   - `DEVICE_KEY_PEPPER`: mindestens 32 zufällige Zeichen für HMAC-SHA256.
   - `PLAYLIST_ENCRYPTION_KEY`: genau 32 zufällige Bytes, als Standard-Base64 kodiert (AES-256-GCM).
3. `SUPABASE_URL` und `SUPABASE_SERVICE_ROLE_KEY` werden von Supabase bereitgestellt. Kein Secret in APK, Browser-JavaScript oder Git eintragen.
4. CLI im Projektstamm (`AstraGlass2`, eine Ebene oberhalb dieses Ordners): `supabase link --project-ref rgbkxreqwyqgfrhuvlps`, dann
   `supabase functions deploy get-device-playlist --no-verify-jwt` und
   `supabase functions deploy set-device-playlist --no-verify-jwt`.

Die Functions verwenden eigene Geräte-Authentifizierung; die vorgelagerte JWT-Prüfung ist deshalb in `config.toml` deaktiviert. Es werden keine Supabase-Nutzerkonten auf dem TV benötigt. RLS bleibt aktiv; Tabellen und RPCs sind für `anon`/`authenticated` gesperrt.

Secrets zum Beispiel lokal mit einem kryptografischen Generator erzeugen. Das Verschlüsselungssecret ist **Base64 von 32 Bytes**, kein beliebiges Passwort. Pepper und Verschlüsselungsschlüssel sicher extern sichern: ihr Austausch macht vorhandene Verifier bzw. verschlüsselte Playlists ohne Migration unbrauchbar. Version 1 unterstützt genau einen Verschlüsselungsschlüssel.

## Upload von astraflow.stream

Die oeffentliche Seite `https://www.astraflow.stream/upload` ruft die Function direkt per `fetch` auf. Es gibt kein Admin-Passwort und keinen geheimen API-Key im Frontend. `device_id` und der sechsstellige `device_key` sind zwingend. Bei der ersten Registrierung wird ein HMAC-Verifier des eingegebenen Keys gespeichert, niemals der Klartext-Key. Weitere Uploads pruefen diesen Verifier, zusaetzlich atomar im SQL-Upsert.

CORS erlaubt `https://www.astraflow.stream`, `https://astraflow.stream` sowie `http://localhost` mit beliebigem Port (z. B. `http://localhost:5173`). OPTIONS-Preflight liefert 204 ohne Datenbankzugriff. POST und Content-Type sind erlaubt; auch Fehlerantworten enthalten die CORS-Header. Andere Browser-Origins werden mit 403 abgewiesen. Requests ohne Origin, etwa curl, verwenden dieselbe Geraeteauthentifizierung; CORS ersetzt keine Authentifizierung.

Bei Erstregistrierung kann der Server noch nicht pruefen, ob der eingegebene Key tatsaechlich vom TV stammt: die erste Registrierung bindet das Paar. Ein Tippfehler beim ersten Key verhindert daher den spaeteren TV-Abruf und muss administrativ korrigiert werden.

```http
POST https://rgbkxreqwyqgfrhuvlps.supabase.co/functions/v1/set-device-playlist
Content-Type: application/json
```

```json
{
  "schema_version": 1,
  "device_id": "A7:19:C2:04:8B:EF",
  "device_key": "038194",
  "playlist": {
    "type": "xtream",
    "name": "Meine Sender",
    "url": "https://iptv.example",
    "username": "benutzer",
    "password": "passwort",
    "stream_format": "ts",
    "user_agent": null,
    "epg_urls": []
  }
}
```

M3U: `type: "m3u"`, vollständige M3U-URL in `url`, `username` und `password` weglassen oder `null`. Query-Parameter bleiben erhalten. `epg_urls` ist optional, leer bedeutet Source-Standard. Streamformate: `ts` oder `hls`. Playlist-/EPG-URLs dürfen HTTP oder HTTPS verwenden; die Supabase-Verbindung verwendet immer HTTPS.

Der erste Upload legt das Gerät an. Danach ist derselbe Device-Key erforderlich. Jeder erfolgreiche Upload erhöht die Revision und setzt `updated_at` serverseitig. Ein Typwechsel erzeugt eine neue Playlist-ID; die bisherige lokale Playlist wird erhalten. `enabled: false` deaktiviert die Serverzuordnung, löscht aber keine lokale Playlist. Schlüsseländerungen sind ein bewusster administrativer Vorgang und nicht über diese API möglich.

## Admin: falsch registrierten sechsstelligen Geraete-Key korrigieren

Die Korrektur behaelt die bestehende Geraete-ID, Playlist-ID, verschluesselte
Playlist und den Aktivierungsstatus. Sie legt keine unbekannten Geraete an und
benoetigt den falsch eingegebenen alten Key nicht. Nur den richtigen, am TV
angezeigten sechsstelligen Key verwenden, inklusive fuehrender Nullen.

Einrichtung fuer bestehende und neue Installationen:

1. Nach `device_playlists.sql` die Datei `admin_device_key.sql` im Supabase
   SQL-Editor ausfuehren. Die Admin-Migration darf erneut ausgefuehrt werden.
2. Ein separates, zufaelliges `DEVICE_ADMIN_SECRET` mit mindestens 32 Zeichen
   als Edge-Function-Secret setzen. Bestehende Secrets unveraendert lassen.
3. Im Projektstamm deployen:
   `supabase functions deploy admin-set-device-key --project-ref rgbkxreqwyqgfrhuvlps --no-verify-jwt`.

Der Endpunkt `POST /functions/v1/admin-set-device-key` erwartet
`Content-Type: application/json` und `Authorization: Bearer <DEVICE_ADMIN_SECRET>`.
Der JSON-Body enthaelt `schema_version: 1`, `device_id`, `device_key` (String)
und `confirm: true`. Erfolg liefert `status: "saved"`, `playlist_id`, `revision`
und `updated_at`; niemals den Key oder Verifier.

Die Function ist ausschliesslich fuer Server-zu-Server-Aufrufe vorgesehen.
Das Secret gehoert in die geschuetzte Serverumgebung der spaeteren Admin-Seite,
niemals in Browser-JavaScript, APK, Git oder Logs. Die Website muss vor dem
Aufruf eine eigene Admin-Anmeldung, Berechtigungspruefung und bei
Cookie-Anmeldung CSRF-Schutz durchsetzen. CORS ist nicht aktiviert;
Requests mit Origin-Header werden abgewiesen. Ein fehlendes oder zu kurzes
Server-Secret sperrt die Funktion. Die vorgelagerte JWT-Pruefung bleibt aus,
weil der Handler die separate Admin-Berechtigung prueft.

Die SQL-Funktion ist nur fuer `service_role` freigegeben. Korrekturen und
Uploads verwenden dieselbe Geraetesperre. Die Korrektur aendert nur den
Key-Verifier; der bestehende Trigger erhoeht dabei Revision und Zeitstempel.
Beim naechsten TV-Abruf kann deshalb ein erneuter Import stattfinden. Die
lokale Behandlung geloeschter Playlists bleibt revisionsbasiert; eine hoehere
Revision kann eine zuvor lokal geloeschte Playlist erneut importieren.
Ein wiederholter Aufruf mit demselben Key erhoeht die Revision nicht erneut.
Bereits laufende Abrufe koennen noch vor der Korrektur authentifiziert worden sein.

Fehler: 400 `invalid_request` oder `confirmation_required`, 401 `unauthorized`,
403 `origin_not_allowed`, 404 `device_not_found`, 429 `rate_limited`,
503 `temporarily_unavailable`. Die bisherigen Geraete-/IP-Limits gelten nach
Admin-Authentifizierung separat fuer diese Operation. Nach erfolgreicher
Korrektur am TV erneut abrufen; bereits erreichte Abruflimits koennen noch
bis zum Ablauf des 15-Minuten-Fensters gelten.

Diese Dateien allein aendern keine Live-Daten: SQL-Migration, Secret und
Deployment muessen zuerst im richtigen Supabase-Projekt eingerichtet werden.
Die geschuetzte Bedienoberflaeche wird separat im Ordner der Upload-Seite ergaenzt.

## TV-Abruf

```http
POST https://rgbkxreqwyqgfrhuvlps.supabase.co/functions/v1/get-device-playlist
Content-Type: application/json
```

```json
{"schema_version":1,"device_id":"A7:19:C2:04:8B:EF","device_key":"038194"}
```

Erfolg: `{"schema_version":1,"status":"configured","playlist":{...}}`, mit zusätzlichen Feldern `id` (UUID), `revision` (positive Ganzzahl), `updated_at` (UTC/ISO-8601). Die App vergleicht Revisionen lokal; gleiche/ältere Revisionen werden nicht importiert. Optional akzeptiert der Endpunkt `known_playlist_id` und `known_revision` und liefert bei Gleichheit `status: "unchanged"`.

Weitere Antworten: `200 not_configured` bei deaktivierter Zuordnung, `401 invalid_device_credentials` bei unbekanntem Gerät/falschem Key, `400` bei ungültigen Daten, `429 rate_limited` mit `Retry-After: 900`, `503 temporarily_unavailable`. Vor dem ersten Upload zeigt ein Abruf daher den Hinweis auf nicht akzeptierte Geräte-Zugangsdaten. Unbekannte Geräte werden durch GET/POST-Abruf nicht registriert.

Persistente Limits: pro Operation 30 Requests je Gerät und 120 je IP in 15 Minuten; Buckets sind HMAC-Hashes. Die IP stammt aus dem vom Supabase-Gateway gesetzten `x-forwarded-for`. Bei vorgeschalteten eigenen Proxys die vertrauenswürdige IP-Weitergabe prüfen. Authentifizierungsfehler zeigen keine Unterschiede zwischen unbekanntem Gerät und falschem Key. Request-Bodies und Zugangsdaten werden nicht protokolliert.

## Android

Standarddomain ist in `app/build.gradle.kts` hinterlegt. Überschreiben über `SUPABASE_BASE_URL=https://...supabase.co` in `gradle.properties` oder `-PSUPABASE_BASE_URL=https://...supabase.co`. Es werden keine Supabase-Admin-Keys in die App eingebaut.

Device-ID/Key und Startabruf-Einstellung liegen in einem eigenen DataStore und werden weder durch Playlist-Backup noch LAN-Sync übertragen. Der Device-Key wird mit Android Keystore verschlüsselt; bei Keystore-Ausfall wird kein Klartext gespeichert. App-Daten löschen/Neuinstallation erzeugt eine neue Identität. LAN-Follower importieren keine Remote-Konfiguration.

Imports werden verschlüsselt im privaten App-Cache vorbereitet. Der temporäre AES-Schlüssel lebt nur im Speicher. Erst nach vollständigem Download werden Provider, Katalog und Revision gemeinsam in Room übernommen. Bei Prozessabbruch übrig gebliebene Cache-Dateien sind ohne den verlorenen Schlüssel unlesbar und können vom Betriebssystem entfernt werden. Lokales Löschen hält die angewendete Revision als Tombstone zurück; erst eine höhere Serverrevision importiert die Playlist erneut.

Deployment und Secrets wurden durch die Projektänderung nicht auf deinem Supabase-Projekt eingerichtet. Nach Deployment zunächst ein Testgerät hochladen und dessen Abruf/Import am TV prüfen.

## Prüfung der Functions

Die Deno-Kommandos im Ordner `supabase` ausführen: `deno check functions/get-device-playlist/index.ts functions/set-device-playlist/index.ts`
und `deno test --allow-env functions/device-playlist_test.ts`.

SQL lokal prüfen (PostgreSQL/WASM, kein Zugriff auf Supabase):
`deno test --allow-read --allow-env tests/device_playlists_sql_test.ts`.
Der Test lädt ausschließlich dafür PGlite aus npm.

Referenzen: [Supabase Edge Functions](https://supabase.com/docs/guides/functions/quickstart),
[Function-Konfiguration](https://supabase.com/docs/guides/functions/function-configuration),
[RLS](https://supabase.com/docs/guides/database/postgres/row-level-security).

## CLI: Secrets und Deployment

Im Projektstamm ausfuehren, nachdem `supabase/device_playlists.sql` einmal im SQL-Editor ausgefuehrt wurde. Eine bereits installierte Tabelle muss fuer diese Umstellung nicht erneut erstellt werden.

```powershell
supabase login
supabase link --project-ref rgbkxreqwyqgfrhuvlps
supabase secrets set DEVICE_KEY_PEPPER="<mindestens-32-zufaellige-Zeichen>" PLAYLIST_ENCRYPTION_KEY="<Base64-von-genau-32-zufaelligen-Bytes>" --project-ref rgbkxreqwyqgfrhuvlps
supabase functions deploy get-device-playlist --project-ref rgbkxreqwyqgfrhuvlps --no-verify-jwt
supabase functions deploy set-device-playlist --project-ref rgbkxreqwyqgfrhuvlps --no-verify-jwt
```

Vorhandene Pepper-/Verschluesselungswerte weiterverwenden, nicht neu erzeugen: ein Wechsel erfordert eine Datenmigration. `ADMIN_UPLOAD_SECRET` wird nicht mehr benoetigt. Falls es nur hier verwendet wurde, optional entfernen:

```powershell
supabase secrets unset ADMIN_UPLOAD_SECRET --project-ref rgbkxreqwyqgfrhuvlps
```

## Website-Request und Antworten

Das vollstaendige Xtream-Request-JSON steht oben. Fuer M3U ist dies ein vollstaendiges Beispiel:

```json
{
  "schema_version": 1,
  "device_id": "A7:19:C2:04:8B:EF",
  "device_key": "038194",
  "playlist": {
    "type": "m3u",
    "name": "Meine Sender",
    "url": "https://iptv.example/playlist.m3u?token=abc",
    "username": null,
    "password": null,
    "user_agent": null,
    "stream_format": "ts",
    "epg_urls": []
  }
}
```

Optional auf oberster Ebene: `enabled` (Boolean, Standard `true`). ID, Revision und Zeitstempel werden ausschliesslich auf dem Server erzeugt. Device-Key immer als String uebertragen, inklusive fuehrender Nullen.

```javascript
const response = await fetch(
  "https://rgbkxreqwyqgfrhuvlps.supabase.co/functions/v1/set-device-playlist",
  { method: "POST", headers: { "Content-Type": "application/json" },
    credentials: "omit", body: JSON.stringify(payload) }
);
const result = await response.json();
// response.ok pruefen; bei 429 Retry-After beachten, nicht sofort erneut senden.
```

Erfolg (HTTP 200; gleiches Format bei Registrierung und Update):

```json
{
  "schema_version": 1,
  "status": "saved",
  "playlist_id": "6bc172a4-4f54-43a1-9ef3-7fcd734f578c",
  "revision": 1,
  "updated_at": "2026-11-27T12:00:00.123456Z"
}
```

Fehlerformat: `{"error":{"code":"invalid_device_credentials"}}` (HTTP 401 bei falschem Key fuer ein bestehendes Geraet).
Weitere Codes: 400 `invalid_request`/`invalid_playlist`, 403 `origin_not_allowed`/`invalid_preflight`, 405 `method_not_allowed`, 413 `body_too_large`, 415 `json_required`, 429 `rate_limited` (Retry-After: 900), 503 `temporarily_unavailable`. Maximale Request-Groesse 64 KiB, Playlist-JSON 48 KiB. Keine Playlist-Zugangsdaten in Browser-Logs oder Analytics schreiben.
