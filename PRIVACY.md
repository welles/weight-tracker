# Datenschutzerklärung der App „Weight Tracker“

Stand: 16. Dezember 2026

Diese Erklärung gilt für die Android-App „Weight Tracker“ (Paket `dev.welles.weighttracker`), wie sie über Google Play
und als APK verteilt wird.

## Verantwortlich

Nico Welles, Entwickler der App. Kontakt: nico@welles.email

## Kurz gesagt

Weight Tracker ist die App zu einem selbst betriebenen Weight-Tracker-Server. Deine Daten sendet die App nur an den
Server, mit dem du sie verbindest. Der Entwickler betreibt keinen Server für die App, erhält keine Daten von dir und
nutzt keine Analyse-, Werbe- oder Tracking-Dienste.

## Was die App an deinen Server sendet

Damit die App funktioniert, tauscht sie mit dem verbundenen Server aus:

- dein Gewicht (ganze Kilo pro Tag),
- deine Gerichte mit Datum, Titel, Menge und Einheit, Kalorien und Gesundheitsbewertung,
- deine Einstellungen (Kalorienziel, Zielgewicht),
- wenn du die Kalorienschätzung nutzt: deine Beschreibung des Essens, bis zu drei Fotos, die du dafür aufnimmst oder
  auswählst, und deine Antworten auf Rückfragen. Die App verkleinert die Fotos und speichert sie neu, bevor sie sie
  sendet; dabei gehen Metadaten wie der Aufnahmeort verloren.

Die Verbindung läuft verschlüsselt über HTTPS. Was der Server mit diesen Daten macht und wie lange er sie speichert,
bestimmt dessen Betreiber, in der Regel du selbst. Der Weight-Tracker-Server (Open Source:
https://github.com/welles/weight-tracker) gibt für die Kalorienschätzung und die Symbole der Gerichte Beschreibung,
Fotos bzw. Titel an die KI von Anthropic (Claude) weiter, wenn sein Betreiber das eingerichtet hat.

## QR-Code zum Verbinden

Zum Verbinden scannst du einen QR-Code aus der Web-App deines Servers oder fügst dessen Inhalt ein. Den Scanner stellen
die Google Play-Dienste bereit; er läuft auf dem Gerät, die App selbst erhält keinen Zugriff auf die Kamera. Google kann
dabei nach eigenen Bestimmungen Diagnosedaten zum Scanner erheben.

## Was auf deinem Gerät gespeichert wird

- die Serveradresse und die Zugangsdaten des Geräts (ein Cloudflare-Access-Diensttoken), verschlüsselt mit einem
  Schlüssel aus dem Android-Keystore,
- deine Einstellungen für Benachrichtigungen und die Kalorien des aktuellen Tags für die Anzeige in der Benachrichtigung,
- kurzzeitig die Fotos für eine Kalorienschätzung; sie werden nach dem Senden gelöscht.

Gewichte und Gerichte selbst speichert die App nicht dauerhaft auf dem Gerät. Alles liegt im privaten Speicher der App.

## Speicherdauer und Löschung

Der Entwickler speichert keine Daten von dir. Gewichte und Gerichte kannst du in der App einzeln löschen; dabei werden
sie auf dem Server gelöscht. „Trennen“ in den Einstellungen entfernt die Zugangsdaten vom Gerät. Alle Daten der App
werden gelöscht, wenn du die App deinstallierst oder ihre Daten in den Android-Einstellungen löschst. Die App ist von
der Cloud-Sicherung und der Übertragung auf neue Geräte ausgenommen. Daten auf deinem Server löscht dessen Betreiber.

## Sicherheit

Die App sendet ihre Zugangsdaten nur an den verbundenen Server und folgt dabei keinen Weiterleitungen zu anderen
Adressen. Die Verbindung ist mit HTTPS verschlüsselt; unverschlüsseltes HTTP erlauben nur Entwicklungs-Builds, die
nicht verteilt werden.

## Berechtigungen

Die App nutzt den Internetzugang (für deinen Server), Benachrichtigungen (Erinnerungen ans Wiegen und Eintragen und die
Anzeige „Kalorien heute“, alle standardmäßig aus), exakte Wecker (damit die Erinnerungen pünktlich kommen) und den
Geräteneustart (um die Erinnerungen danach wieder zu planen). Die APK-Variante, die sich vom Server selbst
aktualisiert, darf außerdem Updates installieren; die Version aus Google Play hat diese Berechtigung nicht.

## Weitergabe an Dritte

Die App gibt keine Daten an Dritte weiter. Zur Weitergabe durch deinen Server siehe oben. Google Play selbst kann beim
Herunterladen und Aktualisieren der App Daten nach den Bestimmungen von Google erheben; darauf hat die App keinen
Einfluss.

## Kontakt

Fragen zum Datenschutz: nico@welles.email
