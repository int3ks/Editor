using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net.Http;
using System.Reflection;
using System.Text.Json;
using System.Threading.Tasks;
using System.Windows;

namespace InteksEditor
{
    /// <summary>
    /// Updates aus den GitHub-Releases von int3ks/editor (Tags "windows-v1.N", ZIP mit Editor.exe), wie Updater.java.
    /// Ablauf: ZIP laden, Editor.exe als Editor.new.exe neben die laufende exe legen, Editor beenden; eine update.bat
    /// wartet auf das Ende des Prozesses, tauscht die exe, startet sie neu und löscht sich selbst.
    /// </summary>
    public static class Updater
    {
        private const string Api = "https://api.github.com/repos/int3ks/editor/releases?per_page=30";
        private const string Prefix = "windows-v1.";

        /// <summary>Nach dem Beenden zu startende update.bat (App.OnExit).</summary>
        public static string PendingBat;

        /// <summary>Eigene Laufnummer N aus Version 1.N; 0 = lokal gebaut (Entwicklerversion).</summary>
        public static int Mine
        {
            get
            {
                var v = Assembly.GetEntryAssembly()?.GetName().Version;
                return v != null && v.Major == 1 ? v.Minor : 0;
            }
        }

        /// <summary>Beim Start höchstens alle 12 Stunden leise prüfen; nicht in Entwicklerversionen.</summary>
        public static void CheckOnStart(Window owner)
        {
            if (Mine == 0) return;
            string stamp = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Editor", "update-check");
            try
            {
                if (File.Exists(stamp) && DateTime.UtcNow - File.GetLastWriteTimeUtc(stamp) < TimeSpan.FromHours(12)) return;
                Directory.CreateDirectory(Path.GetDirectoryName(stamp));
                File.WriteAllText(stamp, DateTime.UtcNow.ToString("o"));
            }
            catch { }
            _ = Check(owner, false);
        }

        public static async Task Check(Window owner, bool interactive)
        {
            try
            {
                using var http = new HttpClient();
                http.DefaultRequestHeaders.UserAgent.ParseAdd("InteksEditor");
                http.DefaultRequestHeaders.Accept.ParseAdd("application/vnd.github+json");
                int best = Mine;
                string url = null;
                using (var doc = JsonDocument.Parse(await http.GetStringAsync(Api)))
                {
                    foreach (var r in doc.RootElement.EnumerateArray())
                    {
                        string tag = r.TryGetProperty("tag_name", out var t) ? t.GetString() ?? "" : "";
                        if (!tag.StartsWith(Prefix) || !int.TryParse(tag.Substring(Prefix.Length), out int n) || n <= best) continue;
                        var zip = r.GetProperty("assets").EnumerateArray()
                            .Select(a => a.GetProperty("browser_download_url").GetString())
                            .FirstOrDefault(u => u != null && u.EndsWith(".zip", StringComparison.OrdinalIgnoreCase));
                        if (zip == null) continue;
                        best = n;
                        url = zip;
                    }
                }
                if (url == null)
                {
                    if (interactive)
                        MessageBox.Show(owner, Mine == 0 ? "Keine Version gefunden." : $"Editor ist aktuell (Version 1.{Mine}).", "Update");
                    return;
                }
                string mine = Mine == 0 ? "Entwicklerversion" : "1." + Mine;
                if (InputBox.Choice(owner, "Update", $"Version 1.{best} ist verfügbar (installiert: {mine}).", "Installieren", "Später") != 0)
                    return;

                string exe = Environment.ProcessPath;
                string newExe = Path.Combine(Path.GetDirectoryName(exe), "Editor.new.exe");
                byte[] data = await http.GetByteArrayAsync(url);
                using (var zip = new ZipArchive(new MemoryStream(data)))
                {
                    var entry = zip.Entries.FirstOrDefault(e => e.Name.Equals("Editor.exe", StringComparison.OrdinalIgnoreCase))
                        ?? throw new InvalidDataException("Editor.exe fehlt im ZIP");
                    entry.ExtractToFile(newExe, true);
                }

                int pid = Environment.ProcessId;
                string bat = Path.Combine(Path.GetTempPath(), "editor-update.bat");
                // ping statt timeout: timeout geht ohne Konsole nicht
                File.WriteAllText(bat, string.Join("\r\n",
                    "@echo off",
                    "chcp 65001 >nul",
                    "set n=0",
                    ":wait",
                    $"tasklist /fi \"PID eq {pid}\" 2>nul | find \"{pid}\" >nul || goto move",
                    "ping -n 2 127.0.0.1 >nul",
                    "goto wait",
                    ":move",
                    $"move /y \"{newExe}\" \"{exe}\" >nul 2>&1",
                    "if not errorlevel 1 goto start",
                    "set /a n+=1",
                    "if %n% geq 30 goto start",
                    "ping -n 2 127.0.0.1 >nul",
                    "goto move",
                    ":start",
                    $"start \"\" \"{exe}\"",
                    "(goto) 2>nul & del \"%~f0\"",
                    ""));
                PendingBat = bat;
                owner.Close();
                Application.Current.Shutdown();
            }
            catch (Exception ex)
            {
                if (interactive) MessageBox.Show(owner, "Update fehlgeschlagen: " + ex.Message, "Update");
            }
        }

        /// <summary>Aus App.OnExit: update.bat unsichtbar starten (wartet selbst auf das Prozessende).</summary>
        public static void RunPending()
        {
            if (PendingBat == null) return;
            try
            {
                Process.Start(new ProcessStartInfo("cmd.exe", $"/c \"{PendingBat}\"") { CreateNoWindow = true, UseShellExecute = false });
            }
            catch { }
        }
    }
}
