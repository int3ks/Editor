using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Media;
using Microsoft.Win32;

namespace InteksEditor
{
    /// <summary>
    /// Editor als Standard-App für Textdateitypen registrieren (nur HKCU, keine Adminrechte).
    /// Schreibt ProgID "InteksEditor.Text", OpenWithProgids, Capabilities/RegisteredApplications und den
    /// Standardwert von HKCU\Software\Classes\.ext. Eine alte Benutzerauswahl (UserChoice) wird entfernt, damit
    /// Windows die neue Zuordnung nimmt; wo Windows das nicht zulässt, hilft der Einstellungen-Dialog.
    /// Ausführbare Typen (.bat, .cmd, .reg, .js, .vbs, .py, .sh) und .html fehlen absichtlich (Doppelklick soll
    /// ausführen/anzeigen). Vorauswahl: bisherige Notepad-Typen immer; die anderen nur, wenn sie noch keiner App
    /// (oder schon Notepad, Notepad++ oder uns) zugeordnet sind.
    /// </summary>
    public static class FileAssoc
    {
        public const string ProgId = "InteksEditor.Text";
        private const string AppName = "Editor";
        private const string CapKey = @"Software\InteksEditor\Capabilities";

        /// <summary>Gruppen: Titel, Endungen, true = immer vorausgewählt.</summary>
        public static readonly (string Title, string[] Exts, bool AlwaysOn)[] Groups =
        {
            ("Bisher Notepad", new[] { ".txt", ".log", ".ini", ".inf", ".ps1", ".nfo" }, true),
            ("Konfiguration und Daten", new[] { ".json", ".xml", ".csv", ".md", ".yaml", ".yml", ".toml", ".cfg", ".conf",
                ".config", ".properties", ".env", ".gitignore", ".editorconfig" }, false),
            ("Quelltext", new[] { ".cs", ".java", ".gradle", ".sql", ".css" }, false),
        };

        public static IEnumerable<string> Extensions => Groups.SelectMany(g => g.Exts);

        [DllImport("shell32.dll")]
        private static extern void SHChangeNotify(int wEventId, int uFlags, IntPtr dwItem1, IntPtr dwItem2);

        [DllImport("shlwapi.dll", CharSet = CharSet.Unicode)]
        private static extern int AssocQueryString(int flags, int str, string assoc, string extra, StringBuilder outStr, ref uint outLen);

        private static string Query(string ext, int what)
        {
            var sb = new StringBuilder(1024);
            uint len = (uint)sb.Capacity;
            return AssocQueryString(0, what, ext, "open", sb, ref len) == 0 && sb.Length > 0 ? sb.ToString() : null;
        }

        /// <summary>Wem Windows die Endung beim Doppelklick gibt: App-Name (null = niemandem) und ob das
        /// Notepad oder wir selbst sind.</summary>
        public static (string App, bool Free) Current(string ext)
        {
            string exe = Query(ext, 2);   // ASSOCSTR_EXECUTABLE
            string name = Query(ext, 4);  // ASSOCSTR_FRIENDLYAPPNAME
            if (exe == null && name == null) return (null, true);
            string file = System.IO.Path.GetFileName(exe ?? "");
            if (file.Equals("OpenWith.exe", StringComparison.OrdinalIgnoreCase)) return (null, true); // "App auswählen"
            bool free = file.Equals("notepad.exe", StringComparison.OrdinalIgnoreCase)
                || file.Equals("notepad++.exe", StringComparison.OrdinalIgnoreCase) // Editor ersetzt Notepad++
                || string.Equals(exe, Environment.ProcessPath, StringComparison.OrdinalIgnoreCase)
                || name == "Notepad" || name == "Editor"; // Notepad heißt auf Deutsch auch "Editor"
            return (name ?? file, free);
        }

        /// <summary>Aktuelle Windows-Zuordnung zeigt auf uns?</summary>
        /// <summary>Öffnet Windows die Endung per Doppelklick wirklich mit uns? (tatsächliche Zuordnung, nicht nur
        /// unser Registry-Eintrag: Windows 10/11 nimmt den bei Typen mit bisheriger App oft nicht an.)</summary>
        public static bool IsOurs(string ext) =>
            string.Equals(Query(ext, 2), Environment.ProcessPath, StringComparison.OrdinalIgnoreCase);

        /// <summary>Registriert die gewählten Endungen, entfernt die abgewählten. Rückgabe: Endungen, bei denen
        /// Windows weiterhin eine andere App nimmt.</summary>
        public static List<string> Apply(ICollection<string> selected)
        {
            string exe = Environment.ProcessPath;
            using (var k = Registry.CurrentUser.CreateSubKey($@"Software\Classes\{ProgId}"))
            {
                k.SetValue("", "Textdatei (Editor)");
                using (var icon = k.CreateSubKey("DefaultIcon")) icon.SetValue("", $"\"{exe}\",0");
                using (var cmd = k.CreateSubKey(@"shell\open\command")) cmd.SetValue("", $"\"{exe}\" \"%1\"");
            }
            using (var k = Registry.CurrentUser.CreateSubKey(@"Software\Classes\Applications\Editor.exe"))
            {
                k.SetValue("FriendlyAppName", AppName);
                using (var cmd = k.CreateSubKey(@"shell\open\command")) cmd.SetValue("", $"\"{exe}\" \"%1\"");
                k.DeleteSubKeyTree("SupportedTypes", false);
                using var st = k.CreateSubKey("SupportedTypes");
                foreach (var ext in selected) st.SetValue(ext, "");
            }
            using (var cap = Registry.CurrentUser.CreateSubKey(CapKey))
            {
                cap.SetValue("ApplicationName", AppName);
                cap.SetValue("ApplicationDescription", "Texteditor im Notepad++-Stil");
                cap.DeleteSubKeyTree("FileAssociations", false);
                using var fa = cap.CreateSubKey("FileAssociations");
                foreach (var ext in selected) fa.SetValue(ext, ProgId);
            }
            using (var ra = Registry.CurrentUser.CreateSubKey(@"Software\RegisteredApplications"))
                ra.SetValue(AppName, CapKey);

            foreach (var ext in Extensions)
            {
                using var k = Registry.CurrentUser.CreateSubKey($@"Software\Classes\{ext}");
                using var owp = k.CreateSubKey("OpenWithProgids");
                if (selected.Contains(ext))
                {
                    k.SetValue("", ProgId);
                    owp.SetValue(ProgId, Array.Empty<byte>(), RegistryValueKind.None);
                    // alte Benutzerauswahl weg, sonst bleibt Windows bei der bisherigen App
                    string fe = $@"Software\Microsoft\Windows\CurrentVersion\Explorer\FileExts\{ext}";
                    foreach (var sub in new[] { "UserChoice", "UserChoiceLatest" })
                        try { Registry.CurrentUser.DeleteSubKeyTree($@"{fe}\{sub}", false); } catch { }
                }
                else
                {
                    if (k.GetValue("") as string == ProgId) k.DeleteValue("", false);
                    owp.DeleteValue(ProgId, false);
                }
            }
            SHChangeNotify(0x08000000, 0, IntPtr.Zero, IntPtr.Zero); // SHCNE_ASSOCCHANGED
            return selected.Where(e => !IsOurs(e)).ToList();
        }

        /// <summary>Dialog: alle Typen als Checkbox (Standard: alle an), Abbrechen / Übernehmen.</summary>
        public static void ShowDialog(Window owner)
        {
            var bar = new SolidColorBrush(Color.FromRgb(0x2D, 0x2D, 0x30));
            var text = new SolidColorBrush(Color.FromRgb(0xE0, 0xE0, 0xE0));
            var w = new Window
            {
                Title = "Öffnen mit – Editor als Standard-App", Owner = owner, Width = 600, SizeToContent = SizeToContent.Height,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, ResizeMode = ResizeMode.NoResize,
                Background = bar, ShowInTaskbar = false
            };
            var gray = new SolidColorBrush(Color.FromRgb(0x9A, 0x9A, 0x9A));
            var boxes = new List<CheckBox>();
            var groupsPanel = new StackPanel();
            foreach (var g in Groups)
            {
                var head = new CheckBox { Content = g.Title, Foreground = text, FontSize = 14, FontWeight = FontWeights.Bold,
                    Margin = new Thickness(0, 6, 0, 2) };
                var grid = new UniformGrid { Columns = 3, Margin = new Thickness(22, 0, 0, 6) };
                var members = new List<CheckBox>();
                foreach (var ext in g.Exts)
                {
                    var (app, free) = Current(ext);
                    var label = new StackPanel { Orientation = Orientation.Horizontal };
                    label.Children.Add(new TextBlock { Text = ext, Foreground = text });
                    label.Children.Add(new TextBlock { Text = "  " + (app ?? "frei"), Foreground = gray, FontSize = 12,
                        VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = 110 });
                    var b = new CheckBox { Content = label, Tag = ext, IsChecked = g.AlwaysOn || free, FontSize = 14,
                        Margin = new Thickness(0, 3, 0, 3), ToolTip = app == null ? "bisher keiner App zugeordnet" : "bisher: " + app };
                    members.Add(b);
                    grid.Children.Add(b);
                }
                // Gruppenhaken: an/aus für alle; bei gemischter Auswahl Zwischenzustand
                void Sync() => head.IsChecked = members.All(m => m.IsChecked == true) ? true
                    : members.All(m => m.IsChecked != true) ? false : (bool?)null;
                members.ForEach(m => { m.Checked += (s, e) => Sync(); m.Unchecked += (s, e) => Sync(); });
                head.Click += (s, e) => { bool on = head.IsChecked == true; members.ForEach(m => m.IsChecked = on); Sync(); };
                Sync();
                boxes.AddRange(members);
                groupsPanel.Children.Add(head);
                groupsPanel.Children.Add(grid);
            }

            var apply = new Button { Content = "Übernehmen", IsDefault = true, MinWidth = 90, Padding = new Thickness(8, 2, 8, 2), Margin = new Thickness(0, 0, 8, 0) };
            var cancel = new Button { Content = "Abbrechen", IsCancel = true, MinWidth = 90, Padding = new Thickness(8, 2, 8, 2) };
            apply.Click += (s, e) => w.DialogResult = true;
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
            buttons.Children.Add(apply);
            buttons.Children.Add(cancel);

            var panel = new StackPanel { Margin = new Thickness(14) };
            panel.Children.Add(new TextBlock
            {
                Text = "Diese Dateitypen per Doppelklick mit Editor öffnen (abgewählte werden wieder abgemeldet):",
                Foreground = text, FontSize = 14, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 8)
            });
            panel.Children.Add(groupsPanel);
            panel.Children.Add(new TextBlock
            {
                Text = "Vorausgewählt: bisherige Notepad-Typen und alle, die noch keiner App oder Notepad++ gehören.",
                Foreground = gray, FontSize = 12, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 4, 0, 12)
            });
            panel.Children.Add(buttons);
            w.Content = panel;
            if (w.ShowDialog() != true) return;

            List<string> rest;
            try { rest = Apply(boxes.Where(b => b.IsChecked == true).Select(b => (string)b.Tag).ToList()); }
            catch (Exception ex) { MessageBox.Show(owner, "Registrieren fehlgeschlagen:\n" + ex.Message, "Editor"); return; }

            if (rest.Count == 0)
            {
                MessageBox.Show(owner, "Fertig – Editor ist jetzt Standard-App für die gewählten Dateitypen.", "Editor");
                return;
            }
            int r = InputBox.Choice(owner, "Editor",
                "Editor ist registriert. Für diese Typen lässt Windows die Standard-App aber nur von dir selbst setzen:\n\n" +
                string.Join(" ", rest) +
                "\n\n„Einstellungen öffnen“ zeigt die Standard-Apps von Editor – dort oben „Als Standard festlegen“ " +
                "klicken, dann gilt Editor für alle gewählten Typen.",
                "Einstellungen öffnen", "Schließen");
            if (r == 0)
                try { Process.Start(new ProcessStartInfo("ms-settings:defaultapps?registeredAppUser=" + AppName) { UseShellExecute = true }); } catch { }
        }
    }
}
