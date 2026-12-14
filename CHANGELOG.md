# Changelog — Smartys Player (Android / Fire TV)

Neueste Aenderungen oben. Versionen ohne eigenen Eintrag waren Zwischenbauten
derselben Aenderungen (Versionsbump waehrend der Diagnose am Geraet).

## 0.8.57 (Build 76) — 14.12.2026

Rework-Stand aus dem Review vom 13.12.: Kindersicherung, Tempo, richtige Line
und Zugangsdaten. Erstmals mit aktivem **R8/Proguard** (APK 12,5 MB → 3,9 MB).

- **Kindersicherung entsperrt wieder:** Das PIN-Feld bekommt eine eigene
  „✓ Entsperren“-Zeile, die jede eingegebene Länge ab 4 Ziffern abschickt
  (vorher nur bei exakt 6 — 4- und 5-stellige PINs sperrten dauerhaft aus, bis
  die App-Daten gelöscht wurden). „PIN ändern“ verlangt jetzt die alte PIN.
- **Senderliste deutlich schneller:** `ChannelPrefs.apply` und
  `CategoryPrefs.applyTo` arbeiten mit HashMap/HashSet statt linearer Suche —
  bei rund 21.000 Kanälen waren das ~441 Mio Vergleiche pro Lauf (Sekunden-
  blockade/ANR auf dem Stick), jetzt O(n).
- **`CredStore` neu:** EncryptedSharedPreferences ab API 23, Keystore-Pfad für
  die Handy-App und Software-AES-GCM (PBKDF2 aus dem Geräte-Seed) unter API 22
  — auf Fire OS 5 stürzte jeder Zugriff ab. Kein Klartext-Fallback mehr;
  Player-ID und Pairing-Passwort liegen in einer eigenen Prefs-Datei und sind
  als einziges im Google-Backup, die Line-Zugangsdaten nicht.
- **Filme und Serien laufen über die richtige Line:** `VodStream`/`SeriesStream`
  tragen einen `providerIndex`, das ViewModel baut die URL über
  `movieUrlFor`/`episodeUrlFor`/`downloadUrlFor`; auch Replay und Short-EPG
  nutzen die Line des Kanals (vorher immer die primäre → 403/leere Streams).
- **Keine Zugangsdaten im Log:** neues `LogMask` maskiert Line-Benutzer und
  -Passwort in allen Logcat-Stellen (Live, Aufnahme, Vorschau, Login, XMLTV).
- **Vorschau-Leak behoben** (Decoder/Puffer wird beim Fokuswechsel freigegeben),
  Kamera-Kacheln starten gestaffelt, LAN-Suche merkt den antwortenden Host.
- **Kategorie verschieben** als reine Funktion `moveBlockIn` mit 7 Unit-Tests
  (Off-by-one: der Block landete hinter dem ganzen Rest).
- `XtreamSanitize` wirft Einträge mit fehlenden Pflichtfeldern weg (Gson
  instanziiert per Unsafe und umgeht Kotlin-Nullchecks).
- Downloads speichern kein Line-Passwort mehr in den Prefs (nur `providerIndex`
  + `urlProvider`-Hook), Fortschritt alle 500 ms statt pro 64-KB-Block.
- XMLTV-Zeiten numerisch geparst, `ChannelGrid` ohne `indexOfFirst` pro Frame,
  Versionsstrings aus `BuildConfig`, HTTP-Status statt String-Match bei 509/429.
- tv-Flavor `versionCode 76` / `versionName 0.8.57`; phone 0.8.10 und lite 0.1.19
  unverändert.

## 0.8.56 (Build 75) — 13.12.2026

- **Kopfzeile oben links wie auf webOS:** Zurück-Knopf und Anzeige (Sendername
  beim Live-TV, Filmtitel beim Film) stehen jetzt oben links und werden
  GLEICHZEITIG mit dem OSD ein- und ausgeblendet. Ohne OSD ist oben nur noch
  das Bild zu sehen — vorher stand der Titelknopf im Film-Player dauerhaft
  über dem Bild, im Live-TV saß „Zurück" oben rechts.
- **Fokus-Sicherung beim Ausblenden (nur Film-Player):** Räumt die Kopfzeile
  den Fokus ihres Zurück-Knopfs nicht mehr rückstandslos ab, sondern gibt ihn
  an die Player-Fläche zurück — sonst wären nach dem Ausblenden keine Tasten
  mehr angekommen.
- Neue Komposable `PlayerTopBar` (MainActivity.kt), von Live- und
  VOD-Player gemeinsam genutzt.
- Vor der Änderung Snapshot: `backups/appsrc_topbar_20261213/`.

## 0.8.55 (Build 74) — 11.12.2026

- **EPG-Zeile im OSD tickt wieder:** Die Zeile (laufende Sendung, Balken,
  Uhr) wurde nur EINMAL pro Kanalbeitritt berechnet (`remember`) und friererte
  danach ein — wer stundenlang auf dem Sender blieb und dann OK drückte, sah
  noch die Sendung von oben („Dracula Untold" über 14:21 hinaus). Alle 15
  Sekunden rechnet das OSD jetzt Zeile, Balken und Uhrzeit neu, solange es
  offen ist.
- **OSD-Aufruf prüft die EPG-Frische:** Sind die EPG-Daten älter als 2 Stunden
  oder läuft für den Kanal gerade „keine“ Sendung, stößt der OK-Aufruf eine
  Nachladung an (5 Minuten Drossel, im Hintergrund). Zusätzlich bleibt der
  Datenstand bei Fehlschlag unangetastet.
- **OSD über die volle Breite:** Der 520-dp-Kasten unten links ist jetzt ein
  Balken unten über die ganze Bildschirmbreite im gleichen Stil (gleiche
  Farben, obere Ecken gerundet).
- **Uhrzeit rechts im OSD:** aktuelle Uhr in fett rechts neben Kanalname.
- Vor der Änderung Snapshots: `backups/appsrc_..._osd-0.8.55.tgz` +
  `backups/edits-0.8.55.diff`.

## 0.8.54 (Build 73) — 10.12.2026

- **Line-Dialog scrollbar:** Bei 9+ Lines wurde im "Line für Profil"-Dialog der Inhalt
  höher als der Screen und war ohne Modifier nicht scrollbar — auf dem Fire-TV blieben
  die Lines ab dem 6. Eintrag unsichtbar. Das Dialog-Column hat jetzt `verticalScroll`,
  alle Lines sind über die Fernbedienung erreichbar.

## 0.8.53 (Build 72) — 06.12.2026

- **Panel-EPG ergänzt einzelne Provider-Lücken:** `panel.smartys.tech/epg/DE.xml`
  wird immer zusätzlich geladen; Anbieter und optionaler eigener Link behalten
  Vorrang. Fehler oder kaputtes XML einer Quelle löschen keine anderen Daten.
- Getrennte, atomar aktualisierte EPG-Indizes; speicherschonendes Panel-Zeitfenster
  für Fire-TV-Geräte. Liste, OSD und EPG-Raster zeichnen nach dem Nachladen neu.
- Namensreinigung für internationale Prefixe tatsächlich korrigiert; Aliasse
  Sky Cinema Premieren → Sky Cinema Premiere und Deluxe Musik → Deluxe Music.
- 19 Unit-Tests plus echter Panel-Test für alle 19 gemeldeten Standardsender.
  DAZN Bar 1 wird ohne eigene EPG-Quelle nicht fälschlich auf DAZN 1 abgebildet.

## 0.8.52 (Build 71) — 05.12.2026

- **Kanalnamen-Bereinigung (`cleanDisplayTitle`):**
  Entfernt führende internationale Länder-Tags (`[DE]`, `|TR|`, etc.) und Kürzel (`DE -`, `UK :`, etc.)
  in der Senderliste sowie im OSD-Player.
- **OSD-Timer:**
  Auto-Hide-Dauer beim Senderwechsel auf 5 Sekunden angeglichen.

## 0.8.50 (Build 69) — 26.11.2026

- **Kamera-Wand: Raster-Modus.** Der Server setzt alle Kameras per
  ffmpeg-xstack zu EINEM HLS-Stream zusammen (`/hls/wall/index.m3u8`); das
  Geraet dekodiert einen Strom statt fuenf. Umschalten per MENU/INFO oder
  Knopf — die Bedienleiste blendet nach 6 s aus und ist per Fernbedienung
  nicht zuverlaessig erreichbar.
- **Kein Standby mehr bei stummen Kamera-Streams.** Fire OS hielt das Geraet
  fuer unt taetig und schickte den Fernseher nach ~20 Minuten per CEC in
  Standby. Die Wand meldet jetzt eine laufende Wiedergabe an (MediaSession),
  haelt einen PARTIAL_WAKE_LOCK und spielt einen unhoerbaren 19-Hz-Ton.
- **Basis-Adresse** der Raster-URL wird aus den geladenen Kameras abgeleitet —
  ohne gespeicherten Server war die URL relativ und der Player forderte nie
  etwas an (0 Zugriffe).
- **Firmenserver-Adresse** kommt aus `firma.properties` (Build-Zeit,
  `BuildConfig.FIRMA_SERVER`, nicht versioniert) statt aus dem Quelltext.

## 0.8.47 — 26.11.2026

- Kamera-Wand haelt das Geraet wach (Ton + MediaSession + WakeLock).

## 0.8.44 (Build 63)

- Kamera-Wand, Fokus-Navigation, Vollbild, Quellen-Schalter.
