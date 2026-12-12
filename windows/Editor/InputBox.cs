using System;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace InteksEditor
{
    /// <summary>Kleiner dunkler Eingabedialog (Umbenennen, Gehe zu Zeile).</summary>
    public static class InputBox
    {
        public static string Show(Window owner, string title, string prompt, string value)
        {
            var bar = new SolidColorBrush(Color.FromRgb(0x2D, 0x2D, 0x30));
            var w = new Window
            {
                Title = title, Owner = owner, Width = 380, SizeToContent = SizeToContent.Height,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, ResizeMode = ResizeMode.NoResize,
                Background = bar, ShowInTaskbar = false
            };
            var box = new TextBox
            {
                Text = value, Margin = new Thickness(0, 6, 0, 12), Padding = new Thickness(4), FontSize = 14,
                Background = new SolidColorBrush(Color.FromRgb(0x1E, 0x1E, 0x1E)), Foreground = Brushes.White,
                CaretBrush = Brushes.White, BorderBrush = new SolidColorBrush(Color.FromRgb(0x3F, 0x3F, 0x46))
            };
            var ok = new Button { Content = "OK", IsDefault = true, Width = 80, Margin = new Thickness(0, 0, 8, 0) };
            var cancel = new Button { Content = "Abbrechen", IsCancel = true, Width = 80 };
            ok.Click += (s, e) => w.DialogResult = true;
            // Enter = übernehmen, Esc = abbrechen – direkt im Feld, unabhängig vom Standardknopf
            box.PreviewKeyDown += (s, e) =>
            {
                if (e.Key == System.Windows.Input.Key.Enter) { e.Handled = true; w.DialogResult = true; }
                else if (e.Key == System.Windows.Input.Key.Escape) { e.Handled = true; w.DialogResult = false; }
            };
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
            buttons.Children.Add(ok);
            buttons.Children.Add(cancel);
            var panel = new StackPanel { Margin = new Thickness(14) };
            panel.Children.Add(new TextBlock { Text = prompt, Foreground = new SolidColorBrush(Color.FromRgb(0xE0, 0xE0, 0xE0)), FontSize = 14 });
            panel.Children.Add(box);
            panel.Children.Add(buttons);
            w.Content = panel;
            w.Loaded += (s, e) => { box.Focus(); box.SelectAll(); };
            return w.ShowDialog() == true ? box.Text : null;
        }

        /// <summary>Frage mit eigenen Knöpfen; Rückgabe = Index des Knopfs, -1 = Fenster geschlossen/Esc.
        /// Der erste Knopf ist Standard (Enter).</summary>
        public static int Choice(Window owner, string title, string text, params string[] labels)
        {
            var bar = new SolidColorBrush(Color.FromRgb(0x2D, 0x2D, 0x30));
            var w = new Window
            {
                Title = title, Owner = owner, Width = 440, SizeToContent = SizeToContent.Height,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, ResizeMode = ResizeMode.NoResize,
                Background = bar, ShowInTaskbar = false
            };
            int result = -1;
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
            for (int i = 0; i < labels.Length; i++)
            {
                int idx = i;
                var b = new Button { Content = labels[i], MinWidth = 90, Padding = new Thickness(8, 2, 8, 2), IsDefault = i == 0,
                    Margin = new Thickness(i == 0 ? 0 : 8, 0, 0, 0) };
                b.Click += (s, e) => { result = idx; w.DialogResult = true; };
                buttons.Children.Add(b);
            }
            var panel = new StackPanel { Margin = new Thickness(14) };
            panel.Children.Add(new TextBlock { Text = text, Foreground = new SolidColorBrush(Color.FromRgb(0xE0, 0xE0, 0xE0)),
                FontSize = 14, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 14) });
            panel.Children.Add(buttons);
            w.Content = panel;
            w.PreviewKeyDown += (s, e) => { if (e.Key == System.Windows.Input.Key.Escape) w.Close(); };
            w.ShowDialog();
            return result;
        }
    }

    /// <summary>Dunkler Dialog: Schriftart + Schriftgröße mit Vorschau.</summary>
    public static class FontBox
    {
        public static (string Family, double Size)? Show(Window owner, string family, double size, bool dark)
        {
            var bar = new SolidColorBrush(Color.FromRgb(0x2D, 0x2D, 0x30));
            var text = new SolidColorBrush(Color.FromRgb(0xE0, 0xE0, 0xE0));
            var field = new SolidColorBrush(Color.FromRgb(0x1E, 0x1E, 0x1E));
            var border = new SolidColorBrush(Color.FromRgb(0x3F, 0x3F, 0x46));
            var w = new Window
            {
                Title = "Schrift", Owner = owner, Width = 460, SizeToContent = SizeToContent.Height,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, ResizeMode = ResizeMode.NoResize,
                Background = bar, ShowInTaskbar = false
            };
            var families = Fonts.SystemFontFamilies.Select(f => f.Source).Distinct().OrderBy(n => n).ToList();
            if (!families.Contains(family)) families.Insert(0, family);
            var list = new ListBox
            {
                ItemsSource = families, Height = 240, Background = field, Foreground = text, BorderBrush = border,
                FontSize = 14, SelectedItem = family
            };
            var sizes = new ComboBox { Width = 80, FontSize = 14, HorizontalAlignment = HorizontalAlignment.Left };
            for (int i = 8; i <= 40; i++) sizes.Items.Add(i);
            sizes.SelectedItem = (int)Math.Round(Math.Max(8, Math.Min(40, size)));
            var preview = new TextBox
            {
                Text = "AaBbCc 0123 {}[]() äöü ß €\nif (x == 1) return \"Hallo\";", IsReadOnly = true, AcceptsReturn = true,
                Height = 90, Padding = new Thickness(6), BorderBrush = border,
                Background = dark ? field : Brushes.White,
                Foreground = dark ? new SolidColorBrush(Color.FromRgb(0xDC, 0xDC, 0xDC)) : Brushes.Black,
                VerticalScrollBarVisibility = ScrollBarVisibility.Disabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto
            };
            void Update()
            {
                if (list.SelectedItem is string f) preview.FontFamily = new FontFamily(f);
                if (sizes.SelectedItem is int sz) preview.FontSize = sz;
            }
            list.SelectionChanged += (s, e) => Update();
            sizes.SelectionChanged += (s, e) => Update();
            Update();

            var ok = new Button { Content = "OK", IsDefault = true, Width = 80, Margin = new Thickness(0, 0, 8, 0) };
            var std = new Button { Content = "Standard", Width = 80, Margin = new Thickness(0, 0, 8, 0) };
            var cancel = new Button { Content = "Abbrechen", IsCancel = true, Width = 80 };
            ok.Click += (s, e) => w.DialogResult = true;
            std.Click += (s, e) => { list.SelectedItem = "Consolas"; sizes.SelectedItem = 14; list.ScrollIntoView("Consolas"); };
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
            buttons.Children.Add(std);
            buttons.Children.Add(ok);
            buttons.Children.Add(cancel);

            TextBlock Caption(string t) => new TextBlock { Text = t, Foreground = text, FontSize = 14, Margin = new Thickness(0, 0, 0, 4) };
            var panel = new StackPanel { Margin = new Thickness(14) };
            panel.Children.Add(Caption("Schriftart:"));
            panel.Children.Add(list);
            panel.Children.Add(new Border { Height = 10 });
            panel.Children.Add(Caption("Größe:"));
            panel.Children.Add(sizes);
            panel.Children.Add(new Border { Height = 10 });
            panel.Children.Add(preview);
            panel.Children.Add(new TextBlock
            {
                Text = "Tastenkürzel: Strg++ größer · Strg+- kleiner · Strg+0 Standardgröße · Strg+Mausrad",
                Foreground = new SolidColorBrush(Color.FromRgb(0x9A, 0x9A, 0x9A)), FontSize = 12, TextWrapping = TextWrapping.Wrap,
                Margin = new Thickness(0, 8, 0, 0)
            });
            panel.Children.Add(new Border { Height = 12 });
            panel.Children.Add(buttons);
            w.Content = panel;
            w.Loaded += (s, e) => { list.ScrollIntoView(list.SelectedItem); list.Focus(); };
            if (w.ShowDialog() != true || !(list.SelectedItem is string fam) || !(sizes.SelectedItem is int size2)) return null;
            return (fam, size2);
        }
    }
}
