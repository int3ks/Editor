package org.inteks.editor;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * JSON/XML lesbar formatieren (4 Leerzeichen), wie Formatters.cs in der Windows-App.
 * JSON: eigener strenger Parser - Reihenfolge der Schlüssel, Zahlen und Escapes bleiben exakt.
 * Bei falscher Syntax SyntaxError mit Zeile/Spalte (ab 1, relativ zum übergebenen Text).
 */
final class Formatters {
    private Formatters() {
    }

    static class SyntaxError extends Exception {
        final int line, column;

        SyntaxError(String msg, int line, int column) {
            super(msg);
            this.line = line;
            this.column = column;
        }
    }

    // ---------------------------------------------------------------- JSON

    static String formatJson(String s) throws SyntaxError {
        Json p = new Json(s);
        p.ws();
        if (p.i >= s.length()) throw p.err("Kein JSON gefunden");
        p.value(0);
        p.ws();
        if (p.i < s.length()) throw p.err("Unerwartetes Zeichen nach dem Ende des JSON");
        return p.sb.toString();
    }

    private static final class Json {
        final String s;
        int i;
        final StringBuilder sb = new StringBuilder();

        Json(String s) {
            this.s = s;
            if (s.length() > 0 && s.charAt(0) == '﻿') i = 1;
        }

        char peek() {
            return i < s.length() ? s.charAt(i) : '\0';
        }

        void ws() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') break;
                i++;
            }
        }

        void indent(int depth) {
            for (int k = 0; k < depth * 4; k++) sb.append(' ');
        }

        void value(int depth) throws SyntaxError {
            ws();
            if (i >= s.length()) throw err("Unerwartetes Ende – Wert fehlt");
            char c = peek();
            if (c == '{') {
                i++;
                ws();
                if (peek() == '}') {
                    i++;
                    sb.append("{}");
                    return;
                }
                sb.append('{');
                while (true) {
                    sb.append('\n');
                    indent(depth + 1);
                    ws();
                    if (peek() != '"') throw err("Schlüssel in Anführungszeichen erwartet");
                    str();
                    ws();
                    if (peek() != ':') throw err("':' erwartet");
                    i++;
                    sb.append(": ");
                    value(depth + 1);
                    ws();
                    char n = peek();
                    if (n == ',') {
                        i++;
                        sb.append(',');
                        continue;
                    }
                    if (n == '}') {
                        i++;
                        break;
                    }
                    throw err("',' oder '}' erwartet");
                }
                sb.append('\n');
                indent(depth);
                sb.append('}');
            } else if (c == '[') {
                i++;
                ws();
                if (peek() == ']') {
                    i++;
                    sb.append("[]");
                    return;
                }
                sb.append('[');
                while (true) {
                    sb.append('\n');
                    indent(depth + 1);
                    value(depth + 1);
                    ws();
                    char n = peek();
                    if (n == ',') {
                        i++;
                        sb.append(',');
                        continue;
                    }
                    if (n == ']') {
                        i++;
                        break;
                    }
                    throw err("',' oder ']' erwartet");
                }
                sb.append('\n');
                indent(depth);
                sb.append(']');
            } else if (c == '"') {
                str();
            } else if (c == '-' || (c >= '0' && c <= '9')) {
                number();
            } else if (!literal("true") && !literal("false") && !literal("null")) {
                throw err("Unerwartetes Zeichen '" + c + "'");
            }
        }

        boolean literal(String w) {
            if (!s.startsWith(w, i)) return false;
            i += w.length();
            sb.append(w);
            return true;
        }

        void str() throws SyntaxError {
            int start = i++;
            while (true) {
                if (i >= s.length()) {
                    i = start;
                    throw err("Zeichenkette nicht abgeschlossen");
                }
                char c = s.charAt(i);
                if (c == '"') {
                    i++;
                    break;
                }
                if (c == '\\') {
                    i++;
                    char e = peek();
                    if (e != '\0' && "\"\\/bfnrt".indexOf(e) >= 0) i++;
                    else if (e == 'u') {
                        i++;
                        for (int k = 0; k < 4; k++, i++)
                            if (Character.digit(peek(), 16) < 0) throw err("Ungültige \\u-Escape-Sequenz");
                    } else throw err("Ungültige Escape-Sequenz");
                } else if (c < 0x20) {
                    throw err("Steuerzeichen/Zeilenumbruch in Zeichenkette");
                } else i++;
            }
            sb.append(s, start, i);
        }

        void number() throws SyntaxError {
            int start = i;
            if (peek() == '-') i++;
            if (peek() == '0') i++;
            else if (peek() >= '1' && peek() <= '9') digits();
            else throw err("Ungültige Zahl");
            if (peek() == '.') {
                i++;
                if (!isDigit(peek())) throw err("Ziffer nach '.' erwartet");
                digits();
            }
            if (peek() == 'e' || peek() == 'E') {
                i++;
                if (peek() == '+' || peek() == '-') i++;
                if (!isDigit(peek())) throw err("Ziffer im Exponenten erwartet");
                digits();
            }
            sb.append(s, start, i);
        }

        static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        void digits() {
            while (isDigit(peek())) i++;
        }

        SyntaxError err(String msg) {
            int line = 1, lineStart = 0;
            for (int k = 0; k < Math.min(i, s.length()); k++) {
                if (s.charAt(k) == '\n') {
                    line++;
                    lineStart = k + 1;
                }
            }
            return new SyntaxError(msg, line, i - lineStart + 1);
        }
    }

    // ---------------------------------------------------------------- XML

    /** Knoten: Element (name != null), Text (text, bereits maskiert) oder fertiger Block (Kommentar, PI, Doctype). */
    private static final class Node {
        String name, attrs, text, block;
        final List<Node> kids = new ArrayList<>();
    }

    static String formatXml(String s) throws SyntaxError {
        if (s.startsWith("﻿")) s = s.substring(1);
        String decl = null;
        String t = s.trim();
        if (t.startsWith("<?xml")) {
            int e = t.indexOf("?>");
            if (e > 0) decl = t.substring(0, e + 2);
        }
        Node root = new Node();
        ArrayDeque<Node> stack = new ArrayDeque<>();
        stack.push(root);
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(new StringReader(s));
            for (int ev = p.nextToken(); ev != XmlPullParser.END_DOCUMENT; ev = p.nextToken()) {
                Node top = stack.peek();
                switch (ev) {
                    case XmlPullParser.START_TAG: {
                        Node n = new Node();
                        n.name = p.getName();
                        StringBuilder a = new StringBuilder();
                        for (int k = 0; k < p.getAttributeCount(); k++) {
                            a.append(' ').append(p.getAttributeName(k)).append("=\"")
                                    .append(esc(p.getAttributeValue(k), true)).append('"');
                        }
                        n.attrs = a.toString();
                        top.kids.add(n);
                        stack.push(n);
                        break;
                    }
                    case XmlPullParser.END_TAG:
                        if (stack.size() > 1) stack.pop();
                        break;
                    case XmlPullParser.TEXT:
                        addText(top, esc(p.getText(), false));
                        break;
                    case XmlPullParser.ENTITY_REF:
                        addText(top, p.getText() != null ? esc(p.getText(), false) : "&" + p.getName() + ";");
                        break;
                    case XmlPullParser.CDSECT:
                        addText(top, "<![CDATA[" + p.getText() + "]]>");
                        break;
                    case XmlPullParser.COMMENT:
                        addBlock(top, "<!--" + p.getText() + "-->");
                        break;
                    case XmlPullParser.PROCESSING_INSTRUCTION: {
                        String pi = p.getText();
                        if (!(decl != null && pi != null && pi.startsWith("xml ") && top == root)) addBlock(top, "<?" + pi + "?>");
                        break;
                    }
                    case XmlPullParser.DOCDECL:
                        addBlock(top, "<!DOCTYPE" + p.getText() + ">");
                        break;
                    default:
                        break; // IGNORABLE_WHITESPACE
                }
            }
            if (stack.size() > 1) throw new SyntaxError("Element <" + stack.peek().name + "> nicht geschlossen",
                    p.getLineNumber(), p.getColumnNumber());
        } catch (XmlPullParserException e) {
            String msg = e.getMessage() == null ? "XML-Fehler" : e.getMessage();
            int cut = msg.indexOf(" (position:");
            if (cut > 0) msg = msg.substring(0, cut);
            throw new SyntaxError(msg, Math.max(1, e.getLineNumber()), Math.max(1, e.getColumnNumber()));
        } catch (java.io.IOException e) {
            throw new SyntaxError(String.valueOf(e.getMessage()), 1, 1);
        }
        boolean hasElement = false;
        for (Node k : root.kids) hasElement |= k.name != null;
        if (!hasElement) throw new SyntaxError("Kein XML-Element gefunden", 1, 1);
        StringBuilder out = new StringBuilder();
        if (decl != null) out.append(decl).append('\n');
        for (Node k : root.kids) print(out, k, 0);
        return out.toString().replaceAll("\n+$", "");
    }

    private static void addText(Node top, String text) {
        Node last = top.kids.isEmpty() ? null : top.kids.get(top.kids.size() - 1);
        if (last != null && last.text != null) last.text += text;
        else {
            Node n = new Node();
            n.text = text;
            top.kids.add(n);
        }
    }

    private static void addBlock(Node top, String block) {
        Node n = new Node();
        n.block = block;
        top.kids.add(n);
    }

    private static void print(StringBuilder out, Node n, int depth) {
        if (n.text != null) {
            String t = n.text.trim();
            if (!t.isEmpty()) line(out, depth, t);
            return;
        }
        if (n.block != null) {
            line(out, depth, n.block);
            return;
        }
        List<Node> kids = new ArrayList<>();
        for (Node k : n.kids) if (k.text == null || !k.text.trim().isEmpty()) kids.add(k);
        String open = "<" + n.name + n.attrs;
        if (kids.isEmpty()) line(out, depth, open + " />");
        else if (kids.size() == 1 && kids.get(0).text != null) {
            line(out, depth, open + ">" + kids.get(0).text + "</" + n.name + ">");
        } else {
            line(out, depth, open + ">");
            for (Node k : kids) print(out, k, depth + 1);
            line(out, depth, "</" + n.name + ">");
        }
    }

    private static void line(StringBuilder out, int depth, String s) {
        for (int k = 0; k < depth * 4; k++) out.append(' ');
        out.append(s).append('\n');
    }

    private static String esc(String s, boolean attr) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': if (attr) b.append("&quot;"); else b.append(c); break;
                case '\n': if (attr) b.append("&#xA;"); else b.append(c); break;
                case '\r': if (attr) b.append("&#xD;"); else b.append(c); break;
                case '\t': if (attr) b.append("&#x9;"); else b.append(c); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }
}
