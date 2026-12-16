using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;
using ICSharpCode.AvalonEdit.Document;
using ICSharpCode.AvalonEdit.Search;
using Microsoft.Win32;

namespace InteksEditor
{
    /// <summary>
    /// Editor im Stil der Android-App (gleiche Farben, Tabs, Statuszeile, Tastenkürzel).
    /// Notizen: jeder neue Tab ("neu N") ist eine Datei im Notizordner %OneDrive%\Editor - wird 1 s nach der letzten
    /// Änderung gespeichert; der OneDrive-Client synchronisiert, ein FileSystemWatcher holt Änderungen von Tablet/
    /// anderem PC live herein. Hier und dort gleichzeitig geändert -> lokale Fassung als "… (Konflikt PC)" erhalten.
    /// Andere Dateien (Öffnen, Doppelklick im Explorer) werden normal mit Strg+S gespeichert.
    /// Alle Tabs samt ungespeichertem Text liegen laufend in %LocalAppData%\Editor\state.json.
    /// </summary>
    public partial class MainWindow : Window
    {
        private class Doc
        {
            public string Name;          // Dateiname (Notiz: im Notizordner)
            public string Path;          // voller Pfad; null = noch nie gespeichert
            public bool Note;
            public TextDocument Document;
            public TextCodec Codec = new TextCodec();
            public bool Dirty, Muting;
            public int Caret;
            public double ScrollX, ScrollY;
            public string SyncedText;    // Notiz: Stand der Datei auf der Platte (gegen Schein-Konflikte)
            public DateTime FileTime;    // andere Dateien: Änderungszeit beim Laden/Speichern
            public long FileSize = -1;   // andere Dateien: Größe beim Laden/Speichern
            public bool Missing;         // Datei fehlt, schon nachgefragt
            public bool JumpHint;        // nach externem Neuladen: "ans Ende"-Knopf zeigen
            public Border Tab;
            public TextBlock Title;
            public bool Marked;          // mit Strg+Klick als zweiter Tab zum Vergleichen markiert
            public string PendingExt;    // andere Dateien: neuer Dateityp, Umbenennen erst beim Speichern (mit Nachfrage)
        }

        private const int MaxBytes = 8 * 1024 * 1024;
        private readonly List<Doc> docs = new List<Doc>();
        private Doc cur;
        private readonly string notesDir;
        private readonly string statePath;
        private FileSystemWatcher watcher;
        private readonly DispatcherTimer stateTimer, autosaveTimer, reconcileTimer, watchDebounce;
        private readonly Dictionary<string, DateTime> recentlyDeleted = new Dictionary<string, DateTime>(StringComparer.OrdinalIgnoreCase);
        private SearchPanel search;
        private bool dark = true, wrap, numbers = true, restoring;
        private double fontSize = 14;
        private string fontFamily = "Consolas";
        private bool special, emojiCodes;
        private readonly CodeGenerator codeGen = new CodeGenerator();
        private readonly EolRenderer eolRenderer = new EolRenderer();
        private readonly GutterMargin gutter = new GutterMargin();
        private readonly Border gutterGap = new Border { Width = 6 }; // Abstand Zahlen -> Text

        public MainWindow()
        {
            InitializeComponent();
            notesDir = FindNotesDir();
            Directory.CreateDirectory(notesDir);
            string appDir = System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Editor");
            Directory.CreateDirectory(appDir);
            statePath = System.IO.Path.Combine(appDir, "state.json");

            search = SearchPanel.Install(Ed);
            Ed.Options.ConvertTabsToSpaces = false;
            Ed.Options.EnableHyperlinks = true; // Links unterstrichen, Strg+Klick öffnet im Standardbrowser
            Ed.Options.EnableEmailHyperlinks = false;
            Ed.Options.HighlightCurrentLine = false;
            Ed.TextArea.Caret.PositionChanged += (s, e) => UpdateStatus();
            Ed.TextArea.SelectionChanged += (s, e) => UpdateStatus();
            Ed.PreviewMouseWheel += Ed_Wheel;
            // Klick ins Dokument: zugehörigen Tab sichtbar scrollen, falls die Tab-Leiste weggescrollt war
            Ed.PreviewMouseDown += (s, e) => ShowTab(cur);

            stateTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1000) };
            stateTimer.Tick += (s, e) => { stateTimer.Stop(); SaveState(); };
            autosaveTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1000) };
            autosaveTimer.Tick += (s, e) => { autosaveTimer.Stop(); AutosaveNotes(); };
            watchDebounce = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(400) };
            watchDebounce.Tick += (s, e) => { watchDebounce.Stop(); ReconcileNotes(); };
            reconcileTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(10) }; // falls ein Ereignis verloren geht
            reconcileTimer.Tick += (s, e) => ReconcileNotes();

            LoadState();
            ApplyColors();
            ReconcileNotes();
            if (docs.Count == 0) NewNote();
            if (cur == null) Select(docs[0]);
            StartWatcher();
            reconcileTimer.Start();

            PreviewKeyDown += Window_PreviewKeyDown;
            Closing += (s, e) => { AutosaveNotes(); SaveState(); };
            Activated += (s, e) => { CheckExternalChanges(); ReconcileNotes(); };
            Ed.TextArea.TextView.ScrollOffsetChanged += (s, e) => UpdateJumpHint();
            Ed.TextArea.TextView.ElementGenerators.Add(codeGen);
            codeGen.CodeClicked = (off, len) => CharCode(off, len);
            Ed.TextArea.TextView.BackgroundRenderers.Add(eolRenderer);
            SourceInitialized += (s, e) => DarkTitleBar();
            StateChanged += (s, e) => SyncMaxGlyph();
            Loaded += (s, e) => Updater.CheckOnStart(this);

            var oneDrive = new OneDriveStatus(notesDir, Dispatcher);
            oneDrive.Changed += ShowSyncBusy;
            oneDrive.Start();
        }

        /// <summary>Sync-Symbol neben dem App-Icon: dreht sich, solange OneDrive beschäftigt ist.</summary>
        private void ShowSyncBusy(bool busy, string reason)
        {
            SyncIcon.ToolTip = busy ? reason : null;
            if (busy == (SyncIcon.Visibility == Visibility.Visible)) return;
            if (busy)
            {
                SyncIcon.Visibility = Visibility.Visible;
                SyncRot.BeginAnimation(RotateTransform.AngleProperty, new System.Windows.Media.Animation.DoubleAnimation(0, 360,
                    TimeSpan.FromSeconds(1.5)) { RepeatBehavior = System.Windows.Media.Animation.RepeatBehavior.Forever });
            }
            else
            {
                SyncRot.BeginAnimation(RotateTransform.AngleProperty, null);
                SyncIcon.Visibility = Visibility.Collapsed;
            }
        }

        // ---------------------------------------------------------------- Notizordner

        private static string FindNotesDir()
        {
            string od = Environment.GetEnvironmentVariable("OneDriveConsumer");
            if (string.IsNullOrEmpty(od) || !Directory.Exists(od)) od = Environment.GetEnvironmentVariable("OneDrive");
            if (string.IsNullOrEmpty(od) || !Directory.Exists(od)) od = Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
            return System.IO.Path.Combine(od, "Editor");
        }

        private void StartWatcher()
        {
            watcher = new FileSystemWatcher(notesDir)
            {
                IncludeSubdirectories = false,
                NotifyFilter = NotifyFilters.FileName | NotifyFilters.LastWrite | NotifyFilters.Size
            };
            FileSystemEventHandler h = (s, e) => Dispatcher.BeginInvoke(new Action(() => { watchDebounce.Stop(); watchDebounce.Start(); }));
            watcher.Changed += h;
            watcher.Created += h;
            watcher.Deleted += h;
            watcher.Renamed += (s, e) => h(s, e);
            watcher.EnableRaisingEvents = true;
        }

        private static bool IsNoteFile(string name) =>
            !name.StartsWith(".") && !name.StartsWith("~$") && !name.EndsWith(".tmp", StringComparison.OrdinalIgnoreCase);

        /// <summary>Notizordner mit den Tabs abgleichen (neue, geänderte, gelöschte Dateien).</summary>
        private void ReconcileNotes()
        {
            if (restoring) return;
            string[] files;
            try { files = Directory.GetFiles(notesDir); } catch { return; }
            bool changed = false;
            var present = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (string f in files)
            {
                string name = System.IO.Path.GetFileName(f);
                if (!IsNoteFile(name)) continue;
                present.Add(name);
                if (recentlyDeleted.TryGetValue(name, out var t) && DateTime.Now - t < TimeSpan.FromSeconds(30)) continue;
                Doc d = docs.FirstOrDefault(x => x.Note && string.Equals(x.Name, name, StringComparison.OrdinalIgnoreCase));
                TextCodec c;
                try
                {
                    var info = new FileInfo(f);
                    if (info.Length > MaxBytes) continue;
                    c = TextCodec.Decode(File.ReadAllBytes(f));
                }
                catch { continue; } // gerade gesperrt (OneDrive schreibt) -> beim nächsten Mal
                if (d == null)
                {
                    var n = AddDoc(name, f, true, c);
                    n.SyncedText = c.Text;
                    changed = true;
                }
                else if (c.Text == d.SyncedText)
                {
                    continue; // unverändert (auch: eigenes Speichern)
                }
                else if (!d.Dirty)
                {
                    ReplaceText(d, c); // woanders geändert -> übernehmen
                    d.SyncedText = c.Text;
                    changed = true;
                }
                else
                {
                    // hier und dort geändert: lokale Fassung als Konfliktkopie, Fassung von der Platte übernehmen
                    d.Name = ConflictName(d.Name);
                    d.Path = System.IO.Path.Combine(notesDir, d.Name);
                    d.SyncedText = null;
                    var n = AddDoc(name, f, true, c, docs.IndexOf(d));
                    n.SyncedText = c.Text;
                    autosaveTimer.Start();
                    changed = true;
                }
            }
            // woanders gelöscht
            foreach (Doc d in docs.ToList())
            {
                if (!d.Note || present.Contains(d.Name) || d.SyncedText == null) continue;
                if (!d.Dirty) RemoveDoc(d);
                else d.SyncedText = null; // hier geändert -> wird neu angelegt
                changed = true;
            }
            if (changed)
            {
                if (cur == null || !docs.Contains(cur))
                {
                    if (docs.Count == 0) NewNote();
                    Select(docs[0]);
                }
                RefreshTabs();
                ScheduleState();
            }
        }

        private void AutosaveNotes()
        {
            foreach (Doc d in docs.Where(x => x.Note && x.Dirty).ToList())
            {
                try
                {
                    string text = TextCodec.Normalize(d.Document.Text);
                    d.Path = System.IO.Path.Combine(notesDir, d.Name);
                    File.WriteAllBytes(d.Path, d.Codec.Encode(text));
                    d.SyncedText = text;
                    d.Dirty = false;
                }
                catch
                {
                    autosaveTimer.Start(); // gesperrt -> gleich nochmal
                }
            }
            RefreshTabs();
            ScheduleState();
        }

        private string ConflictName(string name)
        {
            string ext = System.IO.Path.GetExtension(name), b = System.IO.Path.GetFileNameWithoutExtension(name);
            string n = $"{b} (Konflikt {Environment.MachineName}){ext}";
            for (int i = 2; NameTaken(n); i++) n = $"{b} (Konflikt {Environment.MachineName} {i}){ext}";
            return n;
        }

        private bool NameTaken(string n) =>
            docs.Any(d => d.Note && string.Equals(d.Name, n, StringComparison.OrdinalIgnoreCase))
            || File.Exists(System.IO.Path.Combine(notesDir, n));

        // ---------------------------------------------------------------- Tabs / Dokumente

        private Doc AddDoc(string name, string path, bool note, TextCodec codec, int index = -1)
        {
            var d = new Doc { Name = name, Path = path, Note = note, Codec = codec, Document = new TextDocument(codec.Text) };
            d.Document.UndoStack.ClearAll();
            d.Document.Changed += (s, e) =>
            {
                if (d.Muting) return;
                if (!d.Dirty) { d.Dirty = true; RefreshTabs(); }
                if (d == cur) UpdateStatus();
                ScheduleState();
                if (d.Note) { autosaveTimer.Stop(); autosaveTimer.Start(); }
            };

            var title = new TextBlock { FontSize = 14, Padding = new Thickness(12, 0, 4, 0), VerticalAlignment = VerticalAlignment.Center };
            var close = new TextBlock { Text = "✕", FontSize = 12, Padding = new Thickness(6, 0, 10, 0), Foreground = new SolidColorBrush(Color.FromRgb(0x9A, 0x9A, 0x9A)), VerticalAlignment = VerticalAlignment.Center };
            var sp = new StackPanel { Orientation = Orientation.Horizontal };
            sp.Children.Add(title);
            sp.Children.Add(close);
            // kleiner Tab als „Pille", mittig in der Titelleiste; der 3 px-Abstand trennt die Tabs voneinander
            var tab = new Border
            {
                Child = sp,
                Height = 24,
                CornerRadius = new CornerRadius(4),
                Margin = new Thickness(0, 0, 3, 0),
                VerticalAlignment = VerticalAlignment.Center,
                Cursor = Cursors.Hand
            };
            tab.MouseLeftButtonUp += (s, e) =>
            {
                bool wasDrag = dragging && dragDoc == d;
                dragDoc = null;
                if (wasDrag) { e.Handled = true; tab.ReleaseMouseCapture(); return; } // gezogen: kein Klick
                if (e.OriginalSource == close) return;
                if (Keyboard.Modifiers.HasFlag(ModifierKeys.Control) && d != cur) { d.Marked = !d.Marked; RefreshTabs(); }
                else Select(d);
            };
            tab.MouseRightButtonUp += (s, e) => { e.Handled = true; TabMenu(d); };
            close.MouseLeftButtonUp += (s, e) => { e.Handled = true; CloseDoc(d); };
            tab.MouseDown += (s, e) => { if (e.ChangedButton == MouseButton.Middle) { e.Handled = true; CloseDoc(d); } };
            tab.MouseLeftButtonDown += (s, e) =>
            {
                e.Handled = true; // kein Doppelklick-"Neu" auf Tabs
                if (e.OriginalSource == close) return;
                dragDoc = d; // Ziehen beginnt erst nach ein paar Pixeln (TabDragMove)
                dragging = false;
                dragStart = e.GetPosition(TabPanel).X;
            };
            tab.MouseMove += (s, e) => TabDragMove(d, e);
            tab.LostMouseCapture += (s, e) => EndTabDrag(d);
            d.Tab = tab;
            d.Title = title;
            int pos = index < 0 || index > docs.Count ? docs.Count : index;
            docs.Insert(pos, d);
            TabPanel.Children.Insert(pos, tab);
            if (!note && path != null) Stamp(d);
            return d;
        }

        private void Select(Doc d)
        {
            if (cur != null && docs.Contains(cur) && cur.Document == Ed.Document)
            {
                cur.Caret = Ed.CaretOffset;
                cur.ScrollX = Ed.HorizontalOffset;
                cur.ScrollY = Ed.VerticalOffset;
            }
            cur = d;
            Ed.Document = d.Document;
            Ed.CaretOffset = Math.Min(d.Caret, d.Document.TextLength);
            double sx = d.ScrollX, sy = d.ScrollY;
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, new Action(() =>
            {
                Ed.ScrollToHorizontalOffset(sx);
                Ed.ScrollToVerticalOffset(sy);
            }));
            Ed.Focus();
            RefreshTabs();
            UpdateStatus();
            UpdateJumpHint();
            ShowTab(d);
            Title = (string.IsNullOrEmpty(DisplayName(d)) ? "" : DisplayName(d) + " – ") + "Editor";
            ScheduleState();
        }

        /// <summary>Name mit gewähltem, noch nicht gespeichertem Dateityp (für Färbung, Statusleiste, Speichern unter).</summary>
        private static string EffectiveName(Doc d) =>
            d.PendingExt == null ? d.Name : System.IO.Path.GetFileNameWithoutExtension(d.Name) + d.PendingExt;

        private static string DisplayName(Doc d) =>
            d.Note && d.Name.EndsWith(".txt", StringComparison.OrdinalIgnoreCase) ? d.Name.Substring(0, d.Name.Length - 4) : d.Name;

        private void RefreshTabs()
        {
            // Kommentare grau je nach Dateiendung (auch nach Umbenennen / Speichern unter)
            var hl = cur != null && Ed.Document == cur.Document ? Comments.For(EffectiveName(cur)) : null;
            if (Ed.SyntaxHighlighting != hl) Ed.SyntaxHighlighting = hl;
            var active = new SolidColorBrush(Color.FromRgb(0x5A, 0x5A, 0x61));   // aktueller Tab hell
            var inactive = new SolidColorBrush(Color.FromRgb(0x2D, 0x2D, 0x30)); // die anderen dunkel
            var marked = new SolidColorBrush(Color.FromRgb(0x3A, 0x4A, 0x5E));
            foreach (Doc d in docs)
            {
                if (d == cur) d.Marked = false;
                d.Title.Text = (d.Dirty ? "*" : "") + DisplayName(d);
                d.Tab.Background = d == cur ? active : d.Marked ? marked : inactive;
                d.Title.Foreground = d == cur ? Brushes.White : new SolidColorBrush(Color.FromRgb(0xB4, 0xB4, 0xB4));
                d.Tab.ToolTip = d.Path ?? System.IO.Path.Combine(notesDir, d.Name);
                // Tab-Filter; der aktuelle Tab bleibt immer sichtbar (man sieht, wo man tippt)
                d.Tab.Visibility = d == cur || MatchesFilter(d) ? Visibility.Visible : Visibility.Collapsed;
            }
            if (cur != null) Title = DisplayName(cur) + " – Editor";
        }

        private void NewNote()
        {
            int next = 1;
            var re = new Regex(@"^\D*?(\d+)\.txt$", RegexOptions.IgnoreCase);
            foreach (var n in docs.Where(x => x.Note).Select(x => x.Name)
                         .Concat(SafeFiles().Select(System.IO.Path.GetFileName)))
            {
                var m = re.Match(n);
                if (m.Success && int.TryParse(m.Groups[1].Value, out int k)) next = Math.Max(next, k + 1);
            }
            string name = $"neu {next}.txt";
            var d = AddDoc(name, null, true, new TextCodec());
            Select(d);
        }

        private string[] SafeFiles()
        {
            try { return Directory.GetFiles(notesDir); } catch { return Array.Empty<string>(); }
        }

        private void CloseDoc(Doc d)
        {
            if (d.Note)
            {
                bool onDisk = d.SyncedText != null && File.Exists(System.IO.Path.Combine(notesDir, d.Name));
                if (!onDisk && d.Document.TextLength == 0) { RemoveDoc(d); return; }
                if (MessageBox.Show(this, $"Notiz „{DisplayName(d)}“ löschen?\nSie landet im Papierkorb (und im OneDrive-Papierkorb).",
                        "Editor", MessageBoxButton.YesNo, MessageBoxImage.Question) != MessageBoxResult.Yes) return;
                string p = System.IO.Path.Combine(notesDir, d.Name);
                recentlyDeleted[d.Name] = DateTime.Now;
                RemoveDoc(d);
                try
                {
                    if (File.Exists(p))
                        Microsoft.VisualBasic.FileIO.FileSystem.DeleteFile(p,
                            Microsoft.VisualBasic.FileIO.UIOption.OnlyErrorDialogs,
                            Microsoft.VisualBasic.FileIO.RecycleOption.SendToRecycleBin);
                }
                catch (Exception ex) { MessageBox.Show(this, ex.Message, "Editor"); }
                return;
            }
            if (d.Dirty)
            {
                var r = MessageBox.Show(this, $"Änderungen an „{d.Name}“ speichern?", "Editor", MessageBoxButton.YesNoCancel, MessageBoxImage.Question);
                if (r == MessageBoxResult.Cancel) return;
                if (r == MessageBoxResult.Yes && !Save(d)) return;
            }
            RemoveDoc(d);
        }

        private void RemoveDoc(Doc d)
        {
            int i = docs.IndexOf(d);
            docs.Remove(d);
            TabPanel.Children.Remove(d.Tab);
            if (cur == d)
            {
                cur = null;
                if (docs.Count == 0) NewNote();
                else Select(docs[Math.Max(0, Math.Min(i, docs.Count - 1))]);
            }
            ScheduleState();
        }

        private void ReplaceText(Doc d, TextCodec c)
        {
            int caret = d == cur ? Ed.CaretOffset : d.Caret;
            double sy = d == cur ? Ed.VerticalOffset : d.ScrollY;
            d.Muting = true;
            d.Codec = c;
            d.Document.Text = c.Text;
            d.Document.UndoStack.ClearAll();
            d.Muting = false;
            d.Dirty = false;
            d.Caret = Math.Min(caret, c.Text.Length);
            if (d == cur)
            {
                Ed.CaretOffset = d.Caret;
                Ed.ScrollToVerticalOffset(sy);
                UpdateStatus();
            }
        }

        // ---------------------------------------------------------------- Öffnen / Speichern

        public void OpenFiles(IEnumerable<string> paths)
        {
            Doc last = null;
            foreach (string raw in paths)
            {
                string p = raw?.Trim().Trim('"');
                if (string.IsNullOrEmpty(p) || !File.Exists(p)) continue;
                string full = System.IO.Path.GetFullPath(p);
                if (string.Equals(System.IO.Path.GetDirectoryName(full), System.IO.Path.GetFullPath(notesDir), StringComparison.OrdinalIgnoreCase))
                {
                    ReconcileNotes();
                    last = docs.FirstOrDefault(d => d.Note && string.Equals(d.Name, System.IO.Path.GetFileName(full), StringComparison.OrdinalIgnoreCase)) ?? last;
                    continue;
                }
                var open = docs.FirstOrDefault(d => !d.Note && string.Equals(d.Path, full, StringComparison.OrdinalIgnoreCase));
                if (open != null) { last = open; continue; }
                try
                {
                    if (new FileInfo(full).Length > MaxBytes) { MessageBox.Show(this, "Datei zu groß (über 8 MB)", "Editor"); continue; }
                    last = AddDoc(System.IO.Path.GetFileName(full), full, false, TextCodec.Decode(File.ReadAllBytes(full)));
                }
                catch (Exception ex) { MessageBox.Show(this, $"Öffnen fehlgeschlagen: {ex.Message}", "Editor"); }
            }
            if (last != null)
            {
                DropUntouchedNew(last);
                Select(last);
            }
        }

        /// <summary>Leeren, nie gespeicherten "neu N"-Tab entfernen, wenn etwas Richtiges geöffnet wird.</summary>
        private void DropUntouchedNew(Doc keep)
        {
            foreach (Doc d in docs.ToList())
                if (d != keep && d.Note && d.SyncedText == null && !d.Dirty && d.Document.TextLength == 0) RemoveDoc(d);
        }

        private bool Save(Doc d)
        {
            if (d.Note) { AutosaveNotes(); return true; }
            if (d.Path == null) return SaveAs(d);
            string target = d.Path;
            if (d.PendingExt != null)
            {
                string newName = EffectiveName(d);
                int r = InputBox.Choice(this, "Speichern",
                    $"Der Dateityp wurde geändert.\n\n„{d.Name}“ beim Speichern in „{newName}“ umbenennen?",
                    "Umbenennen", "Alten Namen behalten", "Abbrechen");
                if (r != 0 && r != 1) return false;
                if (r == 1) { d.PendingExt = null; RefreshTabs(); UpdateStatus(); }
                else
                {
                    target = System.IO.Path.Combine(System.IO.Path.GetDirectoryName(d.Path), newName);
                    if (File.Exists(target) && InputBox.Choice(this, "Speichern", $"„{newName}“ gibt es dort schon.\n\nÜberschreiben?",
                            "Abbrechen", "Überschreiben") != 1) return false;
                }
            }
            try
            {
                File.WriteAllBytes(target, d.Codec.Encode(d.Document.Text));
                if (target != d.Path)
                {
                    try { File.Delete(d.Path); } catch { } // umbenannt: alte Datei weg
                    d.Path = target;
                    d.Name = System.IO.Path.GetFileName(target);
                    d.PendingExt = null;
                    UpdateStatus();
                }
                Stamp(d);
                d.Dirty = false;
                RefreshTabs();
                ScheduleState();
                return true;
            }
            catch (Exception ex)
            {
                MessageBox.Show(this, $"Speichern fehlgeschlagen: {ex.Message}", "Editor");
                return SaveAs(d);
            }
        }

        private bool SaveAs(Doc d)
        {
            var dlg = new SaveFileDialog
            {
                FileName = EffectiveName(d),
                Filter = "Alle Dateien (*.*)|*.*|Textdateien (*.txt)|*.txt"
            };
            if (d.Path != null && !d.Note) dlg.InitialDirectory = System.IO.Path.GetDirectoryName(d.Path);
            if (dlg.ShowDialog(this) != true) return false;
            try
            {
                File.WriteAllBytes(dlg.FileName, d.Codec.Encode(d.Document.Text));
                if (d.Note) return true; // Notiz bleibt Notiz - nur eine Kopie abgelegt
                d.Path = dlg.FileName;
                d.Name = System.IO.Path.GetFileName(dlg.FileName);
                d.PendingExt = null;
                UpdateStatus();
                Stamp(d);
                d.Dirty = false;
                RefreshTabs();
                ScheduleState();
                return true;
            }
            catch (Exception ex)
            {
                MessageBox.Show(this, $"Speichern fehlgeschlagen: {ex.Message}", "Editor");
                return false;
            }
        }

        /// <summary>Stand der Datei auf der Platte merken (Änderungszeit + Größe).</summary>
        private static void Stamp(Doc d)
        {
            try
            {
                var fi = new FileInfo(d.Path);
                d.FileTime = fi.LastWriteTimeUtc;
                d.FileSize = fi.Length;
                d.Missing = false;
            }
            catch { }
        }

        private bool checkingFiles;

        /// <summary>Andere Dateien (keine Notizen): beim Zurückkehren ins Fenster prüfen, ob sie außerhalb geändert oder
        /// gelöscht wurden, und immer nachfragen. Pro Stand der Datei wird nur einmal gefragt.</summary>
        private void CheckExternalChanges()
        {
            if (checkingFiles) return; // Activated kommt auch nach jedem eigenen Dialog
            checkingFiles = true;
            try
            {
                foreach (Doc d in docs.Where(x => !x.Note && x.Path != null).ToList())
                {
                    if (!docs.Contains(d)) continue;
                    FileInfo fi;
                    try { fi = new FileInfo(d.Path); fi.Refresh(); } catch { continue; }
                    if (!fi.Exists)
                    {
                        if (d.Missing) continue;
                        d.Missing = true;
                        Select(d);
                        int r = InputBox.Choice(this, "Editor",
                            $"„{d.Name}“ gibt es nicht mehr:\n{d.Path}\n\nTab behalten?", "Behalten", "Tab schließen");
                        if (r == 1) RemoveDoc(d);
                        else { d.Dirty = true; RefreshTabs(); ScheduleState(); } // Text bleibt, Speichern legt die Datei neu an
                        continue;
                    }
                    d.Missing = false;
                    DateTime t; long len;
                    try { t = fi.LastWriteTimeUtc; len = fi.Length; } catch { continue; }
                    if (t == d.FileTime && len == d.FileSize) continue;
                    if (len > MaxBytes) { d.FileTime = t; d.FileSize = len; continue; }
                    TextCodec disk;
                    try { disk = TextCodec.Decode(File.ReadAllBytes(d.Path)); }
                    catch { continue; } // z. B. gerade gesperrt: beim nächsten Mal
                    DateTime oldTime = d.FileTime; long oldSize = d.FileSize;
                    d.FileTime = t; d.FileSize = len; // diesen Stand nicht noch einmal fragen
                    if (disk.Text == d.Document.Text && disk.EncName == d.Codec.EncName && disk.Bom == d.Codec.Bom && disk.LineEnd == d.Codec.LineEnd) continue; // nur "angefasst"
                    Select(d);
                    if (!d.Dirty)
                    {
                        int r = InputBox.Choice(this, "Editor",
                            $"„{d.Name}“ wurde außerhalb des Editors geändert.\n\nNeu laden?", "Neu laden", "Nicht laden");
                        if (r == 0) ReloadExternal(d, disk);
                        else { d.Dirty = true; RefreshTabs(); ScheduleState(); } // Tab weicht jetzt von der Datei ab
                    }
                    else
                    {
                        int r = InputBox.Choice(this, "Editor",
                            $"„{d.Name}“ wurde außerhalb des Editors geändert – hier gibt es ungespeicherte Änderungen.\n\n" +
                            "Neu laden und die eigenen Änderungen verwerfen?", "Behalten", "Neu laden", "Vergleichen");
                        if (r == 1) ReloadExternal(d, disk);
                        else if (r == 2)
                        {
                            d.FileTime = oldTime; d.FileSize = oldSize; // nach dem Vergleichen erneut fragen
                            var w = new CompareWindow(this, DisplayName(d) + " (Editor)", d.Document.Text,
                                DisplayName(d) + " (Datei)", disk.Text, dark, fontSize);
                            w.SourceInitialized += (s, e) => DarkTitleBar(w);
                            w.Show();
                            break; // Vergleichsfenster hat jetzt den Fokus; Rest beim nächsten Zurückkehren
                        }
                    }
                }
            }
            finally { checkingFiles = false; }
            RefreshTabs();
        }

        private void ReloadExternal(Doc d, TextCodec disk)
        {
            ReplaceText(d, disk);
            d.JumpHint = true;
            RefreshTabs();
            ScheduleState();
            // Höhe des Dokuments steht erst nach dem Layout fest
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, new Action(UpdateJumpHint));
        }

        private bool AtEnd() => Ed.VerticalOffset + Ed.ViewportHeight >= Ed.ExtentHeight - 1;

        private void UpdateJumpHint()
        {
            if (cur != null && cur.JumpHint && cur.Document == Ed.Document && AtEnd()) cur.JumpHint = false; // Ende erreicht
            JumpEnd.Visibility = cur != null && cur.JumpHint ? Visibility.Visible : Visibility.Collapsed;
        }

        private void JumpEnd_Click(object s, MouseButtonEventArgs e)
        {
            if (cur == null) return;
            cur.JumpHint = false;
            Ed.CaretOffset = Ed.Document.TextLength;
            Ed.ScrollToLine(Ed.Document.LineCount);
            Ed.Focus();
            UpdateJumpHint();
        }

        private void Rename(Doc d)
        {
            if (d == null || !d.Note) return;
            string n = InputBox.Show(this, "Umbenennen", "Neuer Name:", DisplayName(d));
            if (string.IsNullOrWhiteSpace(n)) return;
            n = Regex.Replace(n.Trim(), @"[\\/:*?""<>|]", "_");
            if (!System.IO.Path.HasExtension(n)) n += ".txt";
            RenameNote(d, n);
        }

        private bool RenameNote(Doc d, string n)
        {
            if (string.Equals(n, d.Name, StringComparison.OrdinalIgnoreCase)) return true;
            if (NameTaken(n)) { MessageBox.Show(this, $"„{n}“ gibt es schon.", "Editor"); return false; }
            string oldPath = System.IO.Path.Combine(notesDir, d.Name), newPath = System.IO.Path.Combine(notesDir, n);
            try
            {
                if (File.Exists(oldPath)) File.Move(oldPath, newPath);
                d.Name = n;
                d.Path = newPath;
                RefreshTabs();
                UpdateStatus();
                ScheduleState();
                return true;
            }
            catch (Exception ex) { MessageBox.Show(this, ex.Message, "Editor"); return false; }
        }

        // ---------------------------------------------------------------- Tools: JSON / XML formatieren

        /// <summary>Markierung (sonst ganzen Tab) formatieren; rückgängig mit Strg+Z. Bei Syntaxfehler Cursor an die Stelle.
        /// kind = "JSON", "XML" oder "CSS". silent: ganzer Tab, bei Fehlern still nichts tun (Dateityp gewechselt).</summary>
        private void Format(string kind, bool silent = false)
        {
            if (cur == null) return;
            bool sel = !silent && Ed.SelectionLength > 0;
            int start = sel ? Ed.SelectionStart : 0;
            int len = sel ? Ed.SelectionLength : cur.Document.TextLength;
            string text = cur.Document.GetText(start, len);
            string result;
            try
            {
                result = kind == "JSON" ? JsonFormat.Format(text) : kind == "XML" ? XmlFormat.Format(text) : CssFormat.Format(text);
            }
            catch (SyntaxError ex)
            {
                if (silent) return;
                int line = Math.Min(cur.Document.LineCount, cur.Document.GetLineByOffset(start).LineNumber + ex.Line - 1);
                var dl = cur.Document.GetLineByNumber(line);
                int col = ex.Line == 1 ? start - dl.Offset + ex.Column : ex.Column;
                {
                    Ed.Select(Math.Min(dl.EndOffset, dl.Offset + Math.Max(0, col - 1)), 0);
                    Ed.ScrollToLine(line);
                }
                MessageBox.Show(this, $"{kind} ist nicht korrekt:\n\n{ex.Message}\n\nZeile {line}, Spalte {col}",
                    "Editor", MessageBoxButton.OK, MessageBoxImage.Warning);
                Ed.Focus();
                return;
            }
            if (result == text) return;
            cur.Document.Replace(start, len, result);
            Ed.Select(start, sel ? result.Length : 0);
            Ed.ScrollToLine(cur.Document.GetLineByOffset(start).LineNumber);
            Ed.Focus();
        }

        private void FormatJson_Click(object s, RoutedEventArgs e) => Format("JSON");
        private void FormatXml_Click(object s, RoutedEventArgs e) => Format("XML");
        private void FormatCss_Click(object s, RoutedEventArgs e) => Format("CSS");
        private void FileAssoc_Click(object s, RoutedEventArgs e) => FileAssoc.ShowDialog(this);

        private void About_Click(object s, RoutedEventArgs e)
        {
            string version = Updater.Mine == 0 ? "Entwicklerversion (lokal gebaut)" : "Version 1." + Updater.Mine;
            if (InputBox.Choice(this, "Über Editor",
                    $"Editor\n{version}\n\nGebaut von Tom Leppkes.\n\ngithub.com/int3ks/editor",
                    "OK", "Auf GitHub öffnen") == 1)
                Process.Start(new ProcessStartInfo("https://github.com/int3ks/editor") { UseShellExecute = true });
        }

        // ---------------------------------------------------------------- Alle suchen (aktueller Tab)

        private string lastFindAll = "";

        private class Hit
        {
            public Doc Doc;
            public ICSharpCode.AvalonEdit.Document.TextAnchor Anchor; // wandert bei späteren Änderungen mit
            public int Length;
        }

        private void FindAll()
        {
            if (cur == null) return;
            string preset = Ed.SelectionLength > 0 && !Ed.SelectedText.Contains('\n') ? Ed.SelectedText : lastFindAll;
            string q = InputBox.Show(this, "Alle suchen", "Suchen nach (Groß/klein egal):", preset);
            if (string.IsNullOrEmpty(q)) return;
            lastFindAll = q;
            var doc = cur.Document;
            string t = doc.Text;
            var items = new List<object>();
            var hitBg = new SolidColorBrush(Color.FromRgb(0x61, 0x51, 0x1A));
            var nrFg = new SolidColorBrush(Color.FromRgb(0x85, 0x85, 0x85));
            int count = 0;
            for (int i = t.IndexOf(q, StringComparison.OrdinalIgnoreCase); i >= 0 && count < 5000;
                 i = t.IndexOf(q, i + q.Length, StringComparison.OrdinalIgnoreCase))
            {
                count++;
                var line = doc.GetLineByOffset(i);
                string lt = doc.GetText(line);
                int col = i - line.Offset;
                int from = Math.Max(0, col - 120);
                int to = Math.Min(lt.Length, col + q.Length + 200);
                var tb = new TextBlock { TextWrapping = TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis };
                tb.Inlines.Add(new System.Windows.Documents.Run($"{line.LineNumber,6}: ") { Foreground = nrFg });
                tb.Inlines.Add(new System.Windows.Documents.Run((from > 0 ? "…" : "") + lt.Substring(from, col - from).TrimStart()));
                tb.Inlines.Add(new System.Windows.Documents.Run(lt.Substring(col, q.Length)) { Background = hitBg });
                tb.Inlines.Add(new System.Windows.Documents.Run(lt.Substring(col + q.Length, to - col - q.Length) + (to < lt.Length ? "…" : "")));
                tb.Tag = new Hit { Doc = cur, Anchor = doc.CreateAnchor(i), Length = q.Length };
                items.Add(tb);
            }
            ResultsList.ItemsSource = items;
            ResultsTitle.Text = $"{(count >= 5000 ? "über 5000" : count.ToString())} Treffer für „{q}“ in {DisplayName(cur)}";
            ResultsPanel.Visibility = Visibility.Visible;
            if (count > 0) { ResultsList.SelectedIndex = 0; ResultsList.Focus(); }
        }

        private void JumpToHit(object item)
        {
            if (!(item is TextBlock tb) || !(tb.Tag is Hit h) || h.Anchor.IsDeleted) return;
            if (!docs.Contains(h.Doc)) return;
            if (h.Doc != cur) Select(h.Doc);
            int off = h.Anchor.Offset;
            Ed.Select(off, Math.Min(h.Length, cur.Document.TextLength - off));
            Ed.ScrollToLine(cur.Document.GetLineByOffset(off).LineNumber);
        }

        private void ResultsList_Click(object sender, MouseButtonEventArgs e)
        {
            JumpToHit(ResultsList.SelectedItem);
            Ed.Focus();
        }

        private void ResultsList_KeyDown(object sender, KeyEventArgs e)
        {
            if (e.Key == Key.Enter) { JumpToHit(ResultsList.SelectedItem); Ed.Focus(); e.Handled = true; }
            else if (e.Key == Key.Escape) { ResultsClose_Click(null, null); e.Handled = true; }
        }

        private void ResultsClose_Click(object sender, MouseButtonEventArgs e)
        {
            ResultsPanel.Visibility = Visibility.Collapsed;
            ResultsList.ItemsSource = null;
            Ed.Focus();
        }

        private void FindAll_Click(object s, RoutedEventArgs e) => FindAll();

        // ---------------------------------------------------------------- Zwei Tabs vergleichen

        /// <summary>Rechtsklick auf einen Tab: Vergleichen (aktueller Tab mit Strg+Klick-markiertem oder angeklicktem Tab).</summary>
        private void TabMenu(Doc d)
        {
            var other = docs.FirstOrDefault(x => x.Marked && x != cur) ?? (d != cur ? d : null);
            var menu = new ContextMenu();
            var cmp = new MenuItem
            {
                Header = other != null ? $"Vergleichen: {DisplayName(cur)} ↔ {DisplayName(other)}" : "Vergleichen (zweiten Tab mit Strg+Klick markieren)",
                IsEnabled = other != null
            };
            cmp.Click += (s, e) => Compare(cur, other);
            var close = new MenuItem { Header = "Schließen" };
            close.Click += (s, e) => CloseDoc(d);
            menu.Items.Add(cmp);
            menu.Items.Add(close);
            menu.Background = (Brush)FindResource("BarBrush");
            menu.BorderBrush = new SolidColorBrush(Color.FromRgb(0x3F, 0x3F, 0x46));
            menu.PlacementTarget = d.Tab;
            menu.IsOpen = true;
        }

        private void CompareMenu_Click(object s, RoutedEventArgs e)
        {
            var other = docs.FirstOrDefault(x => x.Marked && x != cur);
            if (cur == null || other == null)
            {
                MessageBox.Show(this, "Zweiten Tab mit Strg+Klick markieren (oder Rechtsklick auf einen anderen Tab → Vergleichen).", "Editor");
                return;
            }
            Compare(cur, other);
        }

        private void Compare(Doc a, Doc b)
        {
            if (a == null || b == null) return;
            if (docs.IndexOf(a) > docs.IndexOf(b)) (a, b) = (b, a); // links = weiter links in der Tableiste
            var w = new CompareWindow(this, DisplayName(a), a.Document.Text, DisplayName(b), b.Document.Text, dark, fontSize);
            w.SourceInitialized += (s, e) => DarkTitleBar(w);
            foreach (var x in docs) x.Marked = false;
            RefreshTabs();
            w.Show();
        }

        // ---------------------------------------------------------------- Statuszeile / Farben

        private void UpdateStatus()
        {
            if (cur == null || Ed.Document != cur.Document) return;
            var doc = cur.Document;
            int selLen = Ed.SelectionLength;
            int selLines = 0;
            if (selLen > 0) {
                int a = Ed.SelectionStart, b = a + selLen;
                // Clamp to valid document bounds
                a = Math.Min(a, doc.TextLength);
                b = Math.Min(b, doc.TextLength);
                if (b > a) {
                    var endLine = doc.GetLineByOffset(b);
                    // Endet die Auswahl direkt nach einem Zeilenumbruch, beginnt die Folgezeile genau an b
                    // und wird nicht mitgezählt (wie in Notepad++)
                    if (endLine.Offset == b) endLine = doc.GetLineByOffset(b - 1);
                    selLines = endLine.LineNumber - doc.GetLineByOffset(a).LineNumber + 1;
                }
            }
            Status.Text = $"length : {doc.TextLength:N0}    lines : {doc.LineCount:N0}    Ln : {Ed.TextArea.Caret.Line}    " +
                          $"Col : {Ed.TextArea.Caret.Column}    Sel : {selLen} | {selLines}";
            StatusEol.Text = cur.Codec.LineEndLabel;
            StatusEnc.Text = cur.Codec.CharsetLabel;
            StatusType.Text = TypeLabel(System.IO.Path.GetExtension(EffectiveName(cur)));
            string eol = cur.Codec.LineEnd == TextCodec.CRLF ? "CRLF" : cur.Codec.LineEnd == TextCodec.LF ? "LF" : "CR";
            if (eolRenderer.Label != eol) { eolRenderer.Label = eol; if (special) Ed.TextArea.TextView.InvalidateLayer(ICSharpCode.AvalonEdit.Rendering.KnownLayer.Background); }
        }

        private void ApplyColors()
        {
            // Leisten immer dunkel; hell/dunkel betrifft nur den Textbereich (wie in der Android-App)
            Color bg = dark ? Color.FromRgb(0x1E, 0x1E, 0x1E) : Colors.White;
            Color fg = dark ? Color.FromRgb(0xDC, 0xDC, 0xDC) : Colors.Black;
            Ed.Background = new SolidColorBrush(bg);
            Ed.Foreground = new SolidColorBrush(fg);
            Ed.TextArea.SelectionBrush = new SolidColorBrush(dark ? Color.FromRgb(0x26, 0x4F, 0x78) : Color.FromRgb(0xC0, 0xDC, 0xF3));
            Ed.TextArea.SelectionForeground = null;
            Ed.TextArea.SelectionBorder = null;
            Ed.TextArea.Caret.CaretBrush = new SolidColorBrush(fg);
            Ed.TextArea.TextView.LinkTextForegroundBrush = new SolidColorBrush(fg); // dezent: nur unterstrichen
            Ed.WordWrap = wrap;
            // Zeilennummern: eigener grauer Streifen (Farben wie Android)
            gutter.Back = new SolidColorBrush(dark ? Color.FromRgb(0x25, 0x25, 0x26) : Color.FromRgb(0xE4, 0xE4, 0xE4));
            gutter.SetValue(Control.ForegroundProperty, new SolidColorBrush(dark ? Color.FromRgb(0x85, 0x85, 0x85) : Color.FromRgb(0x80, 0x80, 0x80)));
            var margins = Ed.TextArea.LeftMargins;
            if (numbers && !margins.Contains(gutter)) { margins.Insert(0, gutter); margins.Insert(1, gutterGap); }
            if (!numbers) { margins.Remove(gutter); margins.Remove(gutterGap); }
            gutter.InvalidateVisual();
            Ed.Padding = new Thickness(numbers ? 0 : 4, 2, 0, 0);
            Ed.FontSize = fontSize;
            Ed.FontFamily = new FontFamily(fontFamily);
            // Sonderzeichen: Leerzeichen ·, Tab → (AvalonEdit), Zeilenende + Codes (Special.cs)
            var dim = new SolidColorBrush(dark ? Color.FromArgb(0xA0, 0x85, 0x85, 0x85) : Color.FromArgb(0xA0, 0x80, 0x80, 0x80));
            Ed.Options.ShowSpaces = special;
            Ed.Options.ShowTabs = special;
            Ed.Options.ShowEndOfLine = false;
            Ed.TextArea.TextView.NonPrintableCharacterBrush = dim;
            codeGen.Special = special;
            codeGen.Emoji = emojiCodes;
            codeGen.Fore = dim;
            eolRenderer.Show = special;
            eolRenderer.Fore = dim;
            Ed.TextArea.TextView.Redraw();
        }

        private void DarkTitleBar() => DarkTitleBar(this);

        internal static void DarkTitleBar(Window w)
        {
            try
            {
                var hwnd = new WindowInteropHelper(w).Handle;
                int on = 1;
                DwmSetWindowAttribute(hwnd, 20, ref on, sizeof(int)); // DWMWA_USE_IMMERSIVE_DARK_MODE
                int caption = 0x00262323; // DWMWA_CAPTION_COLOR: Titelleiste im Grau der Menüleiste (COLORREF = 0x00BBGGRR)
                DwmSetWindowAttribute(hwnd, 35, ref caption, sizeof(int));
            }
            catch { }
        }

        [DllImport("dwmapi.dll")]
        private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);

        public void BringToFront()
        {
            if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
            Activate();
            Topmost = true;
            Topmost = false;
            Focus();
        }

        // ---------------------------------------------------------------- Zustand merken

        private class DocState
        {
            public string Name { get; set; }
            public string Path { get; set; }
            public bool Note { get; set; }
            public bool Dirty { get; set; }
            public string Text { get; set; }
            public string Enc { get; set; }
            public bool Bom { get; set; }
            public string LineEnd { get; set; }
            public int Caret { get; set; }
            public long FileTicks { get; set; }  // Stand der Datei (ungespeicherte Tabs: externe Änderung im Zu-Zustand erkennen)
            public long FileSize { get; set; } = -1;
        }

        private class StateFile
        {
            public List<DocState> Docs { get; set; } = new List<DocState>();
            public int Active { get; set; }
            public bool Dark { get; set; } = true;
            public bool Wrap { get; set; }
            public bool Numbers { get; set; } = true;
            public double FontSize { get; set; } = 14;
            public string FontFamily { get; set; } = "Consolas";
            public bool Special { get; set; }
            public bool EmojiCodes { get; set; }
            public double Left { get; set; } = double.NaN;
            public double Top { get; set; } = double.NaN;
            public double Width { get; set; } = 1100;
            public double Height { get; set; } = 750;
            public bool Maximized { get; set; }
        }

        private void ScheduleState()
        {
            if (restoring) return;
            stateTimer.Stop();
            stateTimer.Start();
        }

        private void SaveState()
        {
            if (restoring) return;
            if (cur != null && cur.Document == Ed.Document) cur.Caret = Ed.CaretOffset;
            var st = new StateFile
            {
                Active = docs.IndexOf(cur), Dark = dark, Wrap = wrap, Numbers = numbers, FontSize = fontSize, FontFamily = fontFamily, Special = special, EmojiCodes = emojiCodes,
                Maximized = WindowState == WindowState.Maximized
            };
            var b = WindowState == WindowState.Normal ? new Rect(Left, Top, Width, Height) : RestoreBounds;
            st.Left = b.Left; st.Top = b.Top; st.Width = b.Width; st.Height = b.Height;
            foreach (Doc d in docs)
            {
                st.Docs.Add(new DocState
                {
                    Name = d.Name, Path = d.Note ? null : d.Path, Note = d.Note, Dirty = d.Dirty,
                    Text = d.Dirty || (d.Note && d.SyncedText == null) || d.Path == null ? d.Document.Text : null,
                    Enc = d.Codec.EncName, Bom = d.Codec.Bom, LineEnd = d.Codec.LineEnd, Caret = d.Caret,
                    FileTicks = d.FileTime.Ticks, FileSize = d.FileSize
                });
            }
            try
            {
                string tmp = statePath + ".tmp";
                File.WriteAllText(tmp, JsonSerializer.Serialize(st));
                File.Move(tmp, statePath, true);
            }
            catch { }
        }

        private void LoadState()
        {
            if (!File.Exists(statePath)) return;
            restoring = true;
            try
            {
                var st = JsonSerializer.Deserialize<StateFile>(File.ReadAllText(statePath));
                dark = st.Dark; wrap = st.Wrap; numbers = st.Numbers; fontSize = st.FontSize;
                if (!string.IsNullOrWhiteSpace(st.FontFamily)) fontFamily = st.FontFamily;
                special = st.Special; emojiCodes = st.EmojiCodes;
                if (!double.IsNaN(st.Left) && !double.IsNaN(st.Top) && st.Width > 200 && st.Height > 150)
                {
                    WindowStartupLocation = WindowStartupLocation.Manual;
                    Left = st.Left; Top = st.Top; Width = st.Width; Height = st.Height;
                }
                if (st.Maximized) WindowState = WindowState.Maximized;
                foreach (var s in st.Docs)
                {
                    string path = s.Note ? System.IO.Path.Combine(notesDir, s.Name) : s.Path;
                    TextCodec disk = null;
                    try { if (path != null && File.Exists(path)) disk = TextCodec.Decode(File.ReadAllBytes(path)); } catch { }
                    if (!s.Dirty && disk == null && s.Text == null) continue; // Datei weg und nichts offen
                    var c = !s.Dirty && disk != null ? disk : new TextCodec
                    {
                        Text = TextCodec.Normalize(s.Text ?? ""), Enc = TextCodec.FromName(s.Enc), Bom = s.Bom, LineEnd = s.LineEnd ?? TextCodec.CRLF
                    };
                    var d = AddDoc(s.Name, s.Note ? (disk != null ? path : null) : s.Path, s.Note, c);
                    d.Dirty = s.Dirty;
                    if (!s.Note && s.Dirty && s.FileTicks > 0) // geänderter Tab: gemerkten Stand nehmen, damit Activated nachfragt
                    {
                        d.FileTime = new DateTime(s.FileTicks, DateTimeKind.Utc);
                        d.FileSize = s.FileSize;
                    }
                    d.SyncedText = s.Note ? disk?.Text : null;
                    d.Caret = Math.Min(s.Caret, c.Text.Length);
                }
                if (docs.Count > 0) cur = docs[Math.Max(0, Math.Min(st.Active, docs.Count - 1))];
            }
            catch { }
            finally { restoring = false; }
            if (cur != null) { var c = cur; cur = null; Select(c); }
            if (docs.Any(d => d.Note && d.Dirty)) autosaveTimer.Start();
        }

        // ---------------------------------------------------------------- Tastatur / Maus

        private void Window_PreviewKeyDown(object sender, KeyEventArgs e)
        {
            Key k = e.Key == Key.System ? e.SystemKey : e.Key;
            bool ctrl = Keyboard.Modifiers.HasFlag(ModifierKeys.Control);
            bool shift = Keyboard.Modifiers.HasFlag(ModifierKeys.Shift);
            bool alt = Keyboard.Modifiers.HasFlag(ModifierKeys.Alt);
            if (ctrl)
            {
                switch (k)
                {
                    case Key.S: if (cur != null) { if (shift || alt) SaveAs(cur); else Save(cur); } e.Handled = true; return;
                    case Key.N: NewNote(); e.Handled = true; return;
                    case Key.O: Open_Click(null, null); e.Handled = true; return;
                    case Key.W: if (cur != null) CloseDoc(cur); e.Handled = true; return;
                    case Key.G: Goto_Click(null, null); e.Handled = true; return;
                    case Key.D8: case Key.NumPad8: if (!shift) break; Special_Click(null, null); e.Handled = true; return;
                    case Key.E: if (!shift) break; Emoji_Click(null, null); e.Handled = true; return;
                    case Key.U: if (!shift) break; CharCode_Click(null, null); e.Handled = true; return;
                    case Key.F:
                        if (shift) { FindAll(); e.Handled = true; return; }
                        if (alt) { ContinueClaude(); e.Handled = true; return; }
                        break;
                    case Key.J: if (alt) { Format("JSON"); e.Handled = true; return; } break;
                    case Key.C: if (alt) { Format("CSS"); e.Handled = true; return; } break;
                    case Key.X: if (alt) { Format("XML"); e.Handled = true; return; } break;
                    case Key.K: if (alt) { SendToClaude(); e.Handled = true; return; } break;
                    case Key.Tab:
                    case Key.PageDown:
                    case Key.PageUp:
                        if (cur != null && docs.Count > 1)
                        {
                            bool back = k == Key.PageUp || (k == Key.Tab && shift);
                            int i = docs.IndexOf(cur), n = docs.Count;
                            for (int step = 1; step < n; step++) // vom Tab-Filter ausgeblendete Tabs überspringen
                            {
                                var d = docs[((i + (back ? -step : step)) % n + n) % n];
                                if (MatchesFilter(d)) { Select(d); break; }
                            }
                        }
                        e.Handled = true;
                        return;
                    case Key.OemPlus: case Key.Add: Zoom(1); e.Handled = true; return;
                    case Key.OemMinus: case Key.Subtract: Zoom(-1); e.Handled = true; return;
                    case Key.D0: case Key.NumPad0: Zoom(0); e.Handled = true; return;
                }
            }
            if (k == Key.F2 && !ctrl) { Rename(cur); e.Handled = true; }
            // Copilot-Taste (meldet sich als Win+Shift+F23) - kommt nur an, wenn Windows sie nicht selbst abfängt
            if (k == Key.F23) { SendToClaude(); e.Handled = true; }
        }

        private void Ed_Wheel(object sender, MouseWheelEventArgs e)
        {
            if (!Keyboard.Modifiers.HasFlag(ModifierKeys.Control)) return;
            Zoom(e.Delta > 0 ? 1 : -1);
            e.Handled = true;
        }

        private void Zoom(int step)
        {
            fontSize = step == 0 ? 14 : Math.Max(8, Math.Min(40, fontSize + step));
            Ed.FontSize = fontSize;
            ScheduleState();
        }

        private void TabArea_MouseDown(object sender, MouseButtonEventArgs e)
        {
            // Nur der freie Platz in der Titelleiste ist „Titelleiste": Tabs und das ✕ melden sich vorher ab.
            if (!ReferenceEquals(e.OriginalSource, TabArea)) return;
            DragTitle(e);
        }

        /// <summary>Freier Platz in der Menüzeile verhält sich wie die Titelleiste.</summary>
        private void MenuRow_MouseDown(object sender, MouseButtonEventArgs e) => DragTitle(e);

        // ---------------------------------------------------------------- Tab-Filter

        private string tabFilter = "";

        private void TabFilter_Changed(object sender, TextChangedEventArgs e)
        {
            tabFilter = TabFilter.Text;
            bool empty = tabFilter.Length == 0;
            TabFilterHint.Visibility = empty ? Visibility.Visible : Visibility.Collapsed;
            TabFilterClear.Visibility = empty ? Visibility.Collapsed : Visibility.Visible;
            RefreshTabs();
            if (cur != null) ShowTab(cur);
        }

        private void TabFilter_Key(object sender, KeyEventArgs e)
        {
            if (e.Key == Key.Escape) { TabFilter.Clear(); Ed.Focus(); e.Handled = true; }
            else if (e.Key == Key.Enter)
            {
                // Enter = ersten passenden Tab öffnen
                var d = docs.FirstOrDefault(x => x != cur && MatchesFilter(x)) ?? cur;
                if (d != null) Select(d);
                e.Handled = true;
            }
        }

        private void TabFilterClear_Click(object sender, MouseButtonEventArgs e) { TabFilter.Clear(); e.Handled = true; }

        /// <summary>Volltext (und Name), Groß-/Kleinschreibung egal.</summary>
        private bool MatchesFilter(Doc d) =>
            tabFilter.Length == 0
            || DisplayName(d).Contains(tabFilter, StringComparison.CurrentCultureIgnoreCase)
            || d.Document.Text.Contains(tabFilter, StringComparison.CurrentCultureIgnoreCase);

        private void DragTitle(MouseButtonEventArgs e)
        {
            if (e.ClickCount == 2) { NewNote(); return; } // Doppelklick auf freie Fläche = neue Notiz
            if (WindowState == WindowState.Maximized) RestoreAt(e);
            DragMove();
        }

        /// <summary>Maximiertes Fenster beim Ziehen an der Maus wieder einfenstern.</summary>
        private void RestoreAt(MouseButtonEventArgs e)
        {
            var p = PointToScreen(e.GetPosition(this));
            double w = RestoreBounds.Width, h = RestoreBounds.Height;
            WindowState = WindowState.Normal;
            Width = w; Height = h;
            Left = p.X - w / 2; Top = Math.Max(0, p.Y - h / 2);
        }

        private void SyncMaxGlyph() { if (BtnMax != null) BtnMax.Content = WindowState == WindowState.Maximized ? "\uE923" : "\uE922"; }

        private void Min_Click(object s, RoutedEventArgs e) => WindowState = WindowState.Minimized;

        private void Max_Click(object s, RoutedEventArgs e) =>
            WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;

        private void CloseWin_Click(object s, RoutedEventArgs e) => Close();

        // ---------------------------------------------------------------- Tabs: Pfeile und Umsortieren

        private Doc dragDoc;
        private bool dragging;
        private double dragStart, dragGrab;
        private DispatcherTimer dragTimer;

        private void TabScroll_Changed(object sender, ScrollChangedEventArgs e)
        {
            TabLeft.Visibility = TabScroll.HorizontalOffset > 0.5 ? Visibility.Visible : Visibility.Collapsed;
            TabRight.Visibility = TabScroll.HorizontalOffset + TabScroll.ViewportWidth < TabScroll.ExtentWidth - 0.5
                ? Visibility.Visible : Visibility.Collapsed;
        }

        private void TabLeft_Click(object s, RoutedEventArgs e) => ScrollTabs(-1);
        private void TabRight_Click(object s, RoutedEventArgs e) => ScrollTabs(1);

        private static double TabLeftX(UIElement t) => VisualTreeHelper.GetOffset(t).X; // ohne Verschiebung beim Ziehen

        /// <summary>Tab komplett (inkl. ✕) sichtbar scrollen. Nach dem Layout noch einmal prüfen, weil ein
        /// dabei ein- oder ausgeblendeter Pfeil die sichtbare Breite ändert.</summary>
        private void ShowTab(Doc d, int tries = 3)
        {
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, new Action(() =>
            {
                var t = d?.Tab;
                if (t == null || !TabPanel.Children.Contains(t)) return;
                double x = TabScroll.HorizontalOffset, w = TabScroll.ViewportWidth;
                double l = TabLeftX(t) - t.Margin.Left, r = TabLeftX(t) + t.ActualWidth + t.Margin.Right;
                if (l < x - 0.5) TabScroll.ScrollToHorizontalOffset(l);
                else if (r > x + w + 0.5) TabScroll.ScrollToHorizontalOffset(Math.Min(l, r - w));
                else return;
                if (tries > 1) ShowTab(d, tries - 1);
            }));
        }

        /// <summary>Pfeil: der erste (teilweise) verborgene Tab und zwei weitere werden sichtbar.</summary>
        private void ScrollTabs(int dir)
        {
            var tabs = TabPanel.Children.Cast<FrameworkElement>().ToList();
            if (tabs.Count == 0) return;
            double x = TabScroll.HorizontalOffset, w = TabScroll.ViewportWidth;
            if (dir > 0)
            {
                int i = 0;
                while (i < tabs.Count && TabLeftX(tabs[i]) + tabs[i].ActualWidth <= x + w + 0.5) i++;
                var t = tabs[Math.Min(tabs.Count - 1, i + 2)];
                TabScroll.ScrollToHorizontalOffset(TabLeftX(t) + t.ActualWidth + t.Margin.Right - w);
            }
            else
            {
                int i = tabs.Count - 1;
                while (i >= 0 && TabLeftX(tabs[i]) >= x - 0.5) i--;
                TabScroll.ScrollToHorizontalOffset(TabLeftX(tabs[Math.Max(0, i - 2)]));
            }
        }

        /// <summary>Tab mit gedrückter Maus (oder Finger) ziehen = Reihenfolge ändern.</summary>
        private void TabDragMove(Doc d, MouseEventArgs e)
        {
            if (dragDoc != d || e.LeftButton != MouseButtonState.Pressed) return;
            double x = e.GetPosition(TabPanel).X;
            if (!dragging)
            {
                if (Math.Abs(x - dragStart) < SystemParameters.MinimumHorizontalDragDistance) return;
                dragging = true;
                dragGrab = dragStart - TabLeftX(d.Tab);
                d.Tab.CaptureMouse(); // erst jetzt, damit Klicks auf Tab und ✕ normal bleiben
                Panel.SetZIndex(d.Tab, 1);
                d.Tab.Opacity = 0.85;
                d.Tab.RenderTransform = new TranslateTransform();
                if (dragTimer == null)
                {
                    // am Rand der Leiste weiterscrollen, solange der Tab dort gehalten wird
                    dragTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(30) };
                    dragTimer.Tick += (s, a) =>
                    {
                        if (!dragging || dragDoc == null) { dragTimer.Stop(); return; }
                        double vx = Mouse.GetPosition(TabScroll).X;
                        double step = vx < 28 ? -14 : vx > TabScroll.ActualWidth - 28 ? 14 : 0;
                        if (step == 0) return;
                        TabScroll.ScrollToHorizontalOffset(TabScroll.HorizontalOffset + step);
                        TabScroll.UpdateLayout();
                        DragTabTo(dragDoc, Mouse.GetPosition(TabPanel).X);
                    };
                }
                dragTimer.Start();
            }
            DragTabTo(d, x);
        }

        private void DragTabTo(Doc d, double x)
        {
            double width = d.Tab.ActualWidth;
            double left = Math.Max(0, Math.Min(TabPanel.ActualWidth - width, x - dragGrab));
            double center = left + width / 2;
            double Mid(Doc o) => TabLeftX(o.Tab) + o.Tab.ActualWidth / 2;
            int i = docs.IndexOf(d);
            bool moved = false;
            // Nachbarn tauschen, sobald die Mitte des gezogenen Tabs über ihre Mitte kommt
            while (i + 1 < docs.Count && center > Mid(docs[i + 1])) { SwapTabs(i, i + 1); i++; moved = true; }
            while (i > 0 && center < Mid(docs[i - 1])) { SwapTabs(i - 1, i); i--; moved = true; }
            if (moved) TabPanel.UpdateLayout();
            if (d.Tab.RenderTransform is TranslateTransform tt) tt.X = left - TabLeftX(d.Tab);
        }

        /// <summary>Tabs a und b (= a+1) tauschen. Bewegt wird immer der Nachbar – der gezogene Tab behält die Maus.</summary>
        private void SwapTabs(int a, int b)
        {
            Doc da = docs[a], db = docs[b];
            docs[a] = db;
            docs[b] = da;
            if (da == dragDoc) { TabPanel.Children.Remove(db.Tab); TabPanel.Children.Insert(a, db.Tab); }
            else { TabPanel.Children.Remove(da.Tab); TabPanel.Children.Insert(b, da.Tab); }
        }

        private void EndTabDrag(Doc d)
        {
            if (!dragging) return;
            dragging = false;
            dragTimer?.Stop();
            d.Tab.RenderTransform = Transform.Identity;
            Panel.SetZIndex(d.Tab, 0);
            d.Tab.Opacity = 1;
            ScheduleState(); // neue Reihenfolge merken
        }

        private void TabScroll_Wheel(object sender, MouseWheelEventArgs e)
        {
            TabScroll.ScrollToHorizontalOffset(TabScroll.HorizontalOffset - e.Delta);
            e.Handled = true;
        }

        // ---------------------------------------------------------------- Menüs

        private void MenuFile_Opened(object sender, RoutedEventArgs e) => MenuRename.IsEnabled = cur != null && cur.Note;
        private void MenuEdit_Opened(object sender, RoutedEventArgs e) => MenuEol.Header = $"Zeilenende umstellen (jetzt {cur?.Codec.LineEndLabel})";

        private void MenuView_Opened(object sender, RoutedEventArgs e)
        {
            MenuDark.Header = dark ? "Helles Schema" : "Dunkles Schema";
            MenuWrap.Header = (wrap ? "✓ " : "    ") + "Zeilenumbruch";
            MenuNumbers.Header = (numbers ? "✓ " : "    ") + "Zeilennummern";
            MenuSpecial.Header = (special ? "✓ " : "    ") + "Sonderzeichen anzeigen";
            MenuEmoji.Header = (emojiCodes ? "✓ " : "    ") + "Emoji als Code (U+…)";
        }

        private void New_Click(object s, RoutedEventArgs e) => NewNote();

        private void Open_Click(object s, RoutedEventArgs e)
        {
            var dlg = new OpenFileDialog { Multiselect = true, Filter = "Alle Dateien (*.*)|*.*" };
            if (dlg.ShowDialog(this) == true) OpenFiles(dlg.FileNames);
        }

        private void Save_Click(object s, RoutedEventArgs e) { if (cur != null) Save(cur); }
        private void SaveAs_Click(object s, RoutedEventArgs e) { if (cur != null) SaveAs(cur); }
        private void Rename_Click(object s, RoutedEventArgs e) => Rename(cur);
        private void Close_Click(object s, RoutedEventArgs e) { if (cur != null) CloseDoc(cur); }
        private void Exit_Click(object s, RoutedEventArgs e) => Close();
        private void OpenNotesFolder_Click(object s, RoutedEventArgs e) => Process.Start(new ProcessStartInfo("explorer.exe", $"\"{notesDir}\""));
        private void Update_Click(object s, RoutedEventArgs e) => _ = Updater.Check(this, true);
        private void Undo_Click(object s, RoutedEventArgs e) => Ed.Undo();
        private void Redo_Click(object s, RoutedEventArgs e) => Ed.Redo();
        private void SelectAll_Click(object s, RoutedEventArgs e) => Ed.SelectAll();
        private void Cut_Click(object s, RoutedEventArgs e) => Ed.Cut();
        private void Copy_Click(object s, RoutedEventArgs e) => Ed.Copy();
        private void Paste_Click(object s, RoutedEventArgs e) => Ed.Paste();
        private void Delete_Click(object s, RoutedEventArgs e) => Ed.Delete();

        /// <summary>Rechtsklick-Menü auf: nur anbieten, was gerade geht (grau wie in Notepad++).</summary>
        private void EditMenu_Opened(object s, RoutedEventArgs e)
        {
            bool sel = Ed.SelectionLength > 0;
            MenuCut.IsEnabled = MenuCopy.IsEnabled = MenuDelete.IsEnabled = sel;
            MenuUndo.IsEnabled = Ed.CanUndo;
            MenuRedo.IsEnabled = Ed.CanRedo;
            menuLink = LinkForMenu();
            MenuLink.Visibility = menuLink == null ? Visibility.Collapsed : Visibility.Visible;
            if (menuLink != null)
            {
                string shown = Regex.Replace(menuLink, "^https?://(www\\.)?", "", RegexOptions.IgnoreCase);
                MenuLink.Header = ("Link öffnen: „" + (shown.Length > 32 ? shown.Substring(0, 32) + "…" : shown) + "“").Replace("_", "__");
                MenuLink.ToolTip = menuLink;
            }
            string text = WebSearchText();
            MenuWeb.IsEnabled = text.Length > 0;
            MenuWeb.Header = text.Length == 0 ? "Im Web suchen"
                : "Im Web suchen: „" + (text.Length > 24 ? text.Substring(0, 24) + "…" : text) + "“";
            MenuClaude.Header = sel ? "Markierung an Claude senden" : "Ganzen Tab an Claude senden";
            FillClaudeMenu(MenuClaude);
        }

        private void ClaudeMenu_Opened(object s, RoutedEventArgs e)
        {
            if (e.OriginalSource == s) FillClaudeMenu((MenuItem)s);
        }

        /// <summary>Ziele aus Claudes Sprungliste: neuer Chat, Code-Sitzung in Projekt, Sitzung fortsetzen, nur nach vorne.</summary>
        private void FillClaudeMenu(MenuItem m)
        {
            m.Items.Clear();
            string folder = cur != null && !cur.Note && cur.Path != null ? ClaudeSend.ProjectFolder(cur.Path) : null;
            bool first = true; // erste "fortsetzen"-Sitzung = Strg+Alt+F
            foreach (var t in ClaudeSend.Targets(folder))
            {
                if (t == null) { m.Items.Add(new Separator()); continue; }
                string gesture = t.Url == null ? "Strg+Alt+K" : "";
                if (first && ClaudeSend.IsContinue(t)) { gesture = "Strg+Alt+F"; first = false; }
                var mi = new MenuItem { Header = t.Label.Replace("_", "__"), InputGestureText = gesture };
                var target = t;
                mi.Click += (o, a) => SendToClaude(target);
                m.Items.Add(mi);
            }
        }

        /// <summary>Markierung (sonst ganzen Tab) in die Zwischenablage und Claude-App nach vorne (ClaudeSend.cs).</summary>
        /// <summary>Strg+Alt+F: in der zuletzt benutzten Code-Sitzung aus Claudes Sprungliste fortsetzen.</summary>
        private void ContinueClaude()
        {
            if (cur == null) return;
            var t = ClaudeSend.Targets(null).FirstOrDefault(x => x != null && ClaudeSend.IsContinue(x));
            if (t != null) { SendToClaude(t); return; }
            SendToClaude(); // keine Sitzung in der Sprungliste: kopieren und Claude nach vorne
            Status.Text = "Keine Sitzung zum Fortsetzen gefunden – " + Status.Text;
        }

        private void SendToClaude(ClaudeSend.Target target = null)
        {
            if (cur == null) return;
            string text = Ed.SelectionLength > 0 ? Ed.SelectedText : cur.Document.Text;
            Status.Text = target == null ? ClaudeSend.Send(text) : ClaudeSend.Send(text, target);
        }

        /// <summary>Menü zu, Fokus zurück in den Text - sonst landet die nächste Taste nirgends.</summary>
        private void EditMenu_Closed(object s, RoutedEventArgs e) { if (IsActive) Ed.Focus(); }

        private string menuLink;

        /// <summary>
        /// Link fürs Rechtsklick-Menü: mit Markierung der Link, in dem sie liegt; ohne Markierung der Link unter
        /// der Maus (Rechtsklick setzt den Cursor nicht), sonst der am Cursor. Ganze URL auch bei Teilmarkierung.
        /// </summary>
        private string LinkForMenu()
        {
            if (cur == null) return null;
            var doc = Ed.Document;
            int a, b;
            if (Ed.SelectionLength > 0) { a = Ed.SelectionStart; b = a + Ed.SelectionLength; }
            else
            {
                var pos = Ed.GetPositionFromPoint(Mouse.GetPosition(Ed));
                a = b = pos.HasValue ? doc.GetOffset(pos.Value.Location) : Ed.CaretOffset;
            }
            var line = doc.GetLineByOffset(a);
            if (b > line.EndOffset || line.Length > 100_000) return null;
            return Links.At(doc.GetText(line), a - line.Offset, b - line.Offset);
        }

        private void OpenLink_Click(object s, RoutedEventArgs e)
        {
            if (menuLink == null) return;
            try { Process.Start(new ProcessStartInfo(menuLink) { UseShellExecute = true }); }
            catch (Exception ex) { Status.Text = "Link öffnen fehlgeschlagen: " + ex.Message; }
        }

        /// <summary>Markierter Text als Suchbegriff; Zeilenumbrüche werden Leerzeichen, dem Browser zuliebe.</summary>
        private string WebSearchText()
        {
            string sel = Regex.Replace(Ed.SelectedText ?? "", "\\s+", " ").Trim();
            return sel.Length > 500 ? sel.Substring(0, 500) : sel;
        }

        /// <summary>Markierten Text in Google suchen (Standardbrowser).</summary>
        private void WebSearch_Click(object s, RoutedEventArgs e)
        {
            string text = WebSearchText();
            if (text.Length == 0) return;
            try
            {
                Process.Start(new ProcessStartInfo("https://www.google.com/search?q=" + Uri.EscapeDataString(text)) { UseShellExecute = true });
            }
            catch (Exception ex) { Status.Text = "Web-Suche fehlgeschlagen: " + ex.Message; }
        }

        private void Eol_Click(object s, RoutedEventArgs e)
        {
            if (cur == null) return;
            cur.Codec.LineEnd = cur.Codec.LineEnd == TextCodec.CRLF ? TextCodec.LF : TextCodec.CRLF;
            FormatChanged();
        }

        /// <summary>Zeilenende/Kodierung geändert: wirkt beim nächsten Speichern (Notiz: automatisch).</summary>
        private void FormatChanged()
        {
            cur.Dirty = true;
            if (cur.Note) autosaveTimer.Start();
            RefreshTabs();
            UpdateStatus();
            ScheduleState();
        }

        private ContextMenu FormatMenu(FrameworkElement target)
        {
            var menu = new ContextMenu
            {
                Background = (Brush)FindResource("BarBrush"),
                BorderBrush = new SolidColorBrush(Color.FromRgb(0x3F, 0x3F, 0x46)),
                PlacementTarget = target, Placement = System.Windows.Controls.Primitives.PlacementMode.Top
            };
            return menu;
        }

        // ---------------------------------------------------------------- Dateityp (Statusleiste)

        private static readonly (string Label, string Ext)[] FileTypes =
        {
            ("Text", ".txt"), ("JSON", ".json"), ("XML", ".xml"), ("CSS", ".css"), ("YAML", ".yaml"), ("Markdown", ".md"),
            ("INI", ".ini"), ("SQL", ".sql"), ("C#", ".cs"), ("Java", ".java"), ("JavaScript", ".js"),
            ("PowerShell", ".ps1"), ("Batch", ".bat"),
        };

        private static string TypeLabel(string ext)
        {
            if (string.IsNullOrEmpty(ext)) return "Text";
            if (ext.Equals(".yml", StringComparison.OrdinalIgnoreCase)) return "YAML";
            foreach (var t in FileTypes) if (t.Ext.Equals(ext, StringComparison.OrdinalIgnoreCase)) return t.Label;
            return ext.TrimStart('.').ToUpperInvariant();
        }

        private void StatusType_Click(object s, MouseButtonEventArgs e)
        {
            if (cur == null) return;
            var menu = FormatMenu(StatusType);
            string curExt = System.IO.Path.GetExtension(EffectiveName(cur));
            bool known = false;
            foreach (var t in FileTypes)
            {
                bool on = t.Ext.Equals(curExt, StringComparison.OrdinalIgnoreCase);
                known |= on;
                var mi = new MenuItem { Header = t.Label, IsCheckable = true, IsChecked = on, InputGestureText = t.Ext };
                string ext = t.Ext;
                mi.Click += (o, a) => SetType(cur, ext);
                menu.Items.Add(mi);
            }
            menu.Items.Add(new Separator());
            var other = new MenuItem { Header = "Andere …", IsCheckable = true, IsChecked = !known, InputGestureText = known ? "" : curExt };
            other.Click += (o, a) =>
            {
                string x = InputBox.Show(this, "Dateityp", "Dateiendung (z. B. log, csv, py):", curExt.TrimStart('.'));
                if (string.IsNullOrWhiteSpace(x)) return;
                x = Regex.Replace(x.Trim().TrimStart('.'), @"[\\/:*?""<>|\s.]", "");
                if (x.Length > 0) SetType(cur, "." + x.ToLowerInvariant());
            };
            menu.Items.Add(other);
            menu.IsOpen = true;
        }

        /// <summary>Dateityp wechseln: Notiz wird sofort umbenannt, andere Dateien erst beim Speichern (mit Nachfrage).
        /// Färbung passt sich an; JSON/XML/CSS wird einmal formatiert, wenn der Text gültig ist (Strg+Z = zurück).</summary>
        private void SetType(Doc d, string ext)
        {
            if (d == null) return;
            if (ext.Equals(System.IO.Path.GetExtension(EffectiveName(d)), StringComparison.OrdinalIgnoreCase)) return;
            string newName = System.IO.Path.GetFileNameWithoutExtension(d.Name) + ext;
            if (d.Note) { if (!RenameNote(d, newName)) return; }
            else if (d.Path == null) d.Name = newName;
            else d.PendingExt = ext.Equals(System.IO.Path.GetExtension(d.Name), StringComparison.OrdinalIgnoreCase) ? null : ext;
            RefreshTabs();
            UpdateStatus();
            ScheduleState();
            string kind = ext.ToLowerInvariant() switch { ".json" => "JSON", ".xml" => "XML", ".css" => "CSS", _ => null };
            if (kind != null && d == cur) Format(kind, true);
        }

        private void StatusEol_Click(object s, MouseButtonEventArgs e)
        {
            if (cur == null) return;
            var menu = FormatMenu(StatusEol);
            foreach (var (label, le) in new[] { ("Windows (CR LF)", TextCodec.CRLF), ("Unix (LF)", TextCodec.LF), ("Macintosh (CR)", TextCodec.CR) })
            {
                var mi = new MenuItem { Header = label, IsCheckable = true, IsChecked = cur.Codec.LineEnd == le };
                mi.Click += (o, a) =>
                {
                    if (cur.Codec.LineEnd == le) return;
                    cur.Codec.LineEnd = le;
                    FormatChanged();
                };
                menu.Items.Add(mi);
            }
            menu.IsOpen = true;
        }

        private void StatusEnc_Click(object s, MouseButtonEventArgs e)
        {
            if (cur == null) return;
            var menu = FormatMenu(StatusEnc);
            var choices = new (string Label, Func<Encoding> Enc, bool Bom)[]
            {
                ("UTF-8", () => new UTF8Encoding(false), false),
                ("UTF-8-BOM", () => new UTF8Encoding(false), true),
                ("ANSI", () => TextCodec.Ansi, false),
                ("UTF-16 LE BOM", () => new UnicodeEncoding(false, false), true),
                ("UTF-16 BE BOM", () => new UnicodeEncoding(true, false), true),
            };
            foreach (var c in choices)
            {
                var mi = new MenuItem { Header = c.Label, IsCheckable = true, IsChecked = cur.Codec.CharsetLabel == c.Label };
                mi.Click += (o, a) =>
                {
                    if (cur.Codec.CharsetLabel == c.Label) return;
                    var enc = c.Enc();
                    if (enc.CodePage == 1252 && !FitsAnsi(cur.Document.Text) &&
                        InputBox.Choice(this, "Editor", "Nicht alle Zeichen gibt es in ANSI (Windows-1252) – sie werden beim Speichern zu „?“.\n\nTrotzdem umstellen?",
                            "Abbrechen", "Umstellen") != 1) return;
                    cur.Codec.Enc = enc;
                    cur.Codec.Bom = c.Bom;
                    FormatChanged();
                };
                menu.Items.Add(mi);
            }
            menu.IsOpen = true;
        }

        private static bool FitsAnsi(string text)
        {
            try
            {
                Encoding.GetEncoding(1252, EncoderFallback.ExceptionFallback, DecoderFallback.ReplacementFallback).GetBytes(text);
                return true;
            }
            catch (EncoderFallbackException) { return false; }
        }

        private void Find_Click(object s, RoutedEventArgs e) => search.Open();
        private void FindNext_Click(object s, RoutedEventArgs e) => search.FindNext();
        private void FindPrev_Click(object s, RoutedEventArgs e) => search.FindPrevious();

        private void Goto_Click(object s, RoutedEventArgs e)
        {
            if (cur == null) return;
            string n = InputBox.Show(this, "Gehe zu Zeile", $"Zeile (1 - {cur.Document.LineCount}):", "");
            if (int.TryParse(n, out int line))
            {
                line = Math.Max(1, Math.Min(line, cur.Document.LineCount));
                Ed.CaretOffset = cur.Document.GetLineByNumber(line).Offset;
                Ed.ScrollToLine(line);
                Ed.Focus();
            }
        }

        private void Dark_Click(object s, RoutedEventArgs e) { dark = !dark; ApplyColors(); ScheduleState(); }
        private void Wrap_Click(object s, RoutedEventArgs e) { wrap = !wrap; ApplyColors(); ScheduleState(); }
        private void Numbers_Click(object s, RoutedEventArgs e) { numbers = !numbers; ApplyColors(); ScheduleState(); }
        private void CharCode_Click(object s, RoutedEventArgs e) => CharCode(Ed.SelectionStart, Ed.SelectionLength);

        /// <summary>Zeichen per Code bearbeiten (len &gt; 0) oder einfügen; Ergebnis live, Rückgängig geht.</summary>
        private void CharCode(int offset, int len)
        {
            if (cur == null || offset < 0 || offset + len > Ed.Document.TextLength) return;
            string r = CharCodeBox.Show(this, len > 0 ? "Zeichen bearbeiten" : "Zeichen per Code",
                len > 0 ? Ed.Document.GetText(offset, len) : null);
            if (r == null) return;
            Ed.Document.Replace(offset, len, r);
            Ed.CaretOffset = offset + r.Length;
            Ed.Focus();
        }

        private void Special_Click(object s, RoutedEventArgs e) { special = !special; ApplyColors(); ScheduleState(); }
        private void Emoji_Click(object s, RoutedEventArgs e) { emojiCodes = !emojiCodes; ApplyColors(); ScheduleState(); }
        private void Font_Click(object s, RoutedEventArgs e)
        {
            var r = FontBox.Show(this, fontFamily, fontSize, dark);
            if (r == null) return;
            fontFamily = r.Value.Family;
            fontSize = r.Value.Size;
            Ed.FontFamily = new FontFamily(fontFamily);
            Ed.FontSize = fontSize;
            ScheduleState();
        }
    }
}
