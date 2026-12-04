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
}
