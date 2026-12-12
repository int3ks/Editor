using System;
using System.IO;
using System.Text;
using System.Xml;
using System.Xml.Linq;

namespace InteksEditor
{
    /// <summary>Syntaxfehler beim Formatieren, Zeile/Spalte ab 1 (relativ zum formatierten Text).</summary>
    public class SyntaxError : Exception
    {
        public readonly int Line, Column;
        public SyntaxError(string msg, int line, int column) : base(msg) { Line = line; Column = column; }
    }

    /// <summary>
    /// JSON lesbar formatieren (4 Leerzeichen, wie Formatters.java in der Android-App). Eigener strenger Parser:
    /// Reihenfolge der Schlüssel, Zahlen und Escapes bleiben exakt wie im Original; bei falscher Syntax SyntaxError.
    /// </summary>
    public static class JsonFormat
    {
        public static string Format(string s)
        {
            var p = new Parser(s);
            p.Ws();
            if (p.I >= s.Length) throw p.Err("Kein JSON gefunden");
            p.Value(0);
            p.Ws();
            if (p.I < s.Length) throw p.Err("Unerwartetes Zeichen nach dem Ende des JSON");
            return p.Sb.ToString();
        }

        private class Parser
        {
            private readonly string s;
            public int I;
            public readonly StringBuilder Sb = new StringBuilder();

            public Parser(string s)
            {
                this.s = s;
                if (s.Length > 0 && s[0] == '﻿') I = 1;
            }

            private char Peek() => I < s.Length ? s[I] : '\0';

            public void Ws()
            {
                while (I < s.Length && (s[I] == ' ' || s[I] == '\t' || s[I] == '\n' || s[I] == '\r')) I++;
            }

            private void Indent(int depth) => Sb.Append(' ', depth * 4);

            public void Value(int depth)
            {
                Ws();
                char c = Peek();
                if (I >= s.Length) throw Err("Unerwartetes Ende – Wert fehlt");
                if (c == '{')
                {
                    I++;
                    Ws();
                    if (Peek() == '}') { I++; Sb.Append("{}"); return; }
                    Sb.Append('{');
                    while (true)
                    {
                        Sb.Append('\n');
                        Indent(depth + 1);
                        Ws();
                        if (Peek() != '"') throw Err("Schlüssel in Anführungszeichen erwartet");
                        Str();
                        Ws();
                        if (Peek() != ':') throw Err("':' erwartet");
                        I++;
                        Sb.Append(": ");
                        Value(depth + 1);
                        Ws();
                        char n = Peek();
                        if (n == ',') { I++; Sb.Append(','); continue; }
                        if (n == '}') { I++; break; }
                        throw Err("',' oder '}' erwartet");
                    }
                    Sb.Append('\n');
                    Indent(depth);
                    Sb.Append('}');
                }
                else if (c == '[')
                {
                    I++;
                    Ws();
                    if (Peek() == ']') { I++; Sb.Append("[]"); return; }
                    Sb.Append('[');
                    while (true)
                    {
                        Sb.Append('\n');
                        Indent(depth + 1);
                        Value(depth + 1);
                        Ws();
                        char n = Peek();
                        if (n == ',') { I++; Sb.Append(','); continue; }
                        if (n == ']') { I++; break; }
                        throw Err("',' oder ']' erwartet");
                    }
                    Sb.Append('\n');
                    Indent(depth);
                    Sb.Append(']');
                }
                else if (c == '"') Str();
                else if (c == '-' || (c >= '0' && c <= '9')) Number();
                else if (!Literal("true") && !Literal("false") && !Literal("null"))
                    throw Err($"Unerwartetes Zeichen '{c}'");
            }

            private bool Literal(string w)
            {
                if (string.CompareOrdinal(s, I, w, 0, w.Length) != 0) return false;
                I += w.Length;
                Sb.Append(w);
                return true;
            }

            private void Str()
            {
                int start = I++;
                while (true)
                {
                    if (I >= s.Length) { I = start; throw Err("Zeichenkette nicht abgeschlossen"); }
                    char c = s[I];
                    if (c == '"') { I++; break; }
                    if (c == '\\')
                    {
                        I++;
                        char e = Peek();
                        if ("\"\\/bfnrt".IndexOf(e) >= 0 && e != '\0') I++;
                        else if (e == 'u')
                        {
                            I++;
                            for (int k = 0; k < 4; k++, I++)
                                if (!Uri.IsHexDigit(Peek())) throw Err("Ungültige \\u-Escape-Sequenz");
                        }
                        else throw Err("Ungültige Escape-Sequenz");
                    }
                    else if (c < 0x20) throw Err("Steuerzeichen/Zeilenumbruch in Zeichenkette");
                    else I++;
                }
                Sb.Append(s, start, I - start);
            }

            private void Number()
            {
                int start = I;
                if (Peek() == '-') I++;
                if (Peek() == '0') I++;
                else if (Peek() >= '1' && Peek() <= '9') Digits();
                else throw Err("Ungültige Zahl");
                if (Peek() == '.')
                {
                    I++;
                    if (!char.IsAsciiDigit(Peek())) throw Err("Ziffer nach '.' erwartet");
                    Digits();
                }
                if (Peek() == 'e' || Peek() == 'E')
                {
                    I++;
                    if (Peek() == '+' || Peek() == '-') I++;
                    if (!char.IsAsciiDigit(Peek())) throw Err("Ziffer im Exponenten erwartet");
                    Digits();
                }
                Sb.Append(s, start, I - start);
            }

            private void Digits()
            {
                while (char.IsAsciiDigit(Peek())) I++;
            }

            public SyntaxError Err(string msg)
            {
                int line = 1, lineStart = 0;
                for (int k = 0; k < Math.Min(I, s.Length); k++)
                    if (s[k] == '\n') { line++; lineStart = k + 1; }
                return new SyntaxError(msg, line, I - lineStart + 1);
            }
        }
    }

    /// <summary>XML lesbar einrücken (4 Leerzeichen). Kommentare, CDATA, Deklaration bleiben; bei Fehlern SyntaxError.</summary>
    public static class XmlFormat
    {
        public static string Format(string s)
        {
            XDocument doc;
            try
            {
                var rs = new XmlReaderSettings { DtdProcessing = DtdProcessing.Parse, XmlResolver = null };
                using var r = XmlReader.Create(new StringReader(s.TrimStart('﻿')), rs);
                doc = XDocument.Load(r, LoadOptions.None);
            }
            catch (XmlException ex)
            {
                string msg = ex.Message;
                int cut = msg.LastIndexOf(" Line ", StringComparison.Ordinal);
                if (cut > 0) msg = msg.Substring(0, cut);
                throw new SyntaxError(msg, Math.Max(1, ex.LineNumber), Math.Max(1, ex.LinePosition));
            }
            var ws = new XmlWriterSettings
            {
                Indent = true, IndentChars = "    ", NewLineChars = "\n", NewLineHandling = NewLineHandling.Replace,
                OmitXmlDeclaration = true
            };
            var sw = new StringWriter();
            using (var w = XmlWriter.Create(sw, ws)) doc.Save(w);
            return doc.Declaration != null ? doc.Declaration + "\n" + sw : sw.ToString();
        }
    }

    /// <summary>
    /// CSS lesbar formatieren (4 Leerzeichen, wie Formatters.java): eine Anweisung pro Zeile, Einrückung nach { },
    /// "name: wert", Leerzeile zwischen Regeln. Kommentare und Strings bleiben unverändert; ; in Klammern
    /// (z. B. url(data:…;base64,…)) trennt nicht. Unpassende Klammern / offene Kommentare -> SyntaxError.
    /// </summary>
    public static class CssFormat
    {
        public static string Format(string s)
        {
            var out_ = new StringBuilder();
            var buf = new StringBuilder();
            int depth = 0, parens = 0;
            bool blank = false;

            void Line(string t)
            {
                if (blank && out_.Length > 0) out_.Append('\n');
                blank = false;
                if (out_.Length > 0) out_.Append('\n');
                out_.Append(new string(' ', 4 * depth)).Append(t);
            }
            void Flush(bool decl)
            {
                string t = buf.ToString().Trim();
                buf.Clear();
                if (t.Length == 0) return;
                if (decl && depth > 0) t = Decl(t);
                Line(t);
            }

            for (int i = 0; i < s.Length; i++)
            {
                char c = s[i];
                if (c == '/' && i + 1 < s.Length && s[i + 1] == '*')
                {
                    int end = s.IndexOf("*/", i + 2, StringComparison.Ordinal);
                    if (end < 0) throw Err(s, i, "Kommentar wird nicht geschlossen (*/ fehlt)");
                    string cm = s.Substring(i, end + 2 - i);
                    if (buf.ToString().Trim().Length == 0) { buf.Clear(); Line(cm); }
                    else buf.Append(cm);
                    i = end + 1;
                }
                else if (c == '"' || c == '\'')
                {
                    int j = i + 1;
                    while (j < s.Length && s[j] != c && s[j] != '\n') j += s[j] == '\\' ? 2 : 1;
                    if (j >= s.Length || s[j] != c) throw Err(s, i, "Text in Anführungszeichen wird nicht geschlossen");
                    buf.Append(s, i, j + 1 - i);
                    i = j;
                }
                else if (c == '(') { parens++; buf.Append(c); }
                else if (c == ')') { parens = Math.Max(0, parens - 1); buf.Append(c); }
                else if (c == ';' && parens == 0) { buf.Append(';'); Flush(true); }
                else if (c == '{')
                {
                    string sel = buf.ToString().Trim();
                    buf.Clear();
                    Line(sel.Length == 0 ? "{" : sel + " {");
                    depth++;
                    parens = 0;
                }
                else if (c == '}')
                {
                    if (depth == 0) throw Err(s, i, "} ohne passende {");
                    Flush(true);
                    depth--;
                    Line("}");
                    blank = depth == 0;
                    parens = 0;
                }
                else if (char.IsWhiteSpace(c))
                {
                    if (buf.Length > 0 && buf[buf.Length - 1] != ' ') buf.Append(' ');
                }
                else buf.Append(c);
            }
            if (depth > 0) throw Err(s, s.Length, "} fehlt am Ende");
            Flush(false);
            return out_.ToString();
        }

        /// <summary>"color:red" -> "color: red" (erster Doppelpunkt außerhalb von Klammern/Strings).</summary>
        private static string Decl(string t)
        {
            int p = 0;
            for (int i = 0; i < t.Length; i++)
            {
                char c = t[i];
                if (c == '"' || c == '\'' || c == '/') return t; // Strings/Kommentare: lieber unverändert lassen
                if (c == '(') p++;
                else if (c == ')') p--;
                else if (c == ':' && p == 0)
                    return t.Substring(0, i).TrimEnd() + ": " + t.Substring(i + 1).TrimStart();
            }
            return t;
        }

        private static SyntaxError Err(string s, int pos, string msg)
        {
            int line = 1, lineStart = 0;
            for (int k = 0; k < Math.Min(pos, s.Length); k++)
                if (s[k] == '\n') { line++; lineStart = k + 1; }
            return new SyntaxError(msg, line, pos - lineStart + 1);
        }
    }
}
