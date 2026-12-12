# Editor

Notiz-/Texteditor von Tom im Notepad++-Stil, ersetzt Notepad++. Öffentliches Repo, zwei Apps mit gleichem Look:
`android/` (Java, Paket/App-ID `org.inteks.editor`, targetSdk 34) und `windows/Editor/` (.NET 8 WPF + AvalonEdit).

## Token sparen / Arbeitsweise

- Tom: Deutsch, auf Augenhöhe; erst Brainstorming, er sagt, wann gebaut wird; Token sparen (teure Aktionen vorher
  fragen, gezielt lesen, Tests nur nach größeren Umbauten); Builds nicht abwarten. Details nach `docs/`.
- Direkt auf master; Commits ausführlich beschreiben.
- Öffentlich: **nie Schlüssel, Passwörter oder Tokens einchecken** (Signatur nur über Secrets
  `ANDROID_KEYSTORE_BASE64`/`ANDROID_KEYSTORE_PASSWORD`, Zertifikat-SHA-256 steht im Workflow).

## Notizen-Sync (beide Apps gleich)

- Jeder neue Tab „neu N“ = Datei `neu N.txt` im OneDrive-Ordner `Editor` (PC: `%OneDrive%\Editor`, Tablet: Graph).
- Automatisch speichern (Windows 1 s, Android 1,5 s nach der letzten Änderung). Windows: FileSystemWatcher +
  alle 10 s; Android: alle 5 s Abgleich, Hochladen nur mit passendem eTag.
- Hier und dort geändert -> lokale Fassung als `… (Konflikt <Gerät>)` behalten, nie still überschreiben.
- Tab einer Notiz schließen = Notiz löschen (Papierkorb). Andere Dateien: normal speichern (Strg+S).
- Kodierung/Zeilenende bleiben erhalten (`TextCodec` in beiden Apps). Alle Tabs inkl. ungespeichertem Text werden
  laufend gesichert (Android `files/editor_state.json`, Windows `%LocalAppData%\Editor\state.json`).
- Android-OneDrive: App-Registrierung von HeadSpark mitbenutzt (`OneDrive.CLIENT_ID`, Umleitung nativeclient).

## Releases

Push auf master baut nur die geänderte Plattform: `android-v1.N` (APK, Updater in der App) bzw. `windows-v1.N`
(einzelne `Editor.exe`, self-contained). N = Laufnummer des jeweiligen Workflows.

## Bauen

- Android: `cd android && ./gradlew assembleRelease` (ohne Schlüssel-Umgebung mit Debug-Schlüssel signiert).
- Windows: `dotnet build windows/Editor` (auf Linux dank EnableWindowsTargeting nur bauen, nicht starten).
