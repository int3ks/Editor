# Ideen / offene Punkte

## Windows: Anzeigen, wenn OneDrive noch beschäftigt ist

**Problem (15.12.2026):** Am Handy geschrieben, auf Windows kam der Text nicht an, auch nicht nach mehreren
Neustarts. Der OneDrive-Client war mit dem Hochladen mehrerer MP3s beschäftigt und hatte die neue Fassung der Notiz
noch nicht heruntergeladen. Die App liest nur die Festplatte (FileSystemWatcher + alle 10 s), sie kann also nichts
Neueres sehen. Der Nutzer merkt nicht, dass er warten muss.

**Verworfen:**
- Notizen bevorzugen: Der OneDrive-Client bietet keine Priorität für Dateien oder Ordner.
- Eigener Sync über Graph (wie Android), ob als Hybrid oder ganz: gefällt Tom nicht.

**Umgesetzt (Windows, `OneDriveStatus.cs`):** Neben dem App-Icon in der Titelleiste dreht sich ein Sync-Symbol,
solange OneDrive beschäftigt ist. Der Tooltip des Symbols nennt den Grund. Geprüft wird alle 3 s auf einem eigenen
STA-Thread, jede Quelle einzeln fehlertolerant (eine nicht lesbare Quelle zählt nicht):
1. Status des Ordners `Editor` (`System.StorageProviderState`). Beobachtete Ruhewerte: 1 = nur online,
   2 = lokal und synchron, 3 = immer auf diesem Gerät, 10 = Ordner teils lokal (z. B. der Hauptordner). Alle anderen
   Werte gelten als beschäftigt. Welche Werte beim Sync wirklich kommen, ist noch nicht gesehen (vermutlich 4–6).
2. Text am Tray-Symbol per UI Automation, z. B. „OneDrive - Persönlich“ + „Gesichert und synchronisiert“.
   Bei mehreren Konten zählt nur „Persönlich“/„Personal“. Beschäftigt, wenn die Statuszeile ein Wort wie
   „wird synchronisiert“, „verarbeit“, „hochgeladen“, „heruntergeladen“, „ausstehend“, „syncing“, „processing“ enthält,
   oder wenn sie weder „synchronisiert“ noch „auf dem neuesten Stand“/„up to date“/„synced“ enthält (also auch
   angehalten, offline, Fehler). Ist das Tray-Symbol im eingeklappten Überlauf-Bereich, wird es evtl. nicht gefunden.
   Die Tray-Fenster werden per Win32 `FindWindow` geholt: Eine UIA-Suche über alle Desktop-Fenster hing 15 s.
3. Status des OneDrive-Hauptordners: eingebaut, aber auskommentiert. Einschalten, wenn 1. nicht reicht.

Microsoft dokumentiert die Tray-Texte nicht vollständig. Belegt sind nur „Änderungen werden verarbeitet“
(„Processing changes“) und „Synchronisierung ausstehend“ („Sync pending“), siehe
https://support.microsoft.com/de-DE/onedrive/what-do-the-onedrive-icons-mean.
Weitere Texte, die bei echtem Sync auftauchen, hier nachtragen.

**Test bei laufendem Sync** (alle 2 s den Status vom Hauptordner und vom Ordner `Editor`, beenden mit Strg+C):

```powershell
$sh = New-Object -ComObject Shell.Application; while ($true) { $r = $sh.Namespace((Split-Path $env:OneDrive)).ParseName((Split-Path $env:OneDrive -Leaf)).ExtendedProperty('System.StorageProviderState'); $e = $sh.Namespace($env:OneDrive).ParseName('Editor').ExtendedProperty('System.StorageProviderState'); "$(Get-Date -f HH:mm:ss)  OneDrive: $r   Editor: $e"; Start-Sleep 2 }
```

Dabei am Handy eine Notiz ändern und beobachten: Ändert sich der Wert des Hauptordners während des MP3-Uploads?
Ändert sich der Wert von `Editor`, bevor die Notiz ankommt?
