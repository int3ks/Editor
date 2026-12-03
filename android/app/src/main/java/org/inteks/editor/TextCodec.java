package org.inteks.editor;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Text laden/speichern wie Notepad++: Kodierung (BOM, UTF-8, sonst ANSI = windows-1252) und Zeilenende
 * (CRLF/LF/CR) werden erkannt und beim Speichern wieder so geschrieben. Im Editor steht immer "\n".
 */
public class TextCodec {

    public static final String CRLF = "\r\n", LF = "\n", CR = "\r";

    public String text = "";
    public Charset charset = StandardCharsets.UTF_8;
    public boolean bom;
    public String lineEnd = CRLF; // neue Dateien wie unter Windows

    public static TextCodec decode(byte[] b) {
        TextCodec t = new TextCodec();
        int off = 0;
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            t.bom = true;
            off = 3;
        } else if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            t.charset = StandardCharsets.UTF_16LE;
            t.bom = true;
            off = 2;
        } else if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            t.charset = StandardCharsets.UTF_16BE;
            t.bom = true;
            off = 2;
        }
        String s;
        if (t.charset == StandardCharsets.UTF_8 && !t.bom) {
            try {
                s = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(b)).toString();
            } catch (CharacterCodingException e) {
                t.charset = Charset.forName("windows-1252"); // kein gültiges UTF-8 -> ANSI
                s = new String(b, t.charset);
            }
        } else {
            s = new String(b, off, b.length - off, t.charset);
        }
        int crlf = s.indexOf("\r\n"), lf = s.indexOf('\n'), cr = s.indexOf('\r');
        if (crlf >= 0 && crlf <= lf) t.lineEnd = CRLF;
        else if (lf >= 0) t.lineEnd = LF;
        else if (cr >= 0) t.lineEnd = CR;
        t.text = s.replace("\r\n", "\n").replace('\r', '\n');
        return t;
    }

    public byte[] encode(String editorText) {
        String s = LF.equals(lineEnd) ? editorText : editorText.replace("\n", lineEnd);
        byte[] body = s.getBytes(charset);
        byte[] head = !bom ? new byte[0]
                : charset == StandardCharsets.UTF_16LE ? new byte[]{(byte) 0xFF, (byte) 0xFE}
                : charset == StandardCharsets.UTF_16BE ? new byte[]{(byte) 0xFE, (byte) 0xFF}
                : new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] out = new byte[head.length + body.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(body, 0, out, head.length, body.length);
        return out;
    }

    public String lineEndLabel() {
        return CRLF.equals(lineEnd) ? "Windows (CR LF)" : LF.equals(lineEnd) ? "Unix (LF)" : "Macintosh (CR)";
    }

    public String charsetLabel() {
        if (charset == StandardCharsets.UTF_8) return bom ? "UTF-8-BOM" : "UTF-8";
        if (charset == StandardCharsets.UTF_16LE) return "UTF-16 LE BOM";
        if (charset == StandardCharsets.UTF_16BE) return "UTF-16 BE BOM";
        return "ANSI";
    }
}
