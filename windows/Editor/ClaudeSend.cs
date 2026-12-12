using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text;
using System.Runtime.InteropServices;
using System.Windows;

namespace InteksEditor
{
    /// <summary>
    /// "An Claude senden": Text in die Zwischenablage, dann Claude-Desktop-App öffnen - entweder nur nach vorne holen
    /// (läuft sie nicht: über claude:// starten) oder gezielt über die Links aus Claudes Sprungliste in der Taskleiste
    /// (neuer Chat, neue Code-Sitzung in einem Projekt, Sitzung fortsetzen). Eingefügt wird von Hand mit Strg+V, so
    /// lässt sich ein Verklicken einfach abbrechen. Die Links sind nicht offiziell dokumentiert; fehlen sie, bleiben
    /// "Neuer Chat", "Neue Code-Sitzung" und "nur nach vorne holen".
    /// </summary>
    public static class ClaudeSend
    {
        [DllImport("user32.dll")] private static extern bool SetForegroundWindow(IntPtr h);
        [DllImport("user32.dll")] private static extern bool ShowWindow(IntPtr h, int cmd);
        [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr h);

        public class Target
        {
            public string Label, Url; // Url null = nur nach vorne holen
        }

        /// <summary>Ziele fürs Menü, Gruppen durch null getrennt. folder = Projektordner der aktuellen Datei (oder null).</summary>
        public static List<Target> Targets(string folder)
        {
            var list = new List<Target>
            {
                new Target { Label = "Neuer Chat", Url = "claude://claude.ai/new?surface=chat" },
                new Target { Label = "Neue Code-Sitzung", Url = "claude://code/new" },
            };
            var jump = ReadJumpList();
            var projects = new List<Target>();
            var known = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var (url, title) in jump.Where(j => j.Url.StartsWith("claude://code/new?folder=")))
            {
                string f = Uri.UnescapeDataString(url.Substring("claude://code/new?folder=".Length).Split('&')[0]);
                known.Add(f.TrimEnd('\\'));
                projects.Add(new Target { Label = "Neue Code-Sitzung in " + (title ?? Path.GetFileName(f)), Url = url });
            }
            if (folder != null && known.Add(folder.TrimEnd('\\')))
                projects.Insert(0, new Target
                {
                    Label = "Neue Code-Sitzung in " + Path.GetFileName(folder.TrimEnd('\\')),
                    Url = "claude://code/new?folder=" + Uri.EscapeDataString(folder)
                });
            if (projects.Count > 0) { list.Add(null); list.AddRange(projects); }
            var sessions = jump.Where(j => j.Url.StartsWith("claude://code/continue?"))
                .Select(j => new Target { Label = j.Title ?? "Letzte Code-Sitzung fortsetzen", Url = j.Url }).ToList();
            if (sessions.Count > 0) { list.Add(null); list.AddRange(sessions); }
            list.Add(null);
            list.Add(new Target { Label = "Nur kopieren und Claude nach vorne" });
            return list;
        }

        public static bool IsContinue(Target t) => t?.Url != null && t.Url.StartsWith("claude://code/continue?");

        /// <summary>Projektordner zur Datei: nächster Ordner mit .git darüber, sonst der Ordner der Datei.</summary>
        public static string ProjectFolder(string file)
        {
            if (string.IsNullOrEmpty(file)) return null;
            string dir = Path.GetDirectoryName(file);
            for (var d = dir; d != null; d = Path.GetDirectoryName(d))
                if (Directory.Exists(Path.Combine(d, ".git"))) return d;
            return dir;
        }

        /// <summary>Text kopieren und Ziel öffnen (Url null = nur nach vorne). Rückgabe: Hinweis für die Statusleiste.</summary>
        public static string Send(string text, Target target)
        {
            string r = Copy(text);
            if (r != null) return r;
            if (target?.Url == null) return Front();
            try { Process.Start(new ProcessStartInfo(target.Url) { UseShellExecute = true }); }
            catch { return Front(); }
            return $"Prompt kopiert – „{target.Label}“ wird geöffnet, dann Strg+V.";
        }

        /// <summary>Rückgabe: Hinweis für die Statusleiste.</summary>
        public static string Send(string text)
        {
            string r = Copy(text);
            return r ?? Front();
        }

        private static string Copy(string text)
        {
            if (string.IsNullOrWhiteSpace(text)) return "Nichts zum Senden – Text markieren oder in den Tab schreiben.";
            bool copied = false;
            for (int i = 0; i < 5 && !copied; i++) // Zwischenablage ist manchmal kurz von einem anderen Programm belegt
            {
                try { Clipboard.SetText(text); copied = true; }
                catch { System.Threading.Thread.Sleep(50); }
            }
            if (!copied) return "Zwischenablage gerade belegt – bitte nochmal versuchen.";
            return null;
        }

        private static string Front()
        {
            if (!Activate())
            {
                try { Process.Start(new ProcessStartInfo("claude://") { UseShellExecute = true }); }
                catch { return "Prompt kopiert – Claude-App nicht gefunden, bitte selbst öffnen und Strg+V."; }
            }
            return "Prompt kopiert – in Claude Chat oder Code-Session wählen, dann Strg+V.";
        }

        /// <summary>Sichtbares Claude-Fenster nach vorne holen.</summary>
        private static bool Activate()
        {
            // claude.exe heißt auch Claude Code (Kommandozeile) - das ist nicht gemeint
            var p = Process.GetProcessesByName("claude").FirstOrDefault(x => x.MainWindowHandle != IntPtr.Zero && !IsClaudeCode(x));
            if (p == null) return false;
            IntPtr h = p.MainWindowHandle;
            if (IsIconic(h)) ShowWindow(h, 9); // SW_RESTORE
            return SetForegroundWindow(h);
        }

        // ------------------------------------------------------------ Sprungliste der Claude-App lesen

        /// <summary>Links (ohne "&amp;source=jump_list") und Titel aus Claudes Sprungliste (CustomDestinations).
        /// Jeder Eintrag ist eine Verknüpfung: Argument = claude://-Link, Titel = Eigenschaft System.Title.</summary>
        public static List<(string Url, string Title)> ReadJumpList()
        {
            var result = new List<(string, string)>();
            try
            {
                string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                    @"Microsoft\Windows\Recent\CustomDestinations");
                byte[] marker = Encoding.Unicode.GetBytes("claude://");
                foreach (var file in Directory.EnumerateFiles(dir, "*.customDestinations-ms"))
                {
                    byte[] b = File.ReadAllBytes(file);
                    var starts = new List<int>();
                    for (int i = IndexOf(b, marker, 0); i >= 0; i = IndexOf(b, marker, i + 2)) starts.Add(i);
                    for (int k = 0; k < starts.Count; k++)
                    {
                        string url = ReadUrl(b, starts[k]);
                        if (url == null || result.Any(r => r.Item1 == url)) continue;
                        int end = k + 1 < starts.Count ? starts[k + 1] : b.Length;
                        result.Add((url, ReadTitle(b, starts[k], end)));
                    }
                    if (result.Count > 0) break; // nur die Datei der Claude-App
                }
            }
            catch { }
            return result;
        }

        private static string ReadUrl(byte[] b, int p)
        {
            var sb = new StringBuilder();
            for (int i = p; i + 1 < b.Length && sb.Length < 2000; i += 2)
            {
                char c = (char)(b[i] | b[i + 1] << 8);
                if (c < 0x21 || c > 0x7E) return null;
                sb.Append(c);
                string s = sb.ToString();
                foreach (var tail in new[] { "&source=jump_list", "?source=jump_list" })
                    if (s.EndsWith(tail)) return s.Substring(0, s.Length - tail.Length);
            }
            return null;
        }

        // Eigenschaftssatz FMTID F29F85E0-4FF9-1068-AB91-08002B27B3D9 (SummaryInformation), PID 2 = Titel
        private static readonly byte[] TitleFmtid = new Guid("F29F85E0-4FF9-1068-AB91-08002B27B3D9").ToByteArray();

        private static string ReadTitle(byte[] b, int from, int to)
        {
            int g = IndexOf(b, TitleFmtid, from);
            if (g < 0 || g >= to) return null;
            int pos = g + 16;
            for (int n = 0; n < 32 && pos + 17 <= b.Length; n++)
            {
                int size = BitConverter.ToInt32(b, pos);
                if (size <= 0) break;
                int pid = BitConverter.ToInt32(b, pos + 4);
                int vt = BitConverter.ToUInt16(b, pos + 9);
                if (pid == 2 && vt == 0x1F) // VT_LPWSTR: Länge in Zeichen inkl. Null, dann UTF-16
                {
                    int len = BitConverter.ToInt32(b, pos + 13);
                    if (len <= 1 || len > 500 || pos + 17 + (len - 1) * 2 > b.Length) return null;
                    return Encoding.Unicode.GetString(b, pos + 17, (len - 1) * 2);
                }
                pos += size;
            }
            return null;
        }

        private static int IndexOf(byte[] b, byte[] pat, int from)
        {
            for (int i = Math.Max(0, from); i <= b.Length - pat.Length; i++)
            {
                int j = 0;
                while (j < pat.Length && b[i + j] == pat[j]) j++;
                if (j == pat.Length) return i;
            }
            return -1;
        }

        private static bool IsClaudeCode(Process p)
        {
            try { return (p.MainModule?.FileName ?? "").Contains("claude-code", StringComparison.OrdinalIgnoreCase); }
            catch { return false; }
        }
    }
}
