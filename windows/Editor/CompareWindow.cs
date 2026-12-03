using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Markup;
using System.Windows.Media;

namespace InteksEditor
{
    /// <summary>Zwei Tabs nebeneinander vergleichen (nur ansehen): geänderte Zeilen gelb, gelöschte rot, neue grün.</summary>
    public class CompareWindow : Window
    {
        public class RowView
        {
            public string LNr { get; set; }
            public string LText { get; set; }
            public string RNr { get; set; }
            public string RText { get; set; }
            public Brush LBg { get; set; }
            public Brush RBg { get; set; }
            public bool Diff;
        }

        private readonly List<RowView> all = new List<RowView>();
        private readonly ListBox list;

        private const string RowTemplate = @"
<DataTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation'>
  <Grid>
    <Grid.ColumnDefinitions>
      <ColumnDefinition Width='Auto' SharedSizeGroup='nl'/><ColumnDefinition Width='*'/>
      <ColumnDefinition Width='Auto' SharedSizeGroup='nr'/><ColumnDefinition Width='*'/>
    </Grid.ColumnDefinitions>
    <TextBlock Grid.Column='0' Text='{Binding LNr}' Background='{Binding LBg}' Foreground='#FF858585' TextAlignment='Right' Padding='6,0,6,0'/>
    <TextBlock Grid.Column='1' Text='{Binding LText}' Background='{Binding LBg}' TextWrapping='Wrap' Padding='2,0,8,0'/>
    <TextBlock Grid.Column='2' Text='{Binding RNr}' Background='{Binding RBg}' Foreground='#FF858585' TextAlignment='Right' Padding='6,0,6,0'/>
    <TextBlock Grid.Column='3' Text='{Binding RText}' Background='{Binding RBg}' TextWrapping='Wrap' Padding='2,0,8,0'/>
  </Grid>
</DataTemplate>";

        private const string ItemStyle = @"
<Style xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' TargetType='ListBoxItem'>
  <Setter Property='Focusable' Value='False'/>
  <Setter Property='HorizontalContentAlignment' Value='Stretch'/>
  <Setter Property='Template'><Setter.Value>
    <ControlTemplate TargetType='ListBoxItem'><ContentPresenter/></ControlTemplate>
  </Setter.Value></Setter>
</Style>";

        public CompareWindow(Window owner, string leftName, string leftText, string rightName, string rightText,
                             bool dark, double fontSize)
        {
            Owner = owner;
            Title = $"Vergleich: {leftName} ↔ {rightName}";
            Width = 1100;
            Height = 750;
            WindowStartupLocation = WindowStartupLocation.CenterOwner;
            Icon = owner.Icon;
            var bar = new SolidColorBrush(Color.FromRgb(0x2D, 0x2D, 0x30));
            var barText = new SolidColorBrush(Color.FromRgb(0xE0, 0xE0, 0xE0));
            Background = bar;

            Brush B(uint c) { var b = new SolidColorBrush(Color.FromArgb(0xFF, (byte)(c >> 16), (byte)(c >> 8), (byte)c)); b.Freeze(); return b; }
            Brush bg = B(dark ? 0x1E1E1Eu : 0xFFFFFFu), fg = B(dark ? 0xDCDCDCu : 0x000000u);
            Brush chg = B(dark ? 0x4B4218u : 0xFFF3C4u), del = B(dark ? 0x5A1E1Eu : 0xFFD7D7u),
                  ins = B(dark ? 0x1E4620u : 0xD4F5D4u), none = B(dark ? 0x2A2A2Au : 0xEEEEEEu);

            string[] a = Lines(leftText), b = Lines(rightText);
            var rows = LineDiff.Compare(a, b);
            int diffs = 0;
            if (rows != null)
            {
                foreach (var r in rows)
                {
                    var rv = new RowView
                    {
                        LNr = r.Left >= 0 ? (r.Left + 1).ToString() : "",
                        LText = r.Left >= 0 ? a[r.Left] : "",
                        RNr = r.Right >= 0 ? (r.Right + 1).ToString() : "",
                        RText = r.Right >= 0 ? b[r.Right] : "",
                        Diff = r.Kind != LineDiff.Same
                    };
                    rv.LBg = r.Kind == LineDiff.Same ? bg : r.Kind == LineDiff.Inserted ? none : r.Kind == LineDiff.Deleted ? del : chg;
                    rv.RBg = r.Kind == LineDiff.Same ? bg : r.Kind == LineDiff.Deleted ? none : r.Kind == LineDiff.Inserted ? ins : chg;
                    if (rv.Diff) diffs++;
                    all.Add(rv);
                }
            }

            var header = new DockPanel { Background = bar };
            var onlyDiff = new CheckBox
            {
                Content = "Nur Unterschiede", Foreground = barText, VerticalAlignment = VerticalAlignment.Center,
                Margin = new Thickness(8, 0, 12, 0), FontSize = 13
            };
            DockPanel.SetDock(onlyDiff, Dock.Right);
            header.Children.Add(onlyDiff);
            header.Children.Add(new TextBlock
            {
                Foreground = barText, FontSize = 13, Padding = new Thickness(10, 6, 10, 6),
                Text = rows == null ? "Zu viele Unterschiede für einen sinnvollen Vergleich."
                    : $"{leftName}   ↔   {rightName}      ({(diffs == 0 ? "keine Unterschiede" : diffs == 1 ? "1 geänderte Zeile" : diffs + " geänderte Zeilen")})"
            });

            list = new ListBox
            {
                Background = bg, Foreground = fg, BorderThickness = new Thickness(0),
                FontFamily = new FontFamily("Consolas"), FontSize = fontSize,
                ItemTemplate = (DataTemplate)XamlReader.Parse(RowTemplate),
                ItemContainerStyle = (Style)XamlReader.Parse(ItemStyle),
                ItemsSource = all
            };
            Grid.SetIsSharedSizeScope(list, true);
            ScrollViewer.SetHorizontalScrollBarVisibility(list, ScrollBarVisibility.Disabled);
            VirtualizingPanel.SetIsVirtualizing(list, true);
            VirtualizingPanel.SetScrollUnit(list, ScrollUnit.Pixel);
            onlyDiff.Checked += (s, e) => list.ItemsSource = all.Where(r => r.Diff).ToList();
            onlyDiff.Unchecked += (s, e) => list.ItemsSource = all;

            var root = new DockPanel();
            DockPanel.SetDock(header, Dock.Top);
            root.Children.Add(header);
            root.Children.Add(list);
            Content = root;
            KeyDown += (s, e) => { if (e.Key == System.Windows.Input.Key.Escape) Close(); };
        }

        private static string[] Lines(string t) => TextCodec.Normalize(t).Split('\n');
    }
}
