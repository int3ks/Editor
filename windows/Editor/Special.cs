using System.Globalization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using ICSharpCode.AvalonEdit.Rendering;

namespace InteksEditor
{
    /// <summary>
    /// "Sonderzeichen anzeigen" / "Emoji als Code" wie in der Android-App: unsichtbare/exotische Zeichen und auf Wunsch
    /// Emoji erscheinen als Kästchen mit ihrem Code (U+200B). Nur Darstellung, der Text bleibt unverändert.
    /// </summary>
    public class CodeGenerator : VisualLineElementGenerator
    {
        public bool Special, Emoji;
        public Brush Fore = Brushes.Gray;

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
}
