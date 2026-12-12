using System.Globalization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using ICSharpCode.AvalonEdit.Editing;
using ICSharpCode.AvalonEdit.Rendering;

namespace InteksEditor
{
    /// <summary>Zeilennummern auf grauem Streifen wie in der Android-App (grenzt das Fenster auch vor Weiß ab).</summary>
    public class GutterMargin : LineNumberMargin
    {
        public Brush Back;

        protected override Size MeasureOverride(Size availableSize)
        {
            var s = base.MeasureOverride(availableSize);
            return new Size(s.Width + 10, s.Height); // Luft links; Zahlen stehen rechtsbündig
        }

        protected override void OnRender(DrawingContext dc)
        {
            if (Back != null) dc.DrawRectangle(Back, null, new Rect(RenderSize));
            base.OnRender(dc);
        }
    }

    /// <summary>
    /// "Sonderzeichen anzeigen" / "Emoji als Code" wie in der Android-App: unsichtbare/exotische Zeichen und auf Wunsch
    /// Emoji erscheinen als Kästchen mit ihrem Code (U+200B). Nur Darstellung, der Text bleibt unverändert.
    /// </summary>
    public class CodeGenerator : VisualLineElementGenerator
    {
        public bool Special, Emoji;
        public Brush Fore = Brushes.Gray;
        /// <summary>Klick auf ein Kästchen: Offset und Länge des Zeichens im Dokument.</summary>
        public System.Action<int, int> CodeClicked;

        /// <summary>Steuer-/Formatzeichen, Leerzeichen-Varianten, Zeilen-/Absatztrenner (nicht Tab/Umbruch/Leerzeichen).</summary>
        public static bool Invisible(int cp)
        {
            if (cp == '\t' || cp == '\n' || cp == '\r' || cp == ' ') return false;
            var t = CharUnicodeInfo.GetUnicodeCategory(cp);
            return t == UnicodeCategory.Control || t == UnicodeCategory.Format || t == UnicodeCategory.SpaceSeparator
                   || t == UnicodeCategory.LineSeparator || t == UnicodeCategory.ParagraphSeparator;
        }

        public static bool IsEmoji(int cp) =>
            (cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF) || (cp >= 0x2B00 && cp <= 0x2BFF)
            || cp == 0xFE0F || cp == 0x20E3 || (cp >= 0xE0020 && cp <= 0xE007F);

        private bool Match(int cp) => (Special && Invisible(cp)) || (Emoji && IsEmoji(cp));

        private int CodePointAt(int offset, int end, out int len)
        {
            var doc = CurrentContext.Document;
            char c = doc.GetCharAt(offset);
            len = 1;
            if (char.IsHighSurrogate(c) && offset + 1 < end && char.IsLowSurrogate(doc.GetCharAt(offset + 1)))
            {
                len = 2;
                return char.ConvertToUtf32(c, doc.GetCharAt(offset + 1));
            }
            return c;
        }

        public override int GetFirstInterestedOffset(int startOffset)
        {
            if (!Special && !Emoji) return -1;
            int end = CurrentContext.VisualLine.LastDocumentLine.EndOffset;
            for (int i = startOffset; i < end; i++)
            {
                int cp = CodePointAt(i, end, out int len);
                if (Match(cp)) return i;
                i += len - 1;
            }
            return -1;
        }

        public override VisualLineElement ConstructElement(int offset)
        {
            int end = CurrentContext.VisualLine.LastDocumentLine.EndOffset;
            int cp = CodePointAt(offset, end, out int len);
            if (!Match(cp)) return null;
            double em = CurrentContext.GlobalTextRunProperties.FontRenderingEmSize;
            var box = new Border
            {
                Child = new TextBlock { Text = $"U+{cp:X4}", FontSize = em * 0.7, Foreground = Fore, FontFamily = new FontFamily("Segoe UI") },
                BorderBrush = Fore, BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(3),
                Padding = new Thickness(2, 0, 2, 0), Margin = new Thickness(1, 0, 1, 0), VerticalAlignment = VerticalAlignment.Center
            };
            box.Cursor = System.Windows.Input.Cursors.Hand;
            box.ToolTip = "Klicken: Zeichen bearbeiten";
            box.MouseLeftButtonDown += (s, e) => { e.Handled = true; CodeClicked?.Invoke(offset, len); };
            return new InlineObjectElement(len, box);
        }
    }

    /// <summary>Zeilenende als kleines Kästchen mit CRLF/LF/CR (im Editor steht intern immer "\n").</summary>
    public class EolRenderer : IBackgroundRenderer
    {
        public bool Show;
        public string Label = "CRLF";
        public Brush Fore = Brushes.Gray;

        public KnownLayer Layer => KnownLayer.Background;

        public void Draw(TextView view, DrawingContext dc)
        {
            if (!Show || !view.VisualLinesValid) return;
            double em = view.DefaultLineHeight;
            var dpi = VisualTreeHelper.GetDpi(view).PixelsPerDip;
            var pen = new Pen(Fore, 1);
            foreach (VisualLine vl in view.VisualLines)
            {
                if (vl.LastDocumentLine.NextLine == null) continue; // letzte Zeile hat kein Zeilenende
                var p = vl.GetVisualPosition(vl.VisualLength, VisualYPosition.TextTop) - view.ScrollOffset;
                var ft = new FormattedText(Label, CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
                    new Typeface(new FontFamily("Segoe UI"), FontStyles.Normal, FontWeights.Bold, FontStretches.Normal), em * 0.55, Fore, dpi);
                double x = p.X + em * 0.3, h = ft.Height, y = p.Y + (em - h) / 2;
                dc.DrawRoundedRectangle(null, pen, new Rect(x, y, ft.Width + 6, h), 3, 3);
                dc.DrawText(ft, new Point(x + 3, y));
            }
        }
    }

    /// <summary>Zeichen per Code: links Code, rechts Ergebnis (live), wie in der Android-App.</summary>
    public static class CharCodeBox
    {
        /// <summary>"1F600", "U+1F600", "\\u{1F600}", "0x1F600", "&amp;#x1F600;" - mehrere mit Leerzeichen/Komma; null = ungültig.</summary>
        public static string Parse(string input)
        {
            var sb = new System.Text.StringBuilder();
            foreach (var p in System.Text.RegularExpressions.Regex.Split((input ?? "").Trim(), @"[\s,]+"))
            {
                if (p.Length == 0) continue;
                string h = System.Text.RegularExpressions.Regex.Replace(p, @"(?i)^(u\+|\\u\{|\\u|0x|&#x)", "");
                h = System.Text.RegularExpressions.Regex.Replace(h, @"[};]$", "");
                if (!int.TryParse(h, NumberStyles.HexNumber, CultureInfo.InvariantCulture, out int cp)) return null;
                if (cp < 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) return null;
                sb.Append(char.ConvertFromUtf32(cp));
            }
            return sb.Length == 0 ? null : sb.ToString();
        }

        public static string ToCodes(string s)
        {
            var parts = new System.Collections.Generic.List<string>();
            for (int i = 0; i < s.Length; i++)
            {
                int cp = char.ConvertToUtf32(s, i);
                if (cp > 0xFFFF) i++;
                parts.Add(cp.ToString("X4"));
            }
            return string.Join(" ", parts);
        }

        public static string Show(Window owner, string title, string current)
        {
            var bar = new SolidColorBrush(Color.FromRgb(0x2D, 0x2D, 0x30));
            var w = new Window
            {
                Title = title, Owner = owner, Width = 420, SizeToContent = SizeToContent.Height,
                WindowStartupLocation = WindowStartupLocation.CenterOwner, ResizeMode = ResizeMode.NoResize,
                Background = bar, ShowInTaskbar = false
            };
            var box = new TextBox
            {
                Text = current == null ? "" : ToCodes(current), Padding = new Thickness(4), FontSize = 14, FontFamily = new FontFamily("Consolas"),
                Background = new SolidColorBrush(Color.FromRgb(0x1E, 0x1E, 0x1E)), Foreground = Brushes.White,
                CaretBrush = Brushes.White, BorderBrush = new SolidColorBrush(Color.FromRgb(0x3F, 0x3F, 0x46)),
                VerticalAlignment = VerticalAlignment.Center
            };
            var result = new TextBlock { FontSize = 34, Foreground = Brushes.White, MinWidth = 64, TextAlignment = TextAlignment.Center,
                Margin = new Thickness(12, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
            var ok = new Button { Content = "OK", IsDefault = true, Width = 80, Margin = new Thickness(0, 0, 8, 0) };
            var cancel = new Button { Content = "Abbrechen", IsCancel = true, Width = 80 };
            void Update()
            {
                string r = Parse(box.Text);
                result.Text = r ?? "?";
                ok.IsEnabled = r != null;
            }
            box.TextChanged += (s, e) => Update();
            ok.Click += (s, e) => w.DialogResult = true;
            var row = new DockPanel { Margin = new Thickness(0, 0, 0, 12) };
            DockPanel.SetDock(result, Dock.Right);
            row.Children.Add(result);
            row.Children.Add(box);
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
            buttons.Children.Add(ok);
            buttons.Children.Add(cancel);
            var panel = new StackPanel { Margin = new Thickness(14) };
            panel.Children.Add(new TextBlock { Text = "Code(s), z. B. 1F600 oder 1F468 200D 1F4BB:", FontSize = 13,
                Foreground = new SolidColorBrush(Color.FromRgb(0xE0, 0xE0, 0xE0)), Margin = new Thickness(0, 0, 0, 6) });
            panel.Children.Add(row);
            panel.Children.Add(buttons);
            w.Content = panel;
            Update();
            w.Loaded += (s, e) => { box.Focus(); box.SelectAll(); };
            return w.ShowDialog() == true ? Parse(box.Text) : null;
        }
    }
}
