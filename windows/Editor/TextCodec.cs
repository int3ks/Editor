using System;
using System.Text;

namespace InteksEditor
{
    /// <summary>
    /// Text laden/speichern wie Notepad++ (und wie TextCodec in der Android-App): Kodierung (BOM, UTF-8, sonst ANSI =
    /// windows-1252) und Zeilenende (CRLF/LF/CR) werden erkannt und beim Speichern genauso geschrieben.
    /// Im Editor steht immer "\n".
    /// </summary>
    public class TextCodec
    {
        public const string CRLF = "\r\n", LF = "\n", CR = "\r";

        public string Text = "";
        public Encoding Enc = new UTF8Encoding(false);
        public bool Bom;
        public string LineEnd = CRLF;

        static TextCodec()
        {
            Encoding.RegisterProvider(CodePagesEncodingProvider.Instance); // windows-1252
        }

        public static Encoding Ansi => Encoding.GetEncoding(1252);

        public static TextCodec Decode(byte[] b)
        {
            var t = new TextCodec();
            int off = 0;
            if (b.Length >= 3 && b[0] == 0xEF && b[1] == 0xBB && b[2] == 0xBF) { t.Bom = true; off = 3; }
            else if (b.Length >= 2 && b[0] == 0xFF && b[1] == 0xFE) { t.Enc = new UnicodeEncoding(false, false); t.Bom = true; off = 2; }
            else if (b.Length >= 2 && b[0] == 0xFE && b[1] == 0xFF) { t.Enc = new UnicodeEncoding(true, false); t.Bom = true; off = 2; }
            string s;
            if (t.Enc is UTF8Encoding && !t.Bom)
            {
                try { s = new UTF8Encoding(false, true).GetString(b); }
                catch (DecoderFallbackException) { t.Enc = Ansi; s = Ansi.GetString(b); } // kein gültiges UTF-8 -> ANSI
            }
            else
            {
                s = t.Enc.GetString(b, off, b.Length - off);
            }
            int crlf = s.IndexOf("\r\n", StringComparison.Ordinal), lf = s.IndexOf('\n'), cr = s.IndexOf('\r');
            if (crlf >= 0 && crlf <= lf) t.LineEnd = CRLF;
            else if (lf >= 0) t.LineEnd = LF;
            else if (cr >= 0) t.LineEnd = CR;
            t.Text = Normalize(s);
            return t;
        }

        public static string Normalize(string s) => s.Replace("\r\n", "\n").Replace('\r', '\n');

        public byte[] Encode(string editorText)
        {
            string s = Normalize(editorText);
            if (LineEnd != LF) s = s.Replace("\n", LineEnd);
            byte[] body = Enc.GetBytes(s);
            // BOM selbst schreiben: GetPreamble() ist bei UTF8Encoding(false)/UnicodeEncoding(_, false) leer
            byte[] head = !Bom ? Array.Empty<byte>()
                : Enc.CodePage == 1200 ? new byte[] { 0xFF, 0xFE }
                : Enc.CodePage == 1201 ? new byte[] { 0xFE, 0xFF }
                : Enc is UTF8Encoding ? new byte[] { 0xEF, 0xBB, 0xBF } : Enc.GetPreamble();
            var outp = new byte[head.Length + body.Length];
            Buffer.BlockCopy(head, 0, outp, 0, head.Length);
            Buffer.BlockCopy(body, 0, outp, head.Length, body.Length);
            return outp;
        }

        public string LineEndLabel => LineEnd == CRLF ? "Windows (CR LF)" : LineEnd == LF ? "Unix (LF)" : "Macintosh (CR)";

        public string CharsetLabel
        {
            get
            {
                if (Enc is UTF8Encoding) return Bom ? "UTF-8-BOM" : "UTF-8";
                if (Enc is UnicodeEncoding u) return u.WebName.Contains("BE", StringComparison.OrdinalIgnoreCase) ? "UTF-16 BE BOM" : "UTF-16 LE BOM";
                return "ANSI";
            }
        }

        public string EncName => Enc is UTF8Encoding ? "utf-8" : Enc.WebName;

        public static Encoding FromName(string n)
        {
            switch ((n ?? "utf-8").ToLowerInvariant())
            {
                case "utf-8": return new UTF8Encoding(false);
                case "utf-16": return new UnicodeEncoding(false, false);
                case "utf-16be": case "unicodefffe": return new UnicodeEncoding(true, false);
                default:
                    try { return Encoding.GetEncoding(n); } catch { return new UTF8Encoding(false); }
            }
        }
    }
}
