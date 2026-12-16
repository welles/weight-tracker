# Weight Tracker

Simpler, minimalistischer Kalorien- und Gewichtstracker für mich allein: Web-App (`https://weight.welles.app`) und native Android-App mit demselben Funktionsumfang. Das Gewicht wird einmal am Tag in ganzen Kilo eingetragen, Gerichte nur mit Titel, Menge mit frei wählbarer Einheit (z. B. „0,5 l Mezzo Mix“, „10× Plätzchen“, Standard 1 Stück), Kalorien und einer Gesundheitsbewertung (1–5) – keine Uhrzeit, keine Mahlzeiten, keine Makronährstoffe.

| Teil | Technik |
|---|---|
| Server + Web | .NET 10, ASP.NET Core, Blazor Server, MudBlazor, EF Core + SQLite |
| Android | Kotlin, Jetpack Compose, OkHttp (`android/`) |

## Struktur

```
server/
  WeightTracker.Server/   Host, Web-App (Components/), JSON-API für die App (Api/), Daten (Data/), Logik (Services/)
  WeightTracker.Tests/    xUnit v3, der echte Server über HTTP auf einer temporären SQLite-Datei
android/                  Android-App
Dockerfile                Image mit Server und der Android-App desselben Commits
```

## Lokal entwickeln

Voraussetzung: .NET SDK 10.

```bash
cd server && dotnet test --solution WeightTracker.slnx
```

Server starten (Datenbank `server/WeightTracker.Server/weight-tracker-dev.db`, Cloudflare-Prüfung aus):

```bash
cd server && dotnet run --project WeightTracker.Server
```

Web-App: <http://localhost:5090>, Health-Check: <http://localhost:5090/healthz>.

Neue EF-Migration nach Modelländerungen (ein Test schlägt fehl, wenn sie fehlt):

```bash
cd server && dotnet tool restore && dotnet ef migrations add <Name> -p WeightTracker.Server -o Data/Migrations
```

Android-App (Android SDK unter `$ANDROID_HOME`, JDK 21+):

```bash
cd android && ./gradlew :app:testSelfhostedDebugUnitTest :app:assembleSelfhostedDebug
```

Die App verbindet sich beim ersten Start per QR-Code oder eingefügtem JSON aus der Web-App (Einstellungen › Geräte verbinden). Debug-Builds (`dev.welles.weighttracker.debug`) dürfen per HTTP mit einem lokalen Server sprechen. Ab API 37 braucht der Zugriff aufs lokale Netz (auch `10.0.2.2` im Emulator) die Laufzeitberechtigung `ACCESS_LOCAL_NETWORK`, nach der die App nicht fragt; am einfachsten leitet `adb reverse` den Port aufs Gerät bzw. in den Emulator weiter:

```bash
adb reverse tcp:5090 tcp:5090   # dann {"url": "http://127.0.0.1:5090"} in der App
```

Alternativ die Berechtigung von Hand erteilen (`adb shell pm grant dev.welles.weighttracker.debug android.permission.ACCESS_LOCAL_NETWORK`) und `http://10.0.2.2:5090` verwenden.

Release-Builds werden mit `WT_KEYSTORE_FILE`, `WT_KEYSTORE_PASSWORD`, `WT_KEY_ALIAS`, `WT_KEY_PASSWORD` signiert; `versionCode`/`versionName` kommen als Gradle-Properties (`-PversionCode=… -PversionName=…`).

Die App gibt es in zwei Varianten: `selfhosted` (Standard) ist die APK, die das Image mitbringt und die sich vom Server selbst aktualisiert; `play` ist das Bundle für den internen Test in Google Play (`./gradlew :app:bundlePlayRelease`). Play aktualisiert die App selbst und erlaubt ihr keine eigenen Updates, darum fehlen dieser Variante das Selbst-Update und seine Berechtigungen. CI baut beide; ein Push auf `main`, dessen `versionCode` neuer ist als der des internen Tests, lädt das Bundle dorthin hoch (Secret `PLAY_SERVICE_ACCOUNT_JSON`: JSON-Schlüssel eines Google-Cloud-Dienstkontos, das in der Play Console Release-Rechte für die App hat; ohne das Secret wird nichts hochgeladen). Der Release-Schlüssel ist der Upload-Schlüssel; Play signiert die App mit einem eigenen, darum ersetzen sich eine selfhosted- und eine Play-Installation nicht gegenseitig: Zum Wechseln die App deinstallieren. Die erste Version wurde von Hand in der Play Console hochgeladen.

Benachrichtigungen (Einstellungen › Benachrichtigungen, nur auf dem Gerät gespeichert): die morgendliche Erinnerung ans Wiegen mit Eingabe direkt in der Benachrichtigung, Erinnerungen ans Eintragen der Gerichte zu frei wählbaren Uhrzeiten (Standard 8:00, 13:00 und 20:00 Uhr; ein Tippen öffnet das Eintragen) und die dauerhafte Anzeige „Kalorien heute“. Die morgendliche Erinnerung kommt pünktlich per exaktem Wecker (`USE_EXACT_ALARM`, bei der Installation erteilt); war das Telefon zur eingestellten Zeit aus, kommt sie bis zu vier Stunden später noch nach, am selben Tag. Sie gilt nur für ihren Tag und verschwindet um Mitternacht. Die Erinnerungen an Gerichte kommen ebenso per exaktem Wecker, werden aber nicht nachgeholt: Eine verpasste entfällt, die nächste Uhrzeit kommt wieder; auch sie verschwinden um Mitternacht oder sobald ein Gericht eingetragen ist.

## Betrieb

Jeder Commit auf `main` ist ein Release: CI testet, baut das Image `ghcr.io/welles/weight-tracker:sha-<commit>` und bittet `welles/nixos-config`, den Stack `weight_tracker` darauf umzustellen. Der Server läuft hinter dem Cloudflare Tunnel; Cloudflare Access ist der einzige Login (Browser: Google, App: Service-Token des Geräts). Der Server prüft das Access-JWT zusätzlich selbst.

| Umgebungsvariable | Zweck |
|---|---|
| `CloudflareAccess__TeamDomain` | z. B. `nicowelles.cloudflareaccess.com` |
| `CloudflareAccess__Audience` | AUD-Tag der Access-Application |
| `CloudflareAccess__Enabled` | `false` nur lokal |
| `ConnectionStrings__Default` | Standard `Data Source=/data/weight-tracker.db` |
| `WeightTracker__Ai__ApiKey` | Claude-API-Key für die KI-Schätzung; ohne ihn werden Gerichte nur von Hand eingetragen |
| `WeightTracker__Ai__Model`, `WeightTracker__Ai__Effort` | Standard `claude-opus-5-5`, `medium` (low, medium, high, xhigh, max) |
| `WeightTracker__Ai__MaxPerHour` | Schätzungen pro Stunde, Standard 60 (Schutz vor einer Endlosschleife eines Clients) |
| `WeightTracker__Ai__IconsPerDay` | Icons, die die KI höchstens pro Tag für Gerichte zeichnet, Standard 50 (0 = keine). Gerichte mit gleichem Titel teilen sich ein Icon |
| `WeightTracker__Devices__<Name>__ClientId`, `…__ClientSecret` | Service-Token eines Handys (Name ohne `/` und `:`); in den Einstellungen als QR-Code |
| `WeightTracker__PublicUrl` | Adresse im QR-Code, Standard `https://weight.welles.app` (lokal: die Adresse der Anfrage) |

Daten liegen in `/data` (SQLite-Datenbank, Data-Protection-Keys).
