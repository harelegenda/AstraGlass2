# basketball-feed

?ffentlicher Basketball-Snapshot f?r alle acht registrierten Wettbewerbe.
?nderungen betreffen ausschlie?lich diese Function; Android und andere Functions
ben?tigen daf?r keine ?nderungen.

## Lese- und Refresh-Pfade

`GET` und `HEAD` lesen ausschlie?lich den Worker-Memory-Cache (60 Sekunden) oder
`sports-feeds/basketball-feed.json` im privaten Supabase Storage. Sie starten
**niemals** Adapter, Scraping, Matchseitenabrufe oder Storage-Schreibvorg?nge.
Ohne gespeicherten Snapshot antwortet der Feed mit `games: []`, `standings: []`
und acht als veraltet markierten Quellen. Bei Storage-Fehlern wird ein vorhandener
Memory-Snapshot als veraltet ausgeliefert; ohne Memory-Snapshot folgt HTTP 503.
?ltere Snapshots mit nur zwei Quellen erhalten beim Lesen fehlende
`meta.sources`-Eintr?ge; bestehende Spiele und Tabellen bleiben erhalten.
ETag/304, HEAD ohne Body und CORS werden unterst?tzt.

Nur autorisiertes `POST /functions/v1/basketball-feed` f?hrt Bootstrap und Refresh
aus. Der Bearer muss `BASKETBALL_REFRESH_SECRET` oder
`SUPABASE_SERVICE_ROLE_KEY` entsprechen. `SUPABASE_URL` und der Service-Role-Key
werden f?r Storage ben?tigt. Der private Bucket wird ausschlie?lich im
Schreibpfad bei Bedarf angelegt; ein einzelner Upsert ersetzt das vollst?ndige
JSON-Objekt. Keine Secrets oder Upstream-Antworten werden geloggt.

Die nach `competitionId` geschl?sselte `ADAPTERS`-Registry aktualisiert alle
Wettbewerbe unabh?ngig ?ber `Promise.allSettled`. Jeder Adapter hat ungef?hr
vier Sekunden f?r seine parallelen Quellenabschnitte. Die anschlie?ende
Matchseiten-Anreicherung hat ein separates gemeinsames Vier-Sekunden-Budget;
Storage-Zugriffe kommen hinzu. GET/HEAD und POST haben getrennte Single-Flight-
Promises. Gleichzeitige POSTs im selben Worker teilen einen Refresh. Ein ?lterer
laufender Storage-Lesevorgang kann den nach POST aktualisierten Memory-Cache
nicht zur?cksetzen. Single-Flight ist kein verteilter Lock; mehrere Worker
k?nnen weiterhin nach dem Prinzip des letzten Schreibers konkurrieren.

## Offizielle Adapter

| competitionId | Quellen und Verarbeitung |
| --- | --- |
| `basketball/aba` | [ABA-Kalender](https://www.aba-liga.com/calendar/) und [Tabelle](https://www.aba-liga.com/standings/); Matchseiten und Genius-Links |
| `basketball/aba2` | [ABA-2-Kalender](https://druga.aba-liga.com/calendar/) und [Tabelle](https://druga.aba-liga.com/standings/); eigener Wettbewerb und eigene Matchseiten |
| `basketball/bih-liga` | [KSBiH-Spielplan](https://basket.ba/prvenstvo/raspored-takmicenja-m/) und [Statistik](https://basket.ba/prvenstvo/statistika/); ausdr?cklich eingebundener Genius-Tenant und eindeutig identifizierte Herren-BiH-Meisterschaft |
| `basketball/hr-liga` | [HKS-Statistikzentrum](https://www.hks-cbf.hr/statistika/); aktuelle Premijer-Competition aus der offiziellen Konfiguration, getrennte Schedule-/Standings-Daten |
| `basketball/srb-kls` | [Kalender](https://kls.rs/kalendar/), [Ergebnisse](https://kls.rs/rezultati/) und [Tabelle](https://kls.rs/tabela/); ausschlie?lich offiziell eingebettete `kss-live.com`-Ansichten |
| `basketball/bcl` | [BCL-Spiele](https://www.championsleague.basketball/en/games) und [Tabellen](https://www.championsleague.basketball/en/standings); eingebettete strukturierte Daten und semantische Tabellen |
| `basketball/fiba-eurobasket` | [EuroBasket 2029 Pre-Qualifiers](https://www.fiba.basketball/en/events/fiba-eurobasket-2029-pre-qualifiers); Spiele/Tabellen und eigener ESPN-EuroBasket-/EM-Qualifikationsfilter |
| `basketball/fiba-wc` | [WM 2027 European Qualifiers](https://www.fiba.basketball/en/events/fiba-basketball-world-cup-2027-european-qualifiers); Spiele/Tabellen und separater ESPN-WM-Qualifikationsfilter |

FIBA und BCL verwenden JSON-LD, Next-Hydration/Flight-Daten und, f?r Tabellen,
semantisches HTML. ESPN ist nur ein Spiele-Fallback f?r die jeweilige
Nationalmannschafts-Competition. Er verlangt ereignisspezifische Herren-
Wettbewerbsmetadaten und ausdr?cklich als Nationalteams markierte Teilnehmer.
Der EuroBasket-Filter schlie?t WM-Ereignisse aus; die WM-Qualifikation verlangt
WM-, Qualifikations- und Europa-Nachweise und schlie?t EuroBasket aus. Eine
allgemeine Bezeichnung wie ?European Qualifiers? allein reicht nicht aus.

Alle Adapter scheitern bei nicht unterst?tzten Datenstrukturen, Sperren oder
uneindeutiger Wettbewerbszuordnung geschlossen. Das Registrieren eines Adapters
garantiert daher keine verf?gbare Live-Quelle. Insbesondere dynamische
Statistikansichten k?nnen ohne nutzbare eingebettete Daten ausfallen.
BiH ?bernimmt keine Frauen-, Jugend- oder sonstige regionale Liga als Ersatz.
HKS und BiH ben?tigen explizite Zeitwerte in unterst?tztem Format; reine
Datumsangaben, unbest?tigte Zeitzonen und Platzhalter um 00:00 werden verworfen.
ABA/KLS-Ortszeiten werden einschlie?lich Sommerzeit in Europe/Belgrade aufgel?st
(gleiche Zeitzonenregeln wie Zagreb/Sarajevo). FIBA/ESPN ben?tigen einen expliziten
ISO-Zeitzonenbezug oder best?tigte Epoch-Millis. Es werden keine Ansto?zeiten,
Genius-IDs oder Gruppenr?nge aus anderen Zahlen hergeleitet.

`games` und `standings` werden getrennt und je Wettbewerb validiert. Leere,
fehlende oder invalide Abschnitte l?schen niemals den letzten g?ltigen Stand.
G?ltige neue Spiele aktualisieren vorhandene Schl?ssel und erg?nzen die
Spielhistorie, damit bereits gefundene IDs und der ?ltere R?ckstand erhalten
bleiben. G?ltige offizielle Tabellen ersetzen den Tabellenabschnitt; offizielle
R?nge und Gruppen werden ?bernommen. `meta.sources[id]` enth?lt `stale`,
`gamesStale`, `standingsStale`, die letzten erfolgreichen Aktualisierungen und
?ffentliche Quellen-URLs. Zusatzdaten machen ausgefallene offizielle Quellen
nicht k?nstlich aktuell.

## Dauerhafte LiveStats-Anreicherung

Vor jedem Merge werden alte Spiele nach **competitionId + gameId** indiziert.
Die ID-Priorit?t lautet: neu belegte ID ? bisher gespeicherte ID ? `null`.
Ein neuer Nullwert ?berschreibt niemals eine bekannte ID. Genius-Provider-
Fixture-IDs, ABA-Matchnummern und KLS-Spielnummern sind keine LiveStats-IDs.
Akzeptiert werden ausschlie?lich numerische IDs aus expliziten HTTPS-Links oder
Embeds auf `*.fibalivestats.com/u/<COMP>/<ID>/` beziehungsweise
`*.geniussports.com/u/<COMP>/<ID>/`.

Die gemeinsame Anreicherung verarbeitet maximal **acht deduplizierte
Seitenabrufe pro POST**, einschlie?lich optionaler KLS-Match-Embeds:

1. Laufende `IN`-Spiele ohne ID.
2. `POST`-Spiele ohne ID mit Spielbeginn innerhalb der letzten drei Tage.
3. ?ltere gespielte Partien ohne ID in rotierender Reihenfolge.

PRE-Spiele verbrauchen kein Matchseiten-Budget. Matchseiten werden aus den
Spielzeilen beziehungsweise strukturierten Match-URLs ?bernommen; f?r alte
ABA-/ABA-2-Snapshots kann der Matchpfad aus dem stabilen offiziellen Schl?ssel
rekonstruiert werden. Seiten ohne nutzbare ID und Netzwerkfehler erhalten einen
exponentiellen Retry-Cooldown: bei Live-Spielen mindestens 30 Minuten, bei
beendeten Spielen mindestens sechs Stunden, maximal sieben Tage.
`meta.liveStats.pages` speichert URLs, Versuchsz?hler und `retryAfter` als
Epoch-Millis; `backlogCursor` speichert die Rotation. Erfolgreiche Eintr?ge werden
entfernt. Diese internen Verwaltungsdaten sind Teil des gespeicherten Snapshots
und ?berstehen Worker-Neustarts. Alle Match-URLs werden vor jedem Abruf gegen
eine wettbewerbsspezifische HTTPS-Hostliste gepr?ft; Redirects werden bei der
Anreicherung nicht verfolgt. Keine beliebigen URLs aus Snapshots werden geladen.

## Optionaler Zusatzfeed

`BASKETBALL_EXTRA_FEED_URL` kann einen kuratierten HTTPS-JSON-Feed mit `games`
und/oder `standings` f?r alle acht IDs liefern. Nur vollst?ndig valide, nichtleere
Abschnitte werden erg?nzt. Spiele werden nach `gameId`, Tabellen nach
`groupName` und `team.id` innerhalb ihrer Competition zusammengef?hrt.
Offizielle Zeilen gewinnen bei Kollisionen; bei Ausfall bleiben bestehende
Zeilen vorrangig erhalten. Eine belegte Zusatz-ID kann fehlende IDs erg?nzen.
Ein nacktes `liveStatsGameId` reicht daf?r nicht: `liveStatsUrl` muss einen der
oben genannten Genius-Links enthalten. Die konfigurierte Zusatzfeed-URL wird
nicht in `meta.sources` ver?ffentlicht, da sie Zugangsdaten enthalten k?nnte.

## Betrieb und Verifikation

Ein externer autorisierter Cron muss POST regelm??ig aufrufen, beispielsweise
alle f?nf Minuten. GET bootstrapped nicht. Es werden weder Cron noch Deployment
hier eingerichtet. Secrets geh?ren ausschlie?lich in die Edge-Laufzeit.

Die angeforderte Verifikation erfolgt ausschlie?lich mit
`.\gradlew.bat compileDebugKotlin`. Dieser Befehl kompiliert Android-Kotlin;
er pr?ft keine Edge-TypeScript-, Upstream- oder Storage-Integration. Keine
Testsuiten und keine Assemble-Aufgaben ausf?hren.
