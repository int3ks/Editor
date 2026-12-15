using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Automation;
using System.Windows.Threading;

namespace InteksEditor
{
    /// <summary>
    /// Prüft im Hintergrund, ob der OneDrive-Client gerade beschäftigt ist. Solange er das ist, kann eine am Tablet
    /// geänderte Notiz noch fehlen (der Client lädt nur nacheinander, z. B. erst große MP3s). Die App zeigt dann ein
    /// drehendes Sync-Symbol in der Titelleiste.
    ///
    /// Quellen (alle 3 s, eigener STA-Thread, jede einzeln fehlertolerant, eine fehlende zählt nicht):
    ///  1. Status des Ordners Editor: Windows-Eigenschaft System.StorageProviderState, daraus zeigt der Explorer
    ///     die OneDrive-Symbole.
    ///  2. Text am Tray-Symbol per UI Automation, z. B. "OneDrive - Persönlich\nGesichert und synchronisiert".
    ///  3. (auskommentiert) Status des OneDrive-Hauptordners, falls 1. nicht reicht.
    /// </summary>
    internal sealed class OneDriveStatus
    {
        private const int IntervalMs = 3000;

        // System.StorageProviderState: Werte, die "nichts zu tun" bedeuten. Hier beobachtet (Dezember 2026):
        // 1 = nur online, 2 = lokal und synchron, 3 = immer auf diesem Gerät, 10 = Ordner teils lokal.
        // Alles andere (vermutlich 4-6 = Upload/Download ausstehend bzw. läuft, 7/8 = Fehler/Warnung) gilt als beschäftigt.
        private static readonly HashSet<int> IdleStates = new HashSet<int> { 0, 1, 2, 3, 10 };

        // Tray-Text (zweite Zeile). Eindeutig beschäftigt, auch wenn "synchronisiert" darin vorkommt:
        private static readonly string[] BusyWords =
        {
            "wird synchronisiert", "werden synchronisiert", "ausstehend", "verarbeit", "hochgeladen", "heruntergeladen",
            "hochladen", "herunterladen", "wird geladen", "syncing", "processing", "pending", "uploading", "downloading"
        };
        // Sonst gilt OneDrive nur als fertig, wenn einer dieser Texte vorkommt (angehalten, offline, Fehler = beschäftigt):
        private static readonly string[] IdleWords = { "synchronisiert", "auf dem neuesten stand", "up to date", "synced" };

        // Fenster, in denen Windows 10/11 die Tray-Symbole führen (sichtbare Leiste und Überlauf-Bereich).
        private static readonly string[] TrayWindows = { "Shell_TrayWnd", "NotifyIconOverflowWindow", "TopLevelWindowForOverflowXamlIsland" };

        private readonly string notesDir;
        private readonly Dispatcher dispatcher;
        private dynamic shell;
        private bool lastBusy;
        private string lastReason = "";

        /// <summary>Auf dem UI-Thread: beschäftigt ja/nein und Grund (für den Tooltip).</summary>
        public event Action<bool, string> Changed;

        public OneDriveStatus(string notesDir, Dispatcher dispatcher)
        {
            this.notesDir = notesDir.TrimEnd('\\', '/');
            this.dispatcher = dispatcher;
        }

        public void Start()
        {
            var t = new Thread(Loop) { IsBackground = true, Name = "OneDriveStatus" };
            t.SetApartmentState(ApartmentState.STA); // Shell.Application und UI Automation wollen STA
            t.Start();
        }

        private void Loop()
        {
            while (true)
            {
                var reasons = new List<string>();
                try { Check(reasons); } catch { }
                bool busy = reasons.Count > 0;
                string reason = busy ? "OneDrive ist beschäftigt, Änderungen von anderen Geräten können noch fehlen:\n"
                                       + string.Join("\n", reasons) : "";
                if (busy != lastBusy || reason != lastReason)
                {
                    lastBusy = busy;
                    lastReason = reason;
                    try { dispatcher.BeginInvoke(new Action(() => Changed?.Invoke(busy, reason))); } catch { }
                }
                Thread.Sleep(IntervalMs);
            }
        }

        private void Check(List<string> reasons)
        {
            int? s = FolderState(notesDir);
            if (s.HasValue && !IdleStates.Contains(s.Value)) reasons.Add($"Ordner {Path.GetFileName(notesDir)}: Status {s.Value}");

            // Hauptordner: erst einschalten, wenn der Ordner Editor nicht reicht.
            // string root = Path.GetDirectoryName(notesDir);
            // int? r = root == null ? null : FolderState(root);
            // if (r.HasValue && !IdleStates.Contains(r.Value)) reasons.Add($"OneDrive-Hauptordner: Status {r.Value}");

            foreach (string text in TrayStatus())
                if (TrayBusy(text)) reasons.Add("Tray: " + text);
        }

        // ---------------------------------------------------------------- Ordnerstatus

        /// <summary>System.StorageProviderState eines Ordners, null wenn nicht lesbar.</summary>
        private int? FolderState(string path)
        {
            try
            {
                string parent = Path.GetDirectoryName(path), name = Path.GetFileName(path);
                if (string.IsNullOrEmpty(parent) || string.IsNullOrEmpty(name)) return null;
                if (shell == null) shell = Activator.CreateInstance(Type.GetTypeFromProgID("Shell.Application"));
                dynamic folder = shell.Namespace(parent);
                if (folder == null) return null;
                dynamic item = folder.ParseName(name);
                if (item == null) return null;
                object v = item.ExtendedProperty("System.StorageProviderState");
                if (v == null || v is string str && str.Length == 0) return null;
                return Convert.ToInt32(v);
            }
            catch
            {
                shell = null; // beim nächsten Mal neu anlegen
                return null;
            }
        }

        // ---------------------------------------------------------------- Tray-Symbol

        /// <summary>
        /// Statuszeilen der OneDrive-Tray-Symbole (bei mehreren Konten nur "Persönlich", falls vorhanden).
        /// Leer, wenn nichts gefunden (Symbol im eingeklappten Überlauf, Explorer startet neu, OneDrive läuft nicht ...).
        /// </summary>
        private static List<string> TrayStatus()
        {
            var found = new List<string>();
            var isButton = new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Button);
            foreach (string cls in TrayWindows)
            {
                try
                {
                    // Fenster per Win32 holen: eine UIA-Suche über alle Desktop-Fenster wartet bei einem hängenden
                    // Fenster 15 s, wenn die Klasse nicht existiert.
                    IntPtr hwnd = FindWindow(cls, null);
                    if (hwnd == IntPtr.Zero) continue;
                    var win = AutomationElement.FromHandle(hwnd);
                    if (win == null) continue;
                    foreach (AutomationElement b in win.FindAll(TreeScope.Descendants, isButton))
                    {
                        string n;
                        try { n = b.Current.Name; } catch { continue; }
                        // Tray-Symbol: "OneDrive - Persönlich\nStatus". Taskleisten-Knöpfe wie "C:\...\OneDrive\..." fallen raus.
                        if (string.IsNullOrWhiteSpace(n) || !n.TrimStart().StartsWith("OneDrive", StringComparison.OrdinalIgnoreCase)) continue;
                        if (!found.Contains(n)) found.Add(n);
                    }
                }
                catch { }
            }
            var personal = found.Where(n => n.IndexOf("Persönlich", StringComparison.OrdinalIgnoreCase) >= 0
                                         || n.IndexOf("Personal", StringComparison.OrdinalIgnoreCase) >= 0).ToList();
            var result = new List<string>();
            foreach (string n in personal.Count > 0 ? personal : found)
            {
                // Nur Symbole mit Statuszeile auswerten, sonst wissen wir nichts.
                string[] lines = n.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)
                                  .Select(l => l.Trim()).Where(l => l.Length > 0).ToArray();
                if (lines.Length >= 2) result.Add(string.Join(" ", lines.Skip(1)));
            }
            return result;
        }

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr FindWindow(string className, string windowName);

        private static bool TrayBusy(string status)
        {
            string s = status.ToLowerInvariant();
            if (BusyWords.Any(w => s.Contains(w))) return true;
            return !IdleWords.Any(w => s.Contains(w));
        }
    }
}
