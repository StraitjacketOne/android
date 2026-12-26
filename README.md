# Cloudcap

Android-App, die während der Aufnahme kurze Audiostücke an einen eigenen PHP-Endpunkt schickt. Die Datei auf dem Server wächst mit. Bricht das Handy ab, bleiben die bereits bestätigten Stücke als abspielbare WAV liegen.

Drei Knöpfe: Aufnahme, Stopp, Abspielen. Nichts von der Aufnahme bleibt dauerhaft auf dem Gerät.

## Format

PCM, 16 kHz, mono, 16 bit. Jeder bestätigte Chunk wird angehängt, danach schreibt das Skript den WAV-Header neu. Die Datei ist damit ohne ffmpeg abspielbar, auch wenn `finish` nie ankommt.

Der Abstand liegt zwischen 3 und 5 Sekunden. Voreinstellung ist 4.

## Ablauf

Alle Aufrufe gehen an `upload.php`. Der Token steht im Header `X-Auth-Token`.

| Aufruf | Bedeutung |
| --- | --- |
| `POST ?action=start` | neue Session, Antwort enthält `session_id` |
| `POST ?action=chunk` | PCM anhängen. Header `X-Session-Id` und `X-Chunk-Index` |
| `POST ?action=finish` | Session schließen, Antwort enthält SHA-256 |
| `POST ?action=file` | bisherige WAV für die Wiedergabe |

Ein Chunk wird bei einem Netzwerkfehler bis zu dreimal wiederholt. Kommt derselbe Index noch einmal an, hängt das Skript ihn nicht ein zweites Mal an.

## Aufbau im Repo

```
app/         Android-App
webspace/    Dateien, die auf den Webspace gehören
pitch.txt    ursprünglicher Pitch
```

`webspace/` ist der Spiegel von `/www/html/schnecki_info/android/` auf Strato:

```
upload.php
.htaccess
config.php          aus config.example.php, nicht im Git
upload/.htaccess
upload/*.wav        Aufnahmen, nicht im Git
```

Öffentliche Adresse: `https://schnecki.info/android/upload.php`

Die Aufnahmen liegen im Ordner `upload` neben dem Skript. Dieser Ordner ist per HTTP gesperrt. PHP auf Strato sieht den WinSCP-Pfad `/www/html/...` nicht, deshalb zeigt `upload_dir` in `config.php` auf `__DIR__ . '/upload'`.

Dieselbe Token-Zeichenkette steht in `config.php` auf dem Server und in `cloudcap.properties` beim Build.

## App bauen

JDK 17 und ein Android-SDK werden gebraucht. `compileSdk` ist 37, `minSdk` ist 26.

```
copy cloudcap.properties.example cloudcap.properties
```

In `cloudcap.properties` den Token eintragen. `CLOUDCAP_CHUNK_SECONDS` darf 3, 4 oder 5 sein.

`local.properties` braucht den SDK-Pfad:

```
sdk.dir=D\:\\pfad\\zum\\sdk
```

```
gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Ohne Token zeigt die App einen Hinweis und nimmt nichts auf. Beim ersten Tippen auf Aufnahme fragt Android nach dem Mikrofon.

## Nicht ins Git

`cloudcap.properties`, `local.properties`, `config.php`, der Ordner `.sdk/` und alles unter `build/`.
