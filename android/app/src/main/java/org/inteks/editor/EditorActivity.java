package org.inteks.editor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.ArrowKeyMovementMethod;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.ContextMenu;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Einfacher Texteditor im Notepad++-Stil: Menüleiste, Tabs, Zeilennummern, Statuszeile (Länge, Zeilen, Ln/Col,
 * Sel, Zeilenende, Kodierung), Strg-Tastenkürzel wie unter Windows, Hell/Dunkel. Öffnet Textdateien aus
 * Dateimanagern ("Öffnen mit") und speichert dorthin zurück - Kodierung und Zeilenende bleiben erhalten (TextCodec).
 * Notizen: jeder neue Tab ("neu N") ist eine Datei im OneDrive-Ordner "Editor" - wird automatisch hochgeladen
 * (1,5 s nach der letzten Änderung) und alle 5 s mit OneDrive abgeglichen (Änderungen vom PC erscheinen live).
 * Gleichzeitig an zwei Stellen geändert -> die lokale Fassung wird als "… (Konflikt <Gerät>)" gesichert, nichts geht verloren.
 * Jeder Tab hat ein eigenes CodeEdit (eigener Rückgängig-Verlauf, Cursor, Scrollstand).
 */
public class EditorActivity extends Activity {

    private static final int REQ_OPEN = 1, REQ_SAVE_AS = 2, REQ_LOGIN = 3, REQ_FONT = 4;
    private static final int MENU_FILE = 100, MENU_EDIT = 101, MENU_SEARCH = 102, MENU_VIEW = 103, MENU_TOOLS = 105, MENU_COMBINED = 106;
    private static final int MENU_WEB = 110; // eigener Punkt im Rechtsklick-Menü der Maus
    private static final int MENU_LINK = 111; // „Link öffnen“ davor, nur wenn Markierung/Cursor in einem Link
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    static class Edit {
        int start;
        String before, after;
        long time;
    }

    static class Doc {
        Uri uri;
        String name;
        boolean readOnly, dirty, session, muting;
        long lastCloseRequest;
        // Notiz im OneDrive-Ordner "Editor": name = Dateiname; itemId/eTag = Stand in OneDrive (null = noch nie hochgeladen)
        boolean note;
        String itemId, eTag;
        String syncedText; // zuletzt mit OneDrive übereinstimmender Text (gegen Schein-Konflikte)
        int rev; // zählt jede Änderung - Sync übernimmt Ergebnisse nur, wenn seitdem nichts getippt wurde
        TextCodec codec = new TextCodec();
        CodeEdit edit;
        LinearLayout tab;
        TextView tabTitle;
        boolean marked; // mit Strg+Klick als zweiter Tab zum Vergleichen markiert
        // andere Dateien: Stand auf dem Gerät beim Laden/Speichern (CRC32 + Länge der Bytes; -1 = unbekannt)
        long diskCrc = -1;
        int diskLen = -1;
        boolean missing;  // Datei fehlt, schon nachgefragt
        boolean jumpHint; // nach externem Neuladen: "ans Ende"-Knopf zeigen
        String pendingExt; // andere Dateien: neuer Dateityp, Umbenennen erst beim Speichern (mit Nachfrage)
        final ArrayList<Edit> undo = new ArrayList<>(), redo = new ArrayList<>();
    }

    private SharedPreferences prefs;
    private final List<Doc> docs = new ArrayList<>();
    private Doc cur;
    private Doc saveAsDoc;
    private LinearLayout menuBar, tabBar, findBar;
    private HorizontalScrollView tabScroll;
    private TextView tabLeft, tabRight; // Pfeile: links/rechts liegen noch verborgene Tabs
    // Tab ziehen (umsortieren): lange drücken + ziehen (Finger und Maus)
    private Doc dragDoc;
    private boolean dragging, dragMoved;
    private float dragDownX, dragRawX, dragGrab, dragLeft;
    private TextView jumpEnd, jumpTop, statusEol, statusEnc, statusType;
    /** Sprungknöpfe ↑/↓ nach Finger-Scrollen für ein paar Sekunden zeigen. */
    private boolean scrollBubbles;
    private final Runnable hideBubbles = new Runnable() {
        public void run() {
            scrollBubbles = false;
            updateJumpHint();
        }
    };
    private String fontFamily = "monospace";
    private LinearLayout statusBar;
    private FrameLayout editors;
    private TextView status;
    private EditText findField;
    private boolean dark, wrap, numbers, special, emojiCodes;
    private float fontSp;
    private boolean ctrlHeld, touchCtrl; // Strg gedrückt (Tastatur bzw. beim Antippen eines Tabs)
    private LinearLayout results;
    private TextView resultsTitle;
    private android.widget.ListView resultsList;
    private String lastFindAll = "";
    private int newCounter = 1;

    // Farben (applyColors)
    private int cBg, cText, cGutter, cGutterText, cBar, cBarText, cTab, cTabActive, cStatus, cStatusText, cSel;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("editor", MODE_PRIVATE);
        dark = prefs.getBoolean("dark", true);
        wrap = prefs.getBoolean("wrap", false);
        numbers = prefs.getBoolean("numbers", true);
        special = prefs.getBoolean("special", false);
        emojiCodes = prefs.getBoolean("emojiCodes", false);
        fontSp = prefs.getFloat("font", 14f);
        fontFamily = prefs.getString("fontFamily", "monospace");
        buildUi();
        restoreState(); // letzte Tabs (auch ungespeicherte Notizen)
        handleIntent(getIntent());
        if (docs.isEmpty()) newDoc();
        Updater.checkOnStart(this);
        askAllFiles(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncHandler.post(syncTick); // sofort abgleichen, dann alle 5 s
        resolvePaths();  // mit "Alle Dateien": content-URIs auf echte Pfade umstellen
        checkExternal(); // andere Dateien: außerhalb geändert/gelöscht? -> nachfragen
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    /**
     * Auswahl-Werkzeugleiste (langes Drücken / Rechtsklick mit Maus): Android baut sie selbst -
     * Schneiden, Kopieren, Einfügen, Teilen - eigene Punkte hängt man hier dran. Wie am PC „Im Web suchen“.
     */
    @Override
    public void onActionModeStarted(ActionMode mode) {
        super.onActionModeStarted(mode);
        View focus = getCurrentFocus();
        if (!(focus instanceof TextView) || mode.getMenu() == null) return;
        final TextView tv = (TextView) focus;
        final String url = linkAt(tv);
        if (url != null) {
            MenuItem link = mode.getMenu().add(R.string.ed_open_link);
            link.setIcon(R.drawable.ic_link);
            link.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            link.setOnMenuItemClickListener(new MenuItem.OnMenuItemClickListener() {
                @Override
                public boolean onMenuItemClick(MenuItem it) {
                    openLink(url);
                    mode.finish();
                    return true;
                }
            });
        }
        MenuItem item = mode.getMenu().add(R.string.ed_web_search);
        item.setIcon(R.drawable.ic_search);
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        item.setOnMenuItemClickListener(new MenuItem.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem it) {
                webSearch(tv);
                mode.finish();
                return true;
            }
        });
    }

    /** Link, in dem Markierung oder Cursor liegt (ganze URL, auch bei Teilmarkierung) - sonst null. */
    private static String linkAt(TextView tv) {
        int a = Math.min(tv.getSelectionStart(), tv.getSelectionEnd());
        int b = Math.max(tv.getSelectionStart(), tv.getSelectionEnd());
        return Links.at(tv.getText(), a, b);
    }

    private void openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.ed_no_browser, Toast.LENGTH_LONG).show();
        }
    }

    /** Markierten Text in Google suchen: Auswahl wie beim Kopieren, Zeilenumbrüche als Leerzeichen, max. 500 Zeichen. */
    private void webSearch(TextView tv) {
        int a = Math.min(tv.getSelectionStart(), tv.getSelectionEnd());
        int b = Math.max(tv.getSelectionStart(), tv.getSelectionEnd());
        if (a < 0 || b <= a) return;
        String sel = tv.getText().subSequence(a, b).toString().replaceAll("\\s+", " ").trim();
        if (sel.length() > 500) sel = sel.substring(0, 500);
        if (sel.isEmpty()) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(sel))));
        } catch (Exception e) {
            Toast.makeText(this, R.string.ed_no_browser, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Rechtsklick-Menü der Maus: Android hat Ausschneiden/Kopieren/Alles auswählen/Teilen schon reigestellt,
     * wir hängen „Im Web suchen" daran (eigene Gruppe -> dünne Linie darüber, wie vor „Teilen").
     * Langtippen mit dem Finger läuft über die Auswahl-Werkzeugleiste (siehe onActionModeStarted); Android lässt
     * das Menü dort leer, also gar nichts anhängen - sonst erschiene das Menü statt der Leiste.
     */
    private void webSearchItem(ContextMenu menu, View v) {
        if (menu.size() == 0 || !(v instanceof TextView)) return;
        final TextView tv = (TextView) v;
        final String url = linkAt(tv);
        if (url != null) {
            MenuItem link = menu.add(3, MENU_LINK, 99, R.string.ed_open_link);
            link.setIcon(R.drawable.ic_link);
            link.setOnMenuItemClickListener(new MenuItem.OnMenuItemClickListener() {
                @Override
                public boolean onMenuItemClick(MenuItem it) {
                    openLink(url);
                    return true;
                }
            });
        }
        MenuItem item = menu.add(3, MENU_WEB, 100, R.string.ed_web_search);
        item.setIcon(R.drawable.ic_search);
        item.setEnabled(tv.getSelectionStart() != tv.getSelectionEnd());
        item.setOnMenuItemClickListener(new MenuItem.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem it) {
                webSearch(tv);
                return true;
            }
        });
    }

    // ---------------------------------------------------------------- Oberfläche

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        menuBar = new LinearLayout(this);
        menuBar.setGravity(Gravity.CENTER_VERTICAL);
        rebuildMenuBar();
        root.addView(menuBar);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        tabScroll = hs;
        hs.setHorizontalScrollBarEnabled(false);
        hs.setFillViewport(true); // Tableiste füllt die Breite -> freie Fläche rechts gehört zur Leiste
        tabBar = new LinearLayout(this);
        // schmale hellere senkrechte Linie zwischen den Tabs
        android.graphics.drawable.GradientDrawable sep = new android.graphics.drawable.GradientDrawable();
        sep.setColor(0xFF6A6A70);
        sep.setSize(dp(1), 1);
        tabBar.setDividerDrawable(sep);
        tabBar.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        tabBar.setDividerPadding(dp(8));
        // Doppelklick/Doppeltipp auf freie Fläche der Tableiste = neue Datei (wie Notepad++)
        final android.view.GestureDetector dbl = new android.view.GestureDetector(this,
                new android.view.GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(android.view.MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(android.view.MotionEvent e) {
                        newDoc();
                        return true;
                    }
                });
        tabBar.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                return dbl.onTouchEvent(e);
            }
        });
        hs.addView(tabBar, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // Zeile: [‹] Tabs [›] - die Pfeile erscheinen nur, wenn auf der Seite Tabs verborgen sind
        LinearLayout tabRow = new LinearLayout(this);
        tabLeft = tabArrow("‹", R.string.ed_tabs_left, -1);
        tabRight = tabArrow("›", R.string.ed_tabs_right, 1);
        tabRow.addView(tabLeft, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        tabRow.addView(hs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tabRow.addView(tabRight, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(tabRow);
        hs.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            public void onScrollChange(View v, int x, int y, int ox, int oy) {
                updateTabArrows();
            }
        });
        View.OnLayoutChangeListener relayout = new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                // gezogener Tab bleibt unter dem Finger, auch wenn die Nachbarn gerade umgestellt wurden
                if (dragging && dragDoc != null) dragDoc.tab.setTranslationX(dragLeft - dragDoc.tab.getLeft());
                tabScroll.post(new Runnable() {
                    public void run() {
                        updateTabArrows();
                    }
                });
            }
        };
        tabBar.addOnLayoutChangeListener(relayout);
        hs.addOnLayoutChangeListener(relayout);

        findBar = new LinearLayout(this);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setPadding(dp(8), dp(2), dp(4), dp(2));
        findField = new EditText(this);
        findField.setSingleLine(true);
        findField.setHint(R.string.ed_find_hint);
        findField.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        findField.setInputType(InputType.TYPE_CLASS_TEXT);
        findField.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int a, KeyEvent e) {
                find(true);
                return true;
            }
        });
        findBar.addView(findField, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        findBar.addView(barButton("▲", new View.OnClickListener() {
            public void onClick(View v) {
                find(false);
            }
        }));
        findBar.addView(barButton("▼", new View.OnClickListener() {
            public void onClick(View v) {
                find(true);
            }
        }));
        findBar.addView(barButton("✕", new View.OnClickListener() {
            public void onClick(View v) {
                findBar.setVisibility(View.GONE);
                if (cur != null) cur.edit.requestFocus();
            }
        }));
        findBar.setVisibility(View.GONE);
        root.addView(findBar);

        editors = new FrameLayout(this);
        root.addView(editors, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // Sprungknöpfe (wie in der Claude-App): ↓ nach dem Neuladen einer extern geänderten Datei (bleibt bis zum
        // Ende), ↑/↓ für ein paar Sekunden nach Finger-Scrollen. Rechts/unten Abstand zu den Scrollbars.
        jumpEnd = jumpBubble("↓", R.string.ed_jump_end, Gravity.BOTTOM | Gravity.END, false);
        jumpTop = jumpBubble("↑", R.string.ed_jump_top, Gravity.TOP | Gravity.END, true);

        // Alle suchen: Trefferliste unten, Antippen springt zur Stelle
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        LinearLayout rh = new LinearLayout(this);
        rh.setGravity(Gravity.CENTER_VERTICAL);
        rh.setBackgroundColor(0xFF2D2D30);
        resultsTitle = new TextView(this);
        resultsTitle.setTextSize(12);
        resultsTitle.setTextColor(0xFFE0E0E0);
        resultsTitle.setSingleLine(true);
        resultsTitle.setPadding(dp(10), dp(4), dp(10), dp(4));
        rh.addView(resultsTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView rx = barButton("✕", new View.OnClickListener() {
            public void onClick(View v) {
                closeResults();
            }
        });
        rx.setTextSize(13);
        rx.setTextColor(0xFF9A9A9A);
        rh.addView(rx);
        results.addView(rh);
        resultsList = new android.widget.ListView(this);
        resultsList.setBackgroundColor(0xFF1E1E1E);
        resultsList.setDivider(null);
        results.addView(resultsList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));
        results.setVisibility(View.GONE);
        root.addView(results);

        // Statusleiste; Dateityp, Zeilenende und Kodierung antippen = umstellen (wie Notepad++)
        statusBar = new LinearLayout(this);
        statusBar.setGravity(Gravity.CENTER_VERTICAL);
        status = statusText();
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusBar.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        statusEol = statusText();
        statusEnc = statusText();
        statusType = statusText();
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        statusType.setBackgroundResource(ripple.resourceId);
        statusType.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showTypeMenu(v);
            }
        });
        statusEol.setBackgroundResource(ripple.resourceId);
        statusEnc.setBackgroundResource(ripple.resourceId);
        statusEol.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showFormatMenu(v, true);
            }
        });
        statusEnc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showFormatMenu(v, false);
            }
        });
        statusBar.addView(statusType);
        statusBar.addView(statusEol);
        statusBar.addView(statusEnc);
        root.addView(statusBar);

        setContentView(root);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        applyColors();
    }

    private TextView statusText() {
        TextView t = new TextView(this);
        t.setTextSize(12);
        t.setSingleLine(true);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        return t;
    }

    private TextView barButton(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(16);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setOnClickListener(l);
        return t;
    }

    /** Schmales Display (Handy hochkant): weniger Platz in Menü- und Statusleiste. */
    private boolean narrow() {
        return getResources().getConfiguration().screenWidthDp < 600;
    }

    /** Menüleiste je nach Breite: breit Datei|Bearbeiten|Suchen|Ansicht|Tools,
     *  schmal Datei|Bearbeiten (inkl. Suchen + Tools)|Ansicht. OneDrive steckt immer im Datei-Menü. */
    private void rebuildMenuBar() {
        menuBar.removeAllViews();
        addMenu(R.string.ed_menu_file, MENU_FILE);
        if (narrow()) {
            addMenu(R.string.ed_menu_edit, MENU_COMBINED);
        } else {
            addMenu(R.string.ed_menu_edit, MENU_EDIT);
            addMenu(R.string.ed_menu_search, MENU_SEARCH);
        }
        addMenu(R.string.ed_menu_view, MENU_VIEW);
        if (!narrow()) addMenu(R.string.ed_menu_tools, MENU_TOOLS);
        if (cBarText != 0)
            for (int i = 0; i < menuBar.getChildCount(); i++) ((TextView) menuBar.getChildAt(i)).setTextColor(cBarText);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        rebuildMenuBar(); // Drehen/Split-Screen: Activity wird wegen configChanges nicht neu erzeugt
        updateStatus();
    }

    private void addMenu(int label, final int which) {
        final TextView t = barButton(getString(label), null);
        t.setTextSize(15);
        t.setSingleLine(true); // nie zeichenweise umbrechen und die Leiste aufblähen
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showMenu(t, which);
            }
        });
        menuBar.addView(t);
    }

    private void applyColors() {
        // Leisten (Menü, Tabs, Suche, Status) immer dunkel; "hell" betrifft nur den Textbereich
        cBar = 0xFF2D2D30; cBarText = 0xFFE0E0E0; cTab = 0xFF2D2D30; cTabActive = 0xFF5A5A61; // aktueller Tab heller als die Leiste
        cStatus = 0xFF007ACC; cStatusText = 0xFFFFFFFF;
        if (dark) {
            cBg = 0xFF1E1E1E; cText = 0xFFDCDCDC; cGutter = 0xFF252526; cGutterText = 0xFF858585; cSel = 0xFF264F78;
        } else {
            cBg = 0xFFFFFFFF; cText = 0xFF000000; cGutter = 0xFFE4E4E4; cGutterText = 0xFF808080; cSel = 0xFFC0DCF3;
        }
        getWindow().setStatusBarColor(cBar);
        getWindow().setNavigationBarColor(cStatus);
        menuBar.setBackgroundColor(cBar);
        for (int i = 0; i < menuBar.getChildCount(); i++) ((TextView) menuBar.getChildAt(i)).setTextColor(cBarText);
        ((View) tabBar.getParent()).setBackgroundColor(cBar);
        ((View) tabLeft.getParent()).setBackgroundColor(cBar);
        tabLeft.setTextColor(cBarText);
        tabRight.setTextColor(cBarText);
        findBar.setBackgroundColor(cBar);
        findField.setTextColor(cBarText);
        findField.setHintTextColor(0xFF9A9A9A);
        for (int i = 1; i < findBar.getChildCount(); i++) ((TextView) findBar.getChildAt(i)).setTextColor(cBarText);
        editors.setBackgroundColor(cBg);
        statusBar.setBackgroundColor(cStatus);
        status.setTextColor(cStatusText);
        statusEol.setTextColor(cStatusText);
        statusEnc.setTextColor(cStatusText);
        statusType.setTextColor(cStatusText);
        for (Doc d : docs) styleEdit(d.edit);
        refreshTabs();
    }

    private void styleEdit(CodeEdit e) {
        e.setTextColor(cText);
        e.setHighlightColor(cSel);
        e.setGutterColors(cGutter, cGutterText);
        e.setTypeface(typeface(fontFamily));
        e.setFontSp(fontSp);
        e.setLineNumbers(numbers);
        e.setSpecial(special, emojiCodes);
        e.setHorizontallyScrolling(!wrap);
    }

    // ---------------------------------------------------------------- Tabs / Dokumente

    private Doc addDoc(String name, TextCodec codec, Uri uri, boolean readOnly, boolean session, int index) {
        final Doc d = new Doc();
        d.name = name;
        d.codec = codec;
        d.uri = uri;
        d.readOnly = readOnly;
        d.session = session;
        d.edit = new CodeEdit(this);
        styleEdit(d.edit);
        // Rechtsklick mit der Maus: Android füllt sein Menü, wir hängen „Link öffnen“/„Im Web suchen" hinten dran.
        d.edit.setOnCreateContextMenuListener(new View.OnCreateContextMenuListener() {
            @Override
            public void onCreateContextMenu(ContextMenu menu, View v, ContextMenu.ContextMenuInfo info) {
                webSearchItem(menu, v);
            }
        });
        d.muting = true;
        d.edit.setText(codec.text);
        d.muting = false;
        if (readOnly) {
            d.edit.setKeyListener(null); // nur lesen, markieren/kopieren geht weiter
            d.edit.setTextIsSelectable(true);
            d.edit.setMovementMethod(ArrowKeyMovementMethod.getInstance());
        }
        d.edit.listener = new CodeEdit.Listener() {
            public void onCodeTap(CodeEdit e, int start, int end) {
                charCodeDialog(d, start, end);
            }

            public void onCursorChanged(CodeEdit e) {
                if (d == cur) updateStatus();
            }

            public void onFingerScroll(CodeEdit e) {
                if (d == cur) fingerScrolled();
            }

            public void onLinkClick(CodeEdit e, String url) {
                openLink(url);
            }
        };
        d.edit.addTextChangedListener(new TextWatcher() {
            private String before;

            public void beforeTextChanged(CharSequence s, int st, int count, int after) {
                if (!d.muting) before = s.subSequence(st, st + count).toString();
            }

            public void onTextChanged(CharSequence s, int st, int beforeCount, int count) {
                if (d.muting || before == null) return;
                record(d, st, before, s.subSequence(st, st + count).toString());
                before = null;
            }

            public void afterTextChanged(Editable s) {
                if (d == cur) updateStatus();
            }
        });
        d.edit.setVisibility(View.GONE);
        d.edit.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            public void onScrollChange(View v, int x, int y, int ox, int oy) {
                if (d == cur && (d.jumpHint || scrollBubbles)) updateJumpHint();
            }
        });
        editors.addView(d.edit, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        d.tab = new LinearLayout(this);
        d.tab.setGravity(Gravity.CENTER_VERTICAL);
        d.tabTitle = new TextView(this);
        d.tabTitle.setTextSize(14);
        d.tabTitle.setSingleLine(true);
        d.tabTitle.setPadding(dp(12), dp(7), dp(4), dp(7));
        d.tabTitle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((ctrlHeld || touchCtrl) && d != cur) {
                    d.marked = !d.marked;
                    refreshTabs();
                } else select(d);
            }
        });
        d.tabTitle.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (dragging) return true;
                if (dragDoc == d) {
                    startTabDrag(d, v); // Tab anheben; loslassen ohne Ziehen -> Tab-Menü
                    return true;
                }
                tabMenu(d);
                return true;
            }
        });
        d.tabTitle.setOnContextClickListener(new View.OnContextClickListener() {
            public boolean onContextClick(View v) {
                tabMenu(d); // rechte Maustaste
                return true;
            }
        });
        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextSize(13);
        close.setPadding(dp(6), dp(7), dp(10), dp(7));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeDoc(d);
            }
        });
        // mittlere Maustaste auf dem Tab = schließen (wie Notepad++/Browser)
        View.OnTouchListener middle = new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    touchCtrl = (e.getMetaState() & KeyEvent.META_CTRL_ON) != 0;
                }
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                        && (e.getButtonState() & android.view.MotionEvent.BUTTON_TERTIARY) != 0) {
                    middleClose(d);
                    return true;
                }
                return false;
            }
        };
        View.OnGenericMotionListener middleBtn = new View.OnGenericMotionListener() {
            public boolean onGenericMotion(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_BUTTON_PRESS
                        && e.getActionButton() == android.view.MotionEvent.BUTTON_TERTIARY) {
                    middleClose(d);
                    return true;
                }
                return false;
            }
        };
        for (View v : new View[]{d.tab, d.tabTitle, close}) {
            v.setOnTouchListener(middle);
            v.setOnGenericMotionListener(middleBtn);
        }
        final View.OnTouchListener middleTouch = middle;
        d.tabTitle.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                return middleTouch.onTouch(v, e) || tabDrag(d, v, e);
            }
        });
        d.tab.addView(d.tabTitle);
        d.tab.addView(close);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        int pos = index < 0 || index > docs.size() ? docs.size() : index;
        docs.add(pos, d);
        tabBar.addView(d.tab, pos, lp);
        return d;
    }

    private void select(Doc d) {
        if (cur != null && cur != d) cur.edit.setVisibility(View.GONE);
        cur = d;
        scheduleSave();
        d.edit.setVisibility(View.VISIBLE);
        d.edit.requestFocus();
        refreshTabs();
        updateStatus();
        updateJumpHint();
        final View tab = d.tab;
        tab.post(new Runnable() {
            public void run() {
                HorizontalScrollView hs = (HorizontalScrollView) tabBar.getParent();
                if (tab.getLeft() < hs.getScrollX() || tab.getRight() > hs.getScrollX() + hs.getWidth()) {
                    hs.smoothScrollTo(Math.max(0, tab.getLeft() - hs.getWidth() / 3), 0);
                }
            }
        });
    }

    private void refreshTabs() {
        for (Doc d : docs) {
            if (d == cur) d.marked = false;
            d.edit.setFileName(effectiveName(d)); // Kommentare grau nach Endung (auch nach Umbenennen / Typwechsel)
            d.tabTitle.setText((d.dirty ? "*" : "") + (d.readOnly ? "🔒 " : "") + title(d));
            d.tab.setBackgroundColor(d == cur ? cTabActive : d.marked ? 0xFF3A4A5E : cTab);
            d.tabTitle.setTextColor(d == cur ? 0xFFFFFFFF : 0xFFB0B0B0);
            ((TextView) d.tab.getChildAt(1)).setTextColor(0xFF9A9A9A);
        }
    }

    private TextView tabArrow(String glyph, int tip, final int dir) {
        TextView b = new TextView(this);
        b.setText(glyph);
        b.setTextSize(22);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), 0, dp(10), dp(2));
        b.setBackgroundColor(0xFF3A3A3E);
        b.setTooltipText(getString(tip));
        b.setContentDescription(getString(tip));
        b.setVisibility(View.GONE);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                scrollTabs(dir);
            }
        });
        return b;
    }

    private void updateTabArrows() {
        if (tabLeft == null) return;
        int x = tabScroll.getScrollX();
        showIf(tabLeft, x > 0);
        showIf(tabRight, x + tabScroll.getWidth() < tabBar.getWidth() - 1);
    }

    private static void showIf(View v, boolean show) {
        int want = show ? View.VISIBLE : View.GONE;
        if (v.getVisibility() != want) v.setVisibility(want);
    }

    /** Pfeil: der erste (teilweise) verborgene Tab und zwei weitere werden sichtbar. */
    private void scrollTabs(int dir) {
        int n = tabBar.getChildCount(), x = tabScroll.getScrollX(), w = tabScroll.getWidth();
        if (n == 0) return;
        if (dir > 0) {
            int i = 0;
            while (i < n && tabBar.getChildAt(i).getRight() <= x + w) i++;
            tabScroll.smoothScrollTo(tabBar.getChildAt(Math.min(n - 1, i + 2)).getRight() - w, 0);
        } else {
            int i = n - 1;
            while (i >= 0 && tabBar.getChildAt(i).getLeft() >= x) i--;
            tabScroll.smoothScrollTo(tabBar.getChildAt(Math.max(0, i - 2)).getLeft(), 0);
        }
    }

    /** Tabs umsortieren: lange drücken, dann ziehen (Finger und Maus). Ohne Langdruck scrollt die Leiste. */
    private boolean tabDrag(Doc d, View v, MotionEvent e) {
        float x = e.getRawX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // rechte/mittlere Maustaste zieht nicht (Tab-Menü bzw. schließen)
                dragDoc = (e.getButtonState() & (MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_TERTIARY)) != 0
                        ? null : d;
                dragging = false;
                dragMoved = false;
                dragDownX = dragRawX = x;
                return false;
            case MotionEvent.ACTION_MOVE:
                if (dragDoc != d) return false;
                boolean beyond = Math.abs(x - dragDownX) >= android.view.ViewConfiguration.get(this).getScaledTouchSlop();
                if (!dragging) return false; // noch nicht angehoben -> Leiste scrollen
                if (beyond) dragMoved = true;
                dragRawX = x;
                if (dragMoved) moveTabDrag(d);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragDoc != d) return false;
                dragDoc = null;
                if (!dragging) return false;
                boolean menu = e.getActionMasked() == MotionEvent.ACTION_UP && !dragMoved;
                endTabDrag(d);
                v.setPressed(false);
                if (menu) tabMenu(d);
                return true;
        }
        return false;
    }

    private void startTabDrag(final Doc d, View v) {
        dragging = true;
        dragDoc = d;
        v.getParent().requestDisallowInterceptTouchEvent(true); // Leiste soll jetzt nicht scrollen
        int[] loc = new int[2];
        d.tab.getLocationOnScreen(loc);
        dragGrab = dragDownX - loc[0];
        int[] bl = new int[2];
        tabBar.getLocationOnScreen(bl);
        dragLeft = loc[0] - bl[0];
        d.tab.setTranslationZ(dp(6));
        d.tab.setAlpha(0.85f);
        // am Rand der Leiste weiterscrollen, solange der Tab dort gehalten wird
        tabScroll.postDelayed(new Runnable() {
            public void run() {
                if (!dragging || dragDoc != d) return;
                int[] hl = new int[2];
                tabScroll.getLocationOnScreen(hl);
                float vx = dragRawX - hl[0];
                int step = vx < dp(36) ? -dp(14) : vx > tabScroll.getWidth() - dp(36) ? dp(14) : 0;
                if (step != 0 && dragMoved) {
                    tabScroll.scrollBy(step, 0);
                    moveTabDrag(d);
                }
                tabScroll.postDelayed(this, 30);
            }
        }, 30);
    }

    private void moveTabDrag(Doc d) {
        int[] bl = new int[2];
        tabBar.getLocationOnScreen(bl);
        float left = Math.max(0, Math.min(tabBar.getWidth() - d.tab.getWidth(), dragRawX - bl[0] - dragGrab));
        float center = left + d.tab.getWidth() / 2f;
        int i = docs.indexOf(d);
        // Nachbarn tauschen, sobald die Mitte des gezogenen Tabs über ihre Mitte kommt
        while (i + 1 < docs.size() && center > mid(docs.get(i + 1).tab)) swapTabs(i, ++i);
        while (i > 0 && center < mid(docs.get(i - 1).tab)) swapTabs(--i, i + 1);
        dragLeft = left;
        d.tab.setTranslationX(left - d.tab.getLeft());
    }

    private static float mid(View v) {
        return v.getLeft() + v.getWidth() / 2f;
    }

    /** Tabs a und a+1 tauschen. Bewegt wird immer der Nachbar - den gezogenen Tab herauszunehmen würde das Ziehen abbrechen. */
    private void swapTabs(int a, int b) {
        Doc da = docs.get(a), db = docs.get(b);
        docs.set(a, db);
        docs.set(b, da);
        if (da == dragDoc) {
            tabBar.removeView(db.tab);
            tabBar.addView(db.tab, a);
        } else {
            tabBar.removeView(da.tab);
            tabBar.addView(da.tab, b);
        }
    }

    private void endTabDrag(Doc d) {
        dragging = false;
        d.tab.setTranslationX(0);
        d.tab.setTranslationZ(0);
        d.tab.setAlpha(1f);
        if (dragMoved) scheduleSave(); // neue Reihenfolge merken
    }

    /** Neuer Tab = neue Notiz "neu N.txt" im OneDrive-Ordner (Nummer höher als alle vorhandenen). */
    private void newDoc() {
        for (Doc d : docs) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\D*?(\\d+)\\.txt$").matcher(d.name);
            if (d.note && m.find()) {
                try {
                    newCounter = Math.max(newCounter, Integer.parseInt(m.group(1)) + 1);
                } catch (NumberFormatException ignore) {
                }
            }
        }
        Doc d = addDoc(getString(R.string.ed_new_name, newCounter++) + ".txt", new TextCodec(), null, false, false, -1);
        d.note = true;
        select(d);
    }

    /** Anzeigename: Notizen ohne ".txt". */
    private static String title(Doc d) {
        return d.note && d.name.toLowerCase(Locale.ROOT).endsWith(".txt") ? d.name.substring(0, d.name.length() - 4) : d.name;
    }

    private void closeDoc(final Doc d) {
        if (d.note) {
            if (d.itemId == null && d.edit.length() == 0) { // leer und nie hochgeladen
                removeDoc(d);
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(title(d))
                    .setMessage(R.string.ed_note_delete)
                    .setPositiveButton(R.string.ed_note_delete_yes, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface di, int w) {
                            if (d.itemId != null) pendingDeletes.add(d.itemId + "|" + (d.eTag == null ? "" : d.eTag));
                            removeDoc(d);
                            requestSync();
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        if (d.dirty && !d.readOnly) {
            new AlertDialog.Builder(this)
                    .setTitle(d.name)
                    .setMessage(R.string.ed_save_changes)
                    .setPositiveButton(R.string.ed_save, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface di, int w) {
                            save(d);
                        }
                    })
                    .setNeutralButton(R.string.ed_discard, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface di, int w) {
                            removeDoc(d);
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            removeDoc(d);
        }
    }

    /** Mittlere Maustaste kann als Touch- und als Button-Ereignis ankommen -> nur einmal schließen. */
    private void middleClose(Doc d) {
        long now = System.currentTimeMillis();
        if (now - d.lastCloseRequest < 500) return;
        d.lastCloseRequest = now;
        closeDoc(d);
    }

    private void removeDoc(Doc d) {
        scheduleSave();
        int i = docs.indexOf(d);
        docs.remove(d);
        tabBar.removeView(d.tab);
        editors.removeView(d.edit);
        if (cur == d) {
            cur = null;
            if (docs.isEmpty()) newDoc();
            else select(docs.get(Math.max(0, Math.min(i, docs.size() - 1))));
        }
    }

    private void markDirty(Doc d, boolean dirty) {
        if (d.dirty == dirty) return;
        d.dirty = dirty;
        refreshTabs();
        scheduleSave();
    }

    @Override
    public void onBackPressed() {
        // Zurück: unveränderte Datei vom Gerät schließen (Notizen und geänderte Dateien bleiben offen),
        // dann zurück zur vorherigen App - der Editor selbst bleibt im Hintergrund mit allen Tabs.
        if (cur != null && !cur.note && cur.uri != null && (!cur.dirty || cur.readOnly)) removeDoc(cur);
        moveTaskToBack(true);
    }

    /** Menü Datei -> Beenden: bei ungespeicherten Änderungen nachfragen, dann App schließen. */
    private void exitApp() {
        for (Doc d : docs) {
            if (d.dirty && !d.readOnly) {
                new AlertDialog.Builder(this)
                        .setMessage(R.string.ed_unsaved_exit)
                        .setPositiveButton(R.string.ed_discard, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface di, int w) {
                                finish();
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return;
            }
        }
        finish();
    }

    // ---------------------------------------------------------------- Tabs merken (auch nach "Beenden erzwingen")

    private final android.os.Handler saveHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean restoring;
    private final Runnable saveRunnable = new Runnable() {
        public void run() {
            saveStateNow();
        }
    };

    private java.io.File stateFile() {
        return new java.io.File(getFilesDir(), "editor_state.json");
    }

    /** Zustand 0,8 s nach der letzten Änderung sichern (beim Tippen also laufend). */
    private void scheduleSave() {
        if (restoring) return;
        saveHandler.removeCallbacks(saveRunnable);
        saveHandler.postDelayed(saveRunnable, 800);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ctrlHeld = false;
        saveHandler.removeCallbacks(saveRunnable);
        saveStateNow();
    }

    /**
     * Alle Tabs mit Text (auch ungespeicherte neue Tabs und die zwischengespeicherte Notepad++-Session) als JSON in
     * die App-Dateien. Inhalt wird im UI-Thread eingesammelt, geschrieben im Hintergrund (erst .tmp, dann umbenennen).
     */
    private void saveStateNow() {
        if (restoring) return;
        final String json;
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Doc d : docs) {
                JSONObject o = new JSONObject();
                o.put("name", d.name);
                if (d.uri != null) o.put("uri", d.uri.toString());
                o.put("dirty", d.dirty);
                o.put("readOnly", d.readOnly);
                o.put("session", d.session);
                o.put("text", d.edit.getText().toString());
                o.put("charset", d.codec.charset.name());
                o.put("bom", d.codec.bom);
                o.put("lineEnd", d.codec.lineEnd);
                o.put("sel", d.edit.getSelectionEnd());
                o.put("note", d.note);
                if (d.itemId != null) o.put("itemId", d.itemId);
                if (d.eTag != null) o.put("eTag", d.eTag);
                if (d.syncedText != null) o.put("syncedText", d.syncedText);
                if (d.diskLen >= 0) {
                    o.put("diskCrc", d.diskCrc);
                    o.put("diskLen", d.diskLen);
                }
                arr.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("docs", arr);
            root.put("active", docs.indexOf(cur));
            root.put("newCounter", newCounter);
            root.put("pendingDeletes", new org.json.JSONArray(pendingDeletes));
            json = root.toString();
        } catch (Exception e) {
            return;
        }
        final java.io.File file = stateFile();
        new Thread(new Runnable() {
            public void run() {
                synchronized (EditorActivity.class) {
                    java.io.File tmp = new java.io.File(file.getPath() + ".tmp");
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                        out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out.getFD().sync();
                    } catch (Exception e) {
                        return;
                    }
                    if (!tmp.renameTo(file)) tmp.delete();
                }
            }
        }).start();
    }

    private void restoreState() {
        java.io.File f = stateFile();
        if (!f.exists()) return;
        restoring = true;
        try {
            byte[] b;
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                b = OneDrive.readAll(in);
            }
            JSONObject root = new JSONObject(new String(b, java.nio.charset.StandardCharsets.UTF_8));
            newCounter = Math.max(newCounter, root.optInt("newCounter", 1));
            org.json.JSONArray arr = root.optJSONArray("docs");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                TextCodec c = new TextCodec();
                c.text = o.optString("text", "");
                try {
                    c.charset = java.nio.charset.Charset.forName(o.optString("charset", "UTF-8"));
                } catch (Exception ignore) {
                }
                c.bom = o.optBoolean("bom", false);
                c.lineEnd = o.optString("lineEnd", TextCodec.CRLF);
                String u = o.optString("uri", null);
                Uri uri = u != null ? Uri.parse(u) : null;
                Doc d = addDoc(o.optString("name", "?"), c, uri, o.optBoolean("readOnly"), o.optBoolean("session"), -1);
                d.dirty = o.optBoolean("dirty");
                d.note = o.optBoolean("note");
                d.itemId = o.optString("itemId", null);
                d.eTag = o.optString("eTag", null);
                d.syncedText = o.optString("syncedText", null);
                int sel = Math.min(o.optInt("sel", 0), d.edit.length());
                d.edit.setSelection(Math.max(0, sel));
                d.diskCrc = o.optLong("diskCrc", -1);
                d.diskLen = o.optInt("diskLen", -1);
                // Abgleich mit der Datei macht checkExternal() in onResume (fragt nach)
            }
            org.json.JSONArray pd = root.optJSONArray("pendingDeletes");
            for (int i = 0; pd != null && i < pd.length(); i++) pendingDeletes.add(pd.getString(i));
            int active = root.optInt("active", 0);
            if (!docs.isEmpty()) select(docs.get(Math.max(0, Math.min(active, docs.size() - 1))));
        } catch (Exception ignore) {
            // kaputte Datei: mit leerem Editor weitermachen
        } finally {
            restoring = false;
        }
        refreshTabs();
    }

    // ---------------------------------------------------------------- Außerhalb geänderte Dateien

    private static long crc(byte[] b) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(b, 0, b.length);
        return c.getValue();
    }

    private static class ExtChange {
        Doc d;
        boolean missing;
        TextCodec disk;  // null = unverändert
        long crc, oldCrc;
        int len, oldLen;
    }

    private boolean extChecking;
    private final java.util.ArrayDeque<ExtChange> extQueue = new java.util.ArrayDeque<>();

    /** Andere Dateien (keine Notizen): beim Zurückkehren in die App prüfen, ob sie außerhalb geändert oder gelöscht
     *  wurden, und immer nachfragen. Verglichen wird der Inhalt (CRC32 + Länge), weil Änderungszeit und Größe nicht
     *  jeder Speicher-Anbieter zuverlässig liefert. Pro Stand der Datei wird nur einmal gefragt. */
    private void checkExternal() {
        if (extChecking || !extQueue.isEmpty()) return; // Prüfung läuft noch oder Dialoge sind offen
        final List<ExtChange> list = new ArrayList<>();
        for (Doc d : docs) {
            if (d.note || d.uri == null) continue;
            ExtChange x = new ExtChange();
            x.d = d;
            x.oldCrc = d.diskCrc;
            x.oldLen = d.diskLen;
            list.add(x);
        }
        if (list.isEmpty()) return;
        extChecking = true;
        new Thread(new Runnable() {
            public void run() {
                final List<ExtChange> found = new ArrayList<>();
                for (ExtChange x : list) {
                    try (InputStream in = getContentResolver().openInputStream(x.d.uri)) {
                        if (in == null) continue;
                        byte[] b = OneDrive.readAll(in);
                        if (b.length > MAX_BYTES) continue;
                        x.crc = crc(b);
                        x.len = b.length;
                        if (x.crc != x.oldCrc || x.len != x.oldLen) x.disk = TextCodec.decode(b);
                        found.add(x);
                    } catch (java.io.FileNotFoundException e) {
                        // Nur als "gelöscht" werten, wenn wir überhaupt Zugriff haben: nach Update/Neustart ist die
                        // vorübergehende Freigabe ("Öffnen mit" aus einem Dateimanager) weg -> "No content provider".
                        if (reallyMissing(x.d.uri, e)) {
                            x.missing = true;
                            found.add(x);
                        }
                    } catch (Exception e) {
                        // z. B. Leserecht nach Neustart weg (SecurityException): nicht als "gelöscht" werten
                    }
                }
                runOnUiThread(new Runnable() {
                    public void run() {
                        extChecking = false;
                        for (ExtChange x : found) {
                            Doc d = x.d;
                            if (!docs.contains(d) || d.diskCrc != x.oldCrc || d.diskLen != x.oldLen) continue; // inzwischen gespeichert
                            if (x.missing) {
                                if (!d.missing) {
                                    d.missing = true;
                                    extQueue.add(x);
                                }
                                continue;
                            }
                            d.missing = false;
                            if (x.disk == null) continue; // unverändert
                            if (x.oldLen < 0 && (d.dirty || x.disk.text.equals(d.edit.getText().toString()))) {
                                d.diskCrc = x.crc; // Stand war unbekannt (ältere Version) - nur merken
                                d.diskLen = x.len;
                                continue;
                            }
                            extQueue.add(x);
                        }
                        showNextExt();
                    }
                });
            }
        }).start();
    }

    // ---------------------------------------------------------------- Zugriff auf alle Dateien

    private boolean hasAllFiles() {
        if (Build.VERSION.SDK_INT >= 30) return android.os.Environment.isExternalStorageManager();
        return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Einmal beim Start (oder über das Datei-Menü) um "Zugriff auf alle Dateien" bitten. */
    private void askAllFiles(boolean force) {
        if (hasAllFiles() || (!force && prefs.getBoolean("allFilesAsked", false))) return;
        prefs.edit().putBoolean("allFilesAsked", true).apply();
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_all_files)
                .setMessage(R.string.ed_all_files_why)
                .setPositiveButton(R.string.ed_all_files_grant, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        try {
                            if (Build.VERSION.SDK_INT >= 30) {
                                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } else {
                                requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,
                                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 7);
                            }
                        } catch (Exception e) {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Alle offenen Dateien (keine Notizen) auf echte Pfade umstellen, sobald "Alle Dateien" erlaubt ist. */
    private void resolvePaths() {
        if (!hasAllFiles()) return;
        boolean changed = false;
        for (Doc d : docs) {
            if (d.note || d.uri == null) continue;
            Uri f = toFileUri(d.uri);
            if (!f.equals(d.uri)) {
                d.uri = f;
                changed = true;
            }
        }
        if (changed) scheduleSave();
    }

    /** content-URI -> file://-URI, wenn sich der echte Pfad ermitteln lässt, die Datei existiert und wir
     *  "Alle Dateien" haben. Sonst bleibt die URI, wie sie ist. */
    private Uri toFileUri(Uri u) {
        if (u == null || !"content".equals(u.getScheme()) || !hasAllFiles()) return u;
        java.io.File f = pathOf(u);
        return f != null && f.isFile() && f.canRead() ? Uri.fromFile(f) : u;
    }

    private java.io.File pathOf(Uri u) {
        try {
            String auth = u.getAuthority();
            if (android.provider.DocumentsContract.isDocumentUri(this, u) || u.getPath() != null && u.getPath().startsWith("/document/")) {
                String id = android.provider.DocumentsContract.getDocumentId(u);
                if ("com.android.externalstorage.documents".equals(auth)) { // "primary:Download/x.txt", "1234-ABCD:x.txt"
                    int c = id.indexOf(':');
                    if (c < 0) return null;
                    String vol = id.substring(0, c), rest = id.substring(c + 1);
                    return new java.io.File("primary".equalsIgnoreCase(vol)
                            ? android.os.Environment.getExternalStorageDirectory() : new java.io.File("/storage/" + vol), rest);
                }
                if (id.startsWith("raw:")) return new java.io.File(id.substring(4)); // Downloads-Anbieter
            }
            // Dateimanager wie Solid Explorer: content://pl.solidexplorer2.files/storage/emulated/0/...
            String p = u.getPath();
            if (p == null) return null;
            for (String root : new String[]{"/storage/", "/sdcard/"}) {
                int i = p.indexOf(root);
                if (i >= 0) return new java.io.File(p.substring(i));
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    /** FileNotFoundException heißt nicht immer "gelöscht" - ohne Leserecht wissen wir es schlicht nicht. */
    private boolean reallyMissing(Uri uri, Exception e) {
        if ("file".equals(uri.getScheme())) return uri.getPath() != null && !new java.io.File(uri.getPath()).exists();
        if (String.valueOf(e.getMessage()).startsWith("No content provider")) return false;
        return checkCallingOrSelfUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void showNextExt() {
        final ExtChange x = extQueue.poll();
        if (x == null) return;
        final Doc d = x.d;
        if (!docs.contains(d)) {
            showNextExt();
            return;
        }
        select(d);
        final boolean[] stop = {false};
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(d.name).setCancelable(false);
        if (x.missing) {
            b.setMessage(getString(R.string.ed_ext_missing, d.name))
                    .setPositiveButton(R.string.ed_keep, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface di, int w) {
                            if (!d.readOnly) markDirty(d, true); // Text bleibt, Speichern legt die Datei neu an
                        }
                    })
                    .setNegativeButton(R.string.ed_close_tab, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface di, int w) {
                            removeDoc(d);
                        }
                    });
        } else {
            d.diskCrc = x.crc; // diesen Stand nicht noch einmal fragen
            d.diskLen = x.len;
            scheduleSave();
            if (!d.dirty) {
                b.setMessage(getString(R.string.ed_ext_changed, d.name))
                        .setPositiveButton(R.string.ed_reload, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface di, int w) {
                                reloadExternal(d, x.disk);
                            }
                        })
                        .setNegativeButton(R.string.ed_dont_reload, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface di, int w) {
                                if (!d.readOnly) markDirty(d, true); // Tab weicht jetzt von der Datei ab
                            }
                        });
            } else {
                b.setMessage(getString(R.string.ed_ext_changed_dirty, d.name))
                        .setPositiveButton(R.string.ed_keep, null)
                        .setNegativeButton(R.string.ed_reload, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface di, int w) {
                                reloadExternal(d, x.disk);
                            }
                        })
                        .setNeutralButton(R.string.ed_compare_short, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface di, int w) {
                                d.diskCrc = x.oldCrc; // nach dem Vergleichen (zurück in der App) erneut fragen
                                d.diskLen = x.oldLen;
                                stop[0] = true;
                                extQueue.clear(); // Rest beim Zurückkehren
                                CompareActivity.leftName = getString(R.string.ed_side_editor, title(d));
                                CompareActivity.leftText = d.edit.getText().toString();
                                CompareActivity.rightName = getString(R.string.ed_side_file, title(d));
                                CompareActivity.rightText = x.disk.text;
                                CompareActivity.dark = dark;
                                CompareActivity.fontSp = fontSp;
                                startActivity(new Intent(EditorActivity.this, CompareActivity.class));
                            }
                        });
            }
        }
        b.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface di) {
                if (!stop[0]) showNextExt();
            }
        });
        b.show();
    }

    private void reloadExternal(final Doc d, TextCodec c) {
        if (!docs.contains(d)) return;
        d.codec = c;
        d.muting = true;
        int sel = Math.min(d.edit.getSelectionEnd(), c.text.length());
        d.edit.setText(c.text);
        d.edit.setSelection(Math.max(0, sel));
        d.muting = false;
        d.undo.clear();
        d.redo.clear();
        markDirty(d, false);
        d.jumpHint = true;
        if (d == cur) updateStatus();
        updateJumpHint(false);
        // erst nach dem Layout weiß der Editor, ob er schon am Ende steht
        final View v = d.edit;
        v.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            public void onGlobalLayout() {
                v.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                updateJumpHint();
            }
        });
        scheduleSave();
    }

    private TextView jumpBubble(String arrow, int desc, int gravity, final boolean top) {
        TextView b = new TextView(this);
        b.setText(arrow);
        b.setTextSize(18);
        b.setTextColor(0xFFFFFFFF);
        b.setGravity(Gravity.CENTER);
        b.setContentDescription(getString(desc));
        b.setTooltipText(getString(desc));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(0xCC3F3F46);
        b.setBackground(bg);
        b.setElevation(dp(4)); // über den später hinzugefügten Editoren
        b.setVisibility(View.GONE);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (cur == null) return;
                if (!top) cur.jumpHint = false;
                cur.edit.setSelection(top ? 0 : cur.edit.length()); // Cursor an Anfang/Ende, EditText scrollt mit
                cur.edit.requestFocus();
                updateJumpHint();
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(40), dp(40), gravity);
        lp.setMargins(0, top ? dp(12) : 0, dp(24), top ? 0 : dp(24));
        editors.addView(b, lp);
        return b;
    }

    /** Finger-Scrollen: ↑/↓ zeigen und nach 2,5 s ohne Scrollen wieder ausblenden. */
    private void fingerScrolled() {
        editors.removeCallbacks(hideBubbles);
        editors.postDelayed(hideBubbles, 2500);
        if (!scrollBubbles) {
            scrollBubbles = true;
            updateJumpHint();
        }
    }

    private void updateJumpHint() {
        updateJumpHint(true);
    }

    private void updateJumpHint(boolean clearAtEnd) {
        if (jumpEnd == null) return;
        boolean laidOut = cur != null && cur.edit.getLayout() != null;
        if (clearAtEnd && laidOut && cur.jumpHint && !cur.edit.canScrollVertically(1))
            cur.jumpHint = false; // Ende erreicht (oder Text passt ganz auf den Bildschirm)
        boolean bubbles = scrollBubbles && laidOut;
        showBubble(jumpEnd, cur != null && (cur.jumpHint || (bubbles && cur.edit.canScrollVertically(1))));
        showBubble(jumpTop, bubbles && cur.edit.canScrollVertically(-1));
    }

    private void showBubble(final View b, boolean on) {
        if (on) {
            b.animate().cancel();
            b.setAlpha(1f);
            b.setVisibility(View.VISIBLE);
        } else if (b.getVisibility() == View.VISIBLE && b.getAlpha() == 1f) {
            b.animate().alpha(0f).setDuration(250).withEndAction(new Runnable() {
                public void run() {
                    b.setVisibility(View.GONE);
                }
            });
        }
    }

    // ---------------------------------------------------------------- Rückgängig / Wiederholen

    private void record(Doc d, int start, String before, String after) {
        if (before.equals(after)) return;
        long now = System.currentTimeMillis();
        d.redo.clear();
        Edit last = d.undo.isEmpty() ? null : d.undo.get(d.undo.size() - 1);
        boolean recent = last != null && now - last.time < 1500 && after.indexOf('\n') < 0;
        if (recent && before.isEmpty() && last.before.isEmpty() && start == last.start + last.after.length()) {
            last.after += after; // weitertippen
        } else if (recent && start == last.start && before.equals(last.after)) {
            last.after = after; // Tastatur ersetzt das gerade getippte Wort (Vorschlag/Korrektur)
        } else if (recent && after.isEmpty() && last.after.isEmpty() && start + before.length() == last.start) {
            last.start = start; // weiter löschen (Rücktaste)
            last.before = before + last.before;
        } else {
            Edit e = new Edit();
            e.start = start;
            e.before = before;
            e.after = after;
            d.undo.add(e);
            if (d.undo.size() > 1000) d.undo.remove(0);
            last = e;
        }
        last.time = now;
        d.rev++;
        markDirty(d, true);
        scheduleSave();
        if (d.note) requestUpload();
    }

    private void undo(Doc d, boolean redo) {
        List<Edit> from = redo ? d.redo : d.undo, to = redo ? d.undo : d.redo;
        if (d.readOnly || from.isEmpty()) return;
        Edit e = from.remove(from.size() - 1);
        String remove = redo ? e.before : e.after, insert = redo ? e.after : e.before;
        d.muting = true;
        try {
            d.edit.getText().replace(e.start, Math.min(d.edit.length(), e.start + remove.length()), insert);
            d.edit.setSelection(Math.min(d.edit.length(), e.start + insert.length()));
        } finally {
            d.muting = false;
        }
        e.time = 0; // nicht mit der nächsten Eingabe zusammenfassen
        to.add(e);
        d.rev++;
        markDirty(d, true);
        scheduleSave();
        if (d.note) requestUpload();
    }

    // ---------------------------------------------------------------- Öffnen / Speichern

    private void handleIntent(Intent i) {
        if (i == null || i.getData() == null) return;
        if (!Intent.ACTION_VIEW.equals(i.getAction()) && !Intent.ACTION_EDIT.equals(i.getAction())) return;
        openUri(i.getData());
    }

    private void openUri(Uri original) {
        final Uri uri = toFileUri(original);
        for (Doc d : docs) {
            if (uri.equals(d.uri)) {
                select(d);
                return;
            }
        }
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                TextCodec codec = null;
                long crc0 = -1;
                int len0 = -1;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    byte[] b = OneDrive.readAll(in);
                    if (b.length > MAX_BYTES) err = getString(R.string.ed_too_large);
                    else {
                        codec = TextCodec.decode(b);
                        crc0 = crc(b);
                        len0 = b.length;
                    }
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String error = err;
                final TextCodec c = codec;
                final long crc = crc0;
                final int len = len0;
                final String name = displayName(uri);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (error != null) {
                            Toast.makeText(EditorActivity.this, getString(R.string.ed_open_failed, error),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        dropUntouchedNew();
                        Doc d = addDoc(name, c, uri, false, false, -1);
                        d.diskCrc = crc;
                        d.diskLen = len;
                        select(d);
                    }
                });
            }
        }).start();
    }

    /** Leeren, unveränderten "neu 1"-Tab vom Start entfernen, wenn etwas Richtiges geöffnet wird. */
    private void dropUntouchedNew() {
        for (Doc d : new ArrayList<>(docs)) {
            if (d.uri == null && !d.session && !d.dirty && d.itemId == null && d.edit.length() == 0) {
                docs.remove(d);
                tabBar.removeView(d.tab);
                editors.removeView(d.edit);
                if (cur == d) cur = null;
            }
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignore) {
        }
        String s = uri.getLastPathSegment();
        if (s == null) return "?";
        int i = s.lastIndexOf('/');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    private void save(final Doc d) {
        if (d.note) { // Notizen speichern sich selbst (OneDrive) - Strg+S lädt nur sofort hoch
            requestSync();
            return;
        }
        if (d.readOnly || d.uri == null) {
            saveAs(d);
            return;
        }
        if (d.pendingExt != null) {
            askRenameOnSave(d);
            return;
        }
        final byte[] data = d.codec.encode(d.edit.getText().toString());
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    write(d.uri, data);
                } catch (Exception e) {
                    err = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final String error = err;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (error == null) {
                            d.diskCrc = crc(data); // eigener Stand -> beim Zurückkehren keine Rückfrage
                            d.diskLen = data.length;
                            d.missing = false;
                            markDirty(d, false);
                        } else {
                            Toast.makeText(EditorActivity.this, getString(R.string.ed_save_failed, error),
                                    Toast.LENGTH_LONG).show();
                            saveAs(d); // z.B. Datei nur zum Lesen freigegeben
                        }
                    }
                });
            }
        }).start();
    }

    private void write(Uri uri, byte[] data) throws Exception {
        OutputStream out;
        try {
            out = getContentResolver().openOutputStream(uri, "wt");
        } catch (Exception e) {
            out = getContentResolver().openOutputStream(uri, "w");
        }
        if (out == null) throw new java.io.IOException("no output stream");
        try (OutputStream o = out) {
            o.write(data);
        }
    }

    private void saveAs(Doc d) {
        saveAsDoc = d;
        String name = effectiveName(d);
        if (!name.contains(".")) name += ".txt";
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(i, REQ_SAVE_AS);
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void openPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(i, REQ_OPEN);
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FONT) {
            if (res == RESULT_OK && data != null && data.getData() != null) importFont(data.getData());
            return;
        }
        if (req == REQ_LOGIN) {
            if (res == RESULT_OK) {
                Toast.makeText(this, R.string.ed_sync_on, Toast.LENGTH_LONG).show();
                requestSync();
            }
            return;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignore) {
        }
        if (req == REQ_OPEN) {
            openUri(uri);
        } else if (req == REQ_SAVE_AS && saveAsDoc != null && docs.contains(saveAsDoc) && saveAsDoc.note) {
            // Notiz bleibt Notiz - "Speichern unter" legt nur eine Kopie als Datei ab
            final byte[] copy = saveAsDoc.codec.encode(saveAsDoc.edit.getText().toString());
            final Uri target = uri;
            new Thread(new Runnable() {
                public void run() {
                    try {
                        write(target, copy);
                        toast(getString(R.string.ed_copy_saved, displayName(target)));
                    } catch (Exception e) {
                        toast(getString(R.string.ed_save_failed, String.valueOf(e.getMessage())));
                    }
                }
            }).start();
        } else if (req == REQ_SAVE_AS && saveAsDoc != null && docs.contains(saveAsDoc)) {
            Doc d = saveAsDoc;
            d.uri = toFileUri(uri);
            d.name = displayName(uri);
            d.pendingExt = null;
            if (d.readOnly) { // Session-Tab wird eine normale, bearbeitbare Datei
                d.readOnly = false;
                d.session = false;
                d.edit.setKeyListener(android.text.method.TextKeyListener.getInstance());
                d.edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                d.edit.setHorizontallyScrolling(!wrap);
            }
            save(d);
            refreshTabs();
            scheduleSave();
        }
    }

    // ---------------------------------------------------------------- Notizen mit OneDrive abgleichen

    private final android.os.Handler syncHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService syncExec = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.Set<String> pendingDeletes = new java.util.LinkedHashSet<>(); // "itemId|eTag"
    private boolean syncRunning, syncAgain;
    private String lastSyncError;

    private final Runnable syncTick = new Runnable() {
        public void run() {
            syncHandler.removeCallbacks(this);
            startSync();
            syncHandler.postDelayed(this, 5000);
        }
    };

    private final Runnable uploadRunnable = new Runnable() {
        public void run() {
            startSync();
        }
    };

    /** 1,5 s nach der letzten Änderung hochladen. */
    private void requestUpload() {
        syncHandler.removeCallbacks(uploadRunnable);
        syncHandler.postDelayed(uploadRunnable, 1500);
    }

    private void requestSync() {
        syncHandler.removeCallbacks(uploadRunnable);
        startSync();
    }

    @Override
    protected void onStop() {
        super.onStop();
        syncHandler.removeCallbacks(syncTick);
        startSync(); // ungeschriebene Änderungen noch hochladen
    }

    static class Snap {
        Doc doc;
        int rev;
        String name, itemId, eTag;
        byte[] data;      // nur wenn hochgeladen werden soll
        String text;
        String newItemId, newETag; // Ergebnis des Hochladens
        boolean uploaded, conflict;
    }

    static class Remote {
        String id, name, eTag;
        TextCodec codec; // nur wenn heruntergeladen
    }

    /** Abgleich: im UI-Thread Stand einsammeln, im Hintergrund hoch-/runterladen, im UI-Thread anwenden. */
    private void startSync() {
        if (!OneDrive.isLoggedIn(this)) return;
        if (syncRunning) {
            syncAgain = true;
            return;
        }
        syncRunning = true;
        syncAgain = false;
        final List<Snap> snaps = new ArrayList<>();
        for (Doc d : docs) {
            if (!d.note) continue;
            Snap sn = new Snap();
            sn.doc = d;
            sn.rev = d.rev;
            sn.name = d.name;
            sn.itemId = d.itemId;
            sn.eTag = d.eTag;
            if (d.dirty) {
                sn.text = d.edit.getText().toString();
                sn.data = d.codec.encode(sn.text);
            }
            snaps.add(sn);
        }
        final List<String> deletes = new ArrayList<>(pendingDeletes);
        syncExec.execute(new Runnable() {
            public void run() {
                String error = null;
                List<Remote> remote = null;
                List<String> deleted = new ArrayList<>();
                try {
                    String folder = OneDrive.notesFolder(EditorActivity.this);
                    for (String del : deletes) {
                        String[] p = del.split("\\|", 2);
                        OneDrive.Resp r = OneDrive.delete(EditorActivity.this, p[0], p.length > 1 && !p[1].isEmpty() ? p[1] : null);
                        if (r.code < 400 || r.code == 404 || r.code == 412) deleted.add(del); // 412: woanders geändert -> bleibt
                    }
                    for (Snap sn : snaps) {
                        if (sn.data == null) continue;
                        OneDrive.Resp r = OneDrive.upload(EditorActivity.this, folder, sn.name, sn.data, sn.eTag);
                        if (r.code == 200 || r.code == 201) {
                            JSONObject j = r.json();
                            sn.newItemId = j.optString("id", sn.itemId);
                            sn.newETag = j.optString("eTag", null);
                            sn.uploaded = true;
                        } else if (r.code == 409 || r.code == 412) {
                            sn.conflict = true; // woanders geändert bzw. Name schon vergeben
                        } else if (r.code == 404 && sn.eTag != null) {
                            sn.conflict = true; // woanders gelöscht -> neu anlegen
                        } else {
                            throw new java.io.IOException("Upload " + sn.name + ": HTTP " + r.code);
                        }
                    }
                    java.util.Map<String, String> known = new java.util.HashMap<>();
                    for (Snap sn : snaps) {
                        String id = sn.uploaded ? sn.newItemId : sn.itemId;
                        if (id != null) known.put(id, sn.uploaded ? sn.newETag : sn.eTag);
                    }
                    remote = new ArrayList<>();
                    for (JSONObject o : OneDrive.children(EditorActivity.this, folder)) {
                        if (o == null || !o.has("file")) continue;
                        Remote r = new Remote();
                        r.id = o.optString("id");
                        r.name = o.optString("name");
                        r.eTag = o.optString("eTag");
                        if (r.name.startsWith(".")) continue;
                        if (!r.eTag.equals(known.get(r.id))) {
                            byte[] b = OneDrive.download(EditorActivity.this, r.id);
                            if (b.length > MAX_BYTES) continue;
                            r.codec = TextCodec.decode(b);
                        }
                        remote.add(r);
                    }
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                    if (error.contains("HTTP 404")) OneDrive.forgetNotesFolder(EditorActivity.this);
                }
                final String err = error;
                final List<Remote> rem = remote;
                final List<String> del = deleted;
                runOnUiThread(new Runnable() {
                    public void run() {
                        syncRunning = false;
                        applySync(snaps, rem, del, err);
                        if (syncAgain) startSync();
                    }
                });
            }
        });
    }

    private void applySync(List<Snap> snaps, List<Remote> remote, List<String> deleted, String err) {
        pendingDeletes.removeAll(deleted);
        if (err != null) {
            if (!err.equals(lastSyncError) && !err.contains("not_logged_in")) {
                Toast.makeText(this, getString(R.string.ed_sync_failed, err.length() > 160 ? err.substring(0, 160) : err),
                        Toast.LENGTH_LONG).show();
            }
            lastSyncError = err;
        } else {
            lastSyncError = null;
        }
        boolean changed = false;
        // 1) Ergebnis des Hochladens
        for (Snap sn : snaps) {
            Doc d = sn.doc;
            if (!docs.contains(d) || !sn.uploaded) continue;
            d.itemId = sn.newItemId;
            d.eTag = sn.newETag;
            d.syncedText = sn.text;
            if (d.rev == sn.rev) markDirty(d, false);
            changed = true;
        }
        if (remote == null) {
            if (changed) scheduleSave();
            return;
        }
        // 2) Stand in OneDrive übernehmen
        java.util.Set<String> remoteIds = new java.util.HashSet<>();
        for (Remote r : remote) {
            remoteIds.add(r.id);
            Doc d = null;
            for (Doc x : docs) if (x.note && r.id.equals(x.itemId)) d = x;
            if (d == null) {
                for (Doc x : docs) {
                    if (x.note && x.itemId == null && x.name.equalsIgnoreCase(r.name)) d = x;
                }
                if (d != null && d.edit.length() > 0) { // gleicher Name, lokal neu -> lokale Fassung umbenennen
                    d.name = conflictName(d.name);
                    d = null;
                } else if (d != null) { // leerer lokaler Tab gleichen Namens -> einfach übernehmen
                    d.itemId = r.id;
                }
            }
            if (d == null) {
                if (r.codec == null) continue;
                Doc n = addDoc(r.name, r.codec, null, false, false, -1);
                n.note = true;
                n.itemId = r.id;
                n.eTag = r.eTag;
                n.syncedText = r.codec.text;
                changed = true;
                continue;
            }
            if (r.eTag.equals(d.eTag) || r.codec == null) {
                if (!r.name.equals(d.name)) { d.name = r.name; changed = true; } // woanders umbenannt
                continue;
            }
            if (r.codec.text.equals(d.syncedText)) { // nur neuer eTag, Inhalt gleich (z. B. eigenes Hochladen)
                d.eTag = r.eTag;
                d.itemId = r.id;
                continue;
            }
            if (!d.dirty) { // woanders geändert, hier nichts offen -> übernehmen
                replaceText(d, r.codec);
                d.name = r.name;
                d.eTag = r.eTag;
                d.syncedText = r.codec.text;
            } else { // hier und dort geändert -> lokale Fassung als Konfliktkopie, OneDrive-Fassung übernehmen
                d.name = conflictName(d.name);
                d.itemId = null;
                d.eTag = null;
                Doc n = addDoc(r.name, r.codec, null, false, false, docs.indexOf(d));
                n.note = true;
                n.itemId = r.id;
                n.eTag = r.eTag;
                n.syncedText = r.codec.text;
                Toast.makeText(this, getString(R.string.ed_conflict, title(d)), Toast.LENGTH_LONG).show();
                requestUpload();
            }
            changed = true;
        }
        // 3) woanders gelöscht
        for (Doc d : new ArrayList<>(docs)) {
            if (!d.note || d.itemId == null || remoteIds.contains(d.itemId)) continue;
            if (!d.dirty) {
                docs.remove(d);
                tabBar.removeView(d.tab);
                editors.removeView(d.edit);
                if (cur == d) cur = null;
            } else {
                d.itemId = null; // hier geändert -> neu anlegen
                d.eTag = null;
                requestUpload();
            }
            changed = true;
        }
        for (Snap sn : snaps) if (sn.conflict && docs.contains(sn.doc) && sn.doc.dirty) requestUpload();
        if (changed) {
            if (cur == null) {
                if (docs.isEmpty()) newDoc();
                else select(docs.get(0));
            }
            refreshTabs();
            updateStatus();
            scheduleSave();
        }
    }

    private void replaceText(Doc d, TextCodec c) {
        d.codec = c;
        d.muting = true;
        int sel = Math.min(d.edit.getSelectionEnd(), c.text.length());
        int scroll = d.edit.getScrollY();
        d.edit.setText(c.text);
        d.edit.setSelection(Math.max(0, sel));
        d.edit.scrollTo(d.edit.getScrollX(), scroll);
        d.muting = false;
        d.undo.clear();
        d.redo.clear();
        d.dirty = false;
    }

    private String conflictName(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        String n = base + " (Konflikt " + Build.MODEL + ")" + ext;
        for (int i = 2; nameTaken(n); i++) n = base + " (Konflikt " + Build.MODEL + " " + i + ")" + ext;
        return n;
    }

    private boolean nameTaken(String n) {
        for (Doc d : docs) if (d.note && d.name.equalsIgnoreCase(n)) return true;
        return false;
    }

    private void renameNote(final Doc d) {
        final EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setText(title(d));
        in.selectAll();
        // ohne das springt Enter auf den nächsten Knopf ("Abbrechen") und löst ihn beim Loslassen aus
        in.setImeOptions(EditorInfo.IME_ACTION_DONE);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.ed_rename)
                .setView(in)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        applyRename(d, in.getText().toString());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        in.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int a, KeyEvent e) {
                // Bildschirmtastatur: "Fertig" (e == null); Hardware-Enter: erst beim Loslassen übernehmen
                if (e == null || e.getAction() == KeyEvent.ACTION_UP) {
                    if (dlg.isShowing()) {
                        dlg.dismiss();
                        applyRename(d, in.getText().toString());
                    }
                }
                return true;
            }
        });
        in.setOnKeyListener(new View.OnKeyListener() {
            public boolean onKey(View v, int k, KeyEvent e) {
                if (k != KeyEvent.KEYCODE_ESCAPE) return false;
                if (e.getAction() == KeyEvent.ACTION_UP) dlg.cancel();
                return true;
            }
        });
        dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dlg.show();
        in.requestFocus();
    }

    private void applyRename(Doc d, String raw) {
        String n = raw.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (n.isEmpty()) return;
        if (!n.contains(".")) n += ".txt";
        renameNoteTo(d, n);
    }

    /** Notiz umbenennen (OneDrive: unter neuem Namen neu anlegen, alte Datei löschen). false = Name schon vergeben. */
    private boolean renameNoteTo(Doc d, String n) {
        if (n.equalsIgnoreCase(d.name)) return true;
        if (nameTaken(n)) {
            Toast.makeText(this, getString(R.string.ed_name_taken, n), Toast.LENGTH_LONG).show();
            return false;
        }
        if (d.itemId != null) pendingDeletes.add(d.itemId + "|");
        d.name = n;
        d.itemId = null;
        d.eTag = null;
        d.rev++;
        d.dirty = true;
        refreshTabs();
        updateStatus();
        scheduleSave();
        requestSync();
        return true;
    }

    // ---------------------------------------------------------------- Dateityp (Statusleiste)

    private static final String[] TYPE_LABELS = {"Text", "JSON", "XML", "CSS", "YAML", "Markdown", "INI", "SQL", "C#",
            "Java", "JavaScript", "PowerShell", "Batch"};
    private static final String[] TYPE_EXTS = {".txt", ".json", ".xml", ".css", ".yaml", ".md", ".ini", ".sql", ".cs",
            ".java", ".js", ".ps1", ".bat"};

    private static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot) : "";
    }

    private static String baseOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** Name mit gewähltem, noch nicht gespeichertem Dateityp (für Färbung, Statusleiste, Speichern unter). */
    private static String effectiveName(Doc d) {
        return d.pendingExt == null ? d.name : baseOf(d.name) + d.pendingExt;
    }

    private static String typeLabel(String ext) {
        if (ext.isEmpty()) return "Text";
        if (ext.equalsIgnoreCase(".yml")) return "YAML";
        for (int i = 0; i < TYPE_EXTS.length; i++) if (TYPE_EXTS[i].equalsIgnoreCase(ext)) return TYPE_LABELS[i];
        return ext.substring(1).toUpperCase(Locale.ROOT);
    }

    private void showTypeMenu(View anchor) {
        if (cur == null) return;
        final Doc d = cur;
        final String now = extOf(effectiveName(d));
        PopupMenu pm = new PopupMenu(this, anchor);
        Menu m = pm.getMenu();
        boolean known = false;
        for (int i = 0; i < TYPE_LABELS.length; i++) {
            boolean on = TYPE_EXTS[i].equalsIgnoreCase(now);
            known |= on;
            m.add(1, i, i, TYPE_LABELS[i]).setChecked(on);
        }
        m.add(1, TYPE_LABELS.length, TYPE_LABELS.length, getString(R.string.ed_type_other)).setChecked(!known);
        m.setGroupCheckable(1, true, true);
        m.setGroupEnabled(1, !d.readOnly);
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            public boolean onMenuItemClick(MenuItem item) {
                if (!docs.contains(d) || d.readOnly) return true;
                int i = item.getItemId();
                if (i < TYPE_EXTS.length) {
                    setType(d, TYPE_EXTS[i]);
                    return true;
                }
                final EditText in = new EditText(EditorActivity.this);
                in.setSingleLine(true);
                in.setHint(R.string.ed_type_hint);
                in.setText(now.isEmpty() ? "" : now.substring(1));
                in.selectAll();
                new AlertDialog.Builder(EditorActivity.this)
                        .setTitle(R.string.ed_type)
                        .setView(in)
                        .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface di, int w) {
                                String x = in.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|\\s.]", "");
                                if (!x.isEmpty() && docs.contains(d)) setType(d, "." + x.toLowerCase(Locale.ROOT));
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return true;
            }
        });
        pm.show();
    }

    /** Dateityp wechseln: Notiz wird sofort umbenannt, andere Dateien erst beim Speichern (mit Nachfrage).
     *  Färbung passt sich an; JSON/XML/CSS wird einmal formatiert, wenn der Text gültig ist (rückgängig mit Strg+Z). */
    private void setType(Doc d, String ext) {
        if (ext.equalsIgnoreCase(extOf(effectiveName(d)))) return;
        String newName = baseOf(d.name) + ext;
        if (d.note) {
            if (!renameNoteTo(d, newName)) return;
        } else if (d.uri == null) {
            d.name = newName;
        } else {
            d.pendingExt = ext.equalsIgnoreCase(extOf(d.name)) ? null : ext;
        }
        refreshTabs();
        updateStatus();
        scheduleSave();
        String e = ext.toLowerCase(Locale.ROOT);
        String kind = e.equals(".json") ? "JSON" : e.equals(".xml") ? "XML" : e.equals(".css") ? "CSS" : null;
        if (kind != null && d == cur) format(kind, true);
    }

    /** Speichern nach Typwechsel: Datei umbenennen, alten Namen behalten oder abbrechen. */
    private void askRenameOnSave(final Doc d) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_save)
                .setMessage(getString(R.string.ed_rename_on_save, d.name, effectiveName(d)))
                .setPositiveButton(R.string.ed_rename_do, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        renameFileAndSave(d);
                    }
                })
                .setNeutralButton(R.string.ed_rename_keep, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        d.pendingExt = null;
                        refreshTabs();
                        updateStatus();
                        save(d);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Datei auf dem Gerät umbenennen und speichern; geht das nicht (Anbieter kann kein Umbenennen, Name vergeben),
     *  bleibt "Speichern unter" mit dem neuen Namen. */
    private void renameFileAndSave(Doc d) {
        if (!docs.contains(d) || d.uri == null) return;
        String newName = effectiveName(d);
        Uri nu = null;
        try {
            if ("file".equals(d.uri.getScheme())) {
                java.io.File f = new java.io.File(d.uri.getPath()), t = new java.io.File(f.getParentFile(), newName);
                if (!t.exists() && f.renameTo(t)) nu = Uri.fromFile(t);
            } else {
                nu = android.provider.DocumentsContract.renameDocument(getContentResolver(), d.uri, newName);
                if (nu != null) {
                    try {
                        getContentResolver().takePersistableUriPermission(nu,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    } catch (Exception ignore) {
                    }
                }
            }
        } catch (Exception ignore) {
            nu = null;
        }
        if (nu == null) {
            Toast.makeText(this, getString(R.string.ed_rename_failed, newName), Toast.LENGTH_LONG).show();
            saveAs(d);
            return;
        }
        d.uri = "file".equals(nu.getScheme()) ? nu : toFileUri(nu);
        d.name = "file".equals(nu.getScheme()) ? newName : displayName(nu);
        d.pendingExt = null;
        refreshTabs();
        updateStatus();
        scheduleSave();
        save(d);
    }

    private void toast(final String s) {
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(EditorActivity.this, s, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ---------------------------------------------------------------- Suchen

    private void showFind() {
        findBar.setVisibility(View.VISIBLE);
        if (cur != null && cur.edit.hasSelection()) {
            int a = Math.min(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd());
            int b = Math.max(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd());
            String sel = cur.edit.getText().subSequence(a, b).toString();
            if (sel.indexOf('\n') < 0) findField.setText(sel);
        }
        findField.requestFocus();
        findField.selectAll();
    }

    private void find(boolean forward) {
        String q = findField.getText().toString().toLowerCase(Locale.ROOT);
        if (q.isEmpty() || cur == null) {
            showFind();
            return;
        }
        String t = cur.edit.getText().toString().toLowerCase(Locale.ROOT);
        int a = Math.min(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd());
        int b = Math.max(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd());
        int i = forward ? t.indexOf(q, Math.max(0, b)) : t.lastIndexOf(q, Math.max(-1, a - 1));
        if (i < 0) i = forward ? t.indexOf(q) : t.lastIndexOf(q); // von vorn/hinten weitersuchen
        if (i < 0) {
            Toast.makeText(this, getString(R.string.ed_not_found, findField.getText()), Toast.LENGTH_SHORT).show();
            return;
        }
        cur.edit.requestFocus();
        cur.edit.setSelection(i, i + q.length());
    }

    private void gotoLine() {
        if (cur == null) return;
        final EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER);
        in.setHint("1 - " + cur.edit.lineCount());
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_goto)
                .setView(in)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        try {
                            int line = Integer.parseInt(in.getText().toString().trim()) - 1;
                            cur.edit.requestFocus();
                            cur.edit.setSelection(cur.edit.lineStart(line));
                        } catch (Exception ignore) {
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ---------------------------------------------------------------- Tools: JSON / XML / CSS formatieren

    /** Markierung (sonst ganzen Tab) formatieren; rückgängig mit Strg+Z. Bei Syntaxfehler Cursor an die Stelle. */
    private void format(String kind) {
        format(kind, false);
    }

    /** kind = "JSON", "XML" oder "CSS". silent: ganzer Tab, bei Fehlern still nichts tun (Dateityp gewechselt). */
    private void format(String kind, boolean silent) {
        if (cur == null) return;
        if (cur.readOnly) {
            if (!silent) Toast.makeText(this, R.string.ed_readonly, Toast.LENGTH_SHORT).show();
            return;
        }
        CodeEdit e = cur.edit;
        int a = Math.max(0, Math.min(e.getSelectionStart(), e.getSelectionEnd()));
        int b = Math.max(e.getSelectionStart(), e.getSelectionEnd());
        boolean sel = !silent && b > a;
        if (!sel) {
            a = 0;
            b = e.length();
        }
        String text = e.getText().subSequence(a, b).toString();
        String result;
        try {
            result = kind.equals("JSON") ? Formatters.formatJson(text)
                    : kind.equals("XML") ? Formatters.formatXml(text) : Formatters.formatCss(text);
        } catch (Formatters.SyntaxError ex) {
            if (silent) return;
            int line = Math.min(e.lineCount() - 1, e.lineOf(a) + ex.line - 1);
            int ls = e.lineStart(line);
            int col = ex.line == 1 ? a - ls + ex.column : ex.column;
            int lineEnd = line + 1 < e.lineCount() ? e.lineStart(line + 1) - 1 : e.length();
            e.requestFocus();
            e.setSelection(Math.max(ls, Math.min(lineEnd, ls + col - 1)));
            new AlertDialog.Builder(this)
                    .setMessage(getString(R.string.ed_format_error, kind, ex.getMessage(), line + 1, col))
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        if (result.equals(text)) return;
        e.getText().replace(a, b, result);
        e.requestFocus();
        if (sel) e.setSelection(a, a + result.length());
        else e.setSelection(0);
    }

    // ---------------------------------------------------------------- Alle suchen (aktueller Tab)

    private static final class Hit {
        Doc doc;
        int line, col, len;
        String query;
        CharSequence label;
    }

    private void findAll() {
        if (cur == null) return;
        final EditText in = new EditText(this);
        in.setSingleLine(true);
        String preset = lastFindAll;
        int sa = Math.min(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd());
        int sb = Math.max(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd());
        if (sb > sa) {
            String sel = cur.edit.getText().subSequence(sa, sb).toString();
            if (sel.indexOf('\n') < 0) preset = sel;
        }
        in.setText(preset);
        in.selectAll();
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.ed_find_all)
                .setMessage(R.string.ed_find_all_hint)
                .setView(in)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        runFindAll(in.getText().toString());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        in.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int a, KeyEvent ev) {
                dlg.dismiss();
                runFindAll(in.getText().toString());
                return true;
            }
        });
        dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dlg.show();
    }

    private void runFindAll(String q) {
        if (q.isEmpty() || cur == null) return;
        lastFindAll = q;
        final Doc d = cur;
        String t = d.edit.getText().toString();
        String lt = t.toLowerCase(Locale.ROOT), lq = q.toLowerCase(Locale.ROOT);
        final List<Hit> hits = new ArrayList<>();
        if (lt.length() == t.length() && lq.length() == q.length()) {
            for (int i = lt.indexOf(lq); i >= 0 && hits.size() < 5000; i = lt.indexOf(lq, i + lq.length())) {
                Hit h = new Hit();
                h.doc = d;
                h.line = d.edit.lineOf(i);
                int ls = d.edit.lineStart(h.line);
                h.col = i - ls;
                h.len = q.length();
                h.query = q;
                int le = t.indexOf('\n', i);
                if (le < 0) le = t.length();
                int from = Math.max(ls, i - 80), to = Math.min(le, i + q.length() + 160);
                String pre = String.format(Locale.ROOT, "%6d: ", h.line + 1);
                String before = (from > ls ? "…" : "") + t.substring(from, i).replaceAll("^\\s+", "");
                android.text.SpannableStringBuilder sp = new android.text.SpannableStringBuilder();
                sp.append(pre);
                sp.setSpan(new android.text.style.ForegroundColorSpan(0xFF858585), 0, pre.length(), 0);
                sp.append(before);
                int hs = sp.length();
                sp.append(t, i, i + q.length());
                sp.setSpan(new android.text.style.BackgroundColorSpan(0xFF61511A), hs, sp.length(), 0);
                sp.append(t, i + q.length(), to).append(to < le ? "…" : "");
                h.label = sp;
                hits.add(h);
            }
        }
        resultsTitle.setText(getString(R.string.ed_find_all_result,
                hits.size() >= 5000 ? "> 5000" : String.valueOf(hits.size()), q, title(d)));
        resultsList.setAdapter(new android.widget.BaseAdapter() {
            public int getCount() {
                return hits.size();
            }

            public Object getItem(int i) {
                return hits.get(i);
            }

            public long getItemId(int i) {
                return i;
            }

            public View getView(int i, View v, ViewGroup parent) {
                TextView tv = (TextView) v;
                if (tv == null) {
                    tv = new TextView(EditorActivity.this);
                    tv.setTypeface(android.graphics.Typeface.MONOSPACE);
                    tv.setTextSize(13);
                    tv.setTextColor(0xFFDCDCDC);
                    tv.setSingleLine(true);
                    tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    tv.setPadding(dp(6), dp(3), dp(6), dp(3));
                }
                tv.setText(hits.get(i).label);
                return tv;
            }
        });
        resultsList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            public void onItemClick(android.widget.AdapterView<?> p, View v, int i, long id) {
                jumpTo(hits.get(i));
            }
        });
        results.setVisibility(View.VISIBLE);
    }

    private void jumpTo(Hit h) {
        if (!docs.contains(h.doc)) return;
        if (h.doc != cur) select(h.doc);
        CodeEdit e = h.doc.edit;
        String t = e.getText().toString();
        int line = Math.min(h.line, e.lineCount() - 1);
        int ls = e.lineStart(line);
        int le = t.indexOf('\n', ls);
        if (le < 0) le = t.length();
        int pos = ls + h.col;
        if (!(pos + h.len <= le && t.regionMatches(true, pos, h.query, 0, h.len))) {
            // Zeile seitdem geändert: Begriff in derselben Zeile suchen, sonst Zeilenanfang
            int i = t.substring(ls, le).toLowerCase(Locale.ROOT).indexOf(h.query.toLowerCase(Locale.ROOT));
            pos = i >= 0 ? ls + i : ls;
            if (i < 0) h = null;
        }
        e.requestFocus();
        if (h != null) e.setSelection(pos, Math.min(t.length(), pos + h.len));
        else e.setSelection(pos);
    }

    private void closeResults() {
        results.setVisibility(View.GONE);
        resultsList.setAdapter(null);
        if (cur != null) cur.edit.requestFocus();
    }

    // ---------------------------------------------------------------- Zwei Tabs vergleichen

    private Doc markedDoc() {
        for (Doc d : docs) if (d.marked && d != cur) return d;
        return null;
    }

    /** Langes Drücken/Rechtsklick auf einen Tab: Vergleichen (mit Strg+Klick-markiertem oder diesem Tab) und Schließen. */
    private void tabMenu(final Doc d) {
        Doc m = markedDoc();
        final Doc other = m != null ? m : d != cur ? d : null;
        PopupMenu pm = new PopupMenu(this, d.tab);
        pm.getMenu().add(0, 1, 0, other != null ? getString(R.string.ed_compare_with, title(cur), title(other))
                : getString(R.string.ed_compare_hint)).setEnabled(other != null);
        pm.getMenu().add(0, 2, 0, R.string.ed_close);
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            public boolean onMenuItemClick(MenuItem item) {
                if (item.getItemId() == 1) compare(cur, other);
                else closeDoc(d);
                return true;
            }
        });
        pm.show();
    }

    private void compare(Doc a, Doc b) {
        if (a == null || b == null) return;
        if (docs.indexOf(a) > docs.indexOf(b)) {
            Doc t = a;
            a = b;
            b = t;
        }
        CompareActivity.leftName = title(a);
        CompareActivity.leftText = a.edit.getText().toString();
        CompareActivity.rightName = title(b);
        CompareActivity.rightText = b.edit.getText().toString();
        CompareActivity.dark = dark;
        CompareActivity.fontSp = fontSp;
        for (Doc d : docs) d.marked = false;
        refreshTabs();
        startActivity(new Intent(this, CompareActivity.class));
    }

    // ---------------------------------------------------------------- Statuszeile

    /** "Windows (CR LF)" -> "CRLF" usw. für die kompakte Statusleiste. */
    private static String eolShort(String label) {
        int i = label.indexOf('('), j = label.indexOf(')');
        return i >= 0 && j > i ? label.substring(i + 1, j).replace(" ", "") : label;
    }

    private void updateStatus() {
        if (cur == null) return;
        CodeEdit e = cur.edit;
        int a = Math.max(0, Math.min(e.getSelectionStart(), e.getSelectionEnd()));
        int b = Math.max(e.getSelectionStart(), e.getSelectionEnd());
        int line = e.lineOf(b);
        int col = b - e.lineStart(line) + 1;
        int selLines = b > a ? line - e.lineOf(a) + 1 : 0;
        String ro = cur.readOnly ? "    " + getString(R.string.ed_readonly) : "";
        if (narrow()) // Handy hochkant: kompakt, ohne length/lines
            status.setText(String.format(Locale.ROOT, "Ln %d, Col %d · Sel %d|%d%s",
                    line + 1, col, b - a, selLines, ro));
        else
            status.setText(String.format(Locale.ROOT,
                    "length : %,d    lines : %,d    Ln : %d    Col : %d    Sel : %d | %d%s",
                    e.length(), e.lineCount(), line + 1, col, b - a, selLines, ro));
        statusEol.setText(narrow() ? eolShort(cur.codec.lineEndLabel()) : cur.codec.lineEndLabel());
        statusEnc.setText(cur.codec.charsetLabel());
        statusType.setText(typeLabel(extOf(effectiveName(cur))));
        e.setEolLabel(eolShort(cur.codec.lineEndLabel())); // Zeilenende-Markierung bei "Sonderzeichen anzeigen"
    }

    // ---------------------------------------------------------------- Menüs

    private static final int M_NEW = 1, M_OPEN = 2, M_SAVE = 3, M_SAVE_AS = 4, M_CLOSE = 5, M_EXIT = 6,
            M_UNDO = 10, M_REDO = 11, M_ALL = 12, M_EOL = 13,
            M_FIND = 20, M_NEXT = 21, M_PREV = 22, M_GOTO = 23,
            M_DARK = 30, M_WRAP = 31, M_NUMBERS = 32, M_FONT = 36, M_CHAR_CODE = 14, M_SPECIAL = 37, M_EMOJI = 38, M_ALL_FILES = 51,
            M_LOGIN = 40, M_SYNC = 41, M_RENAME = 7, M_UPDATE = 50,
            M_FIND_ALL = 24, M_JSON = 60, M_XML = 61, M_COMPARE = 62, M_CSS = 63;

    private void showMenu(View anchor, int which) {
        PopupMenu pm = new PopupMenu(this, anchor);
        Menu m = pm.getMenu();
        if (Build.VERSION.SDK_INT >= 28) m.setGroupDividerEnabled(true); // Trennlinien zwischen Gruppen
        if (which == MENU_FILE) {
            add(m, M_NEW, R.string.ed_new, "Strg+N");
            add(m, M_OPEN, R.string.ed_open, "Strg+O");
            add(m, M_SAVE, R.string.ed_save, "Strg+S");
            add(m, M_SAVE_AS, R.string.ed_save_as, "Strg+Alt+S");
            if (cur != null && cur.note) add(m, M_RENAME, R.string.ed_rename, "F2");
            add(m, M_CLOSE, R.string.ed_close, "Strg+W");
            // OneDrive (früher eigenes Menü)
            if (OneDrive.isLoggedIn(this)) add(m, 1, M_SYNC, R.string.ed_sync_now, null);
            add(m, 1, M_LOGIN, OneDrive.isLoggedIn(this) ? R.string.ed_logout : R.string.ed_login, null);
            if (!hasAllFiles()) add(m, 2, M_ALL_FILES, R.string.ed_all_files, null);
            add(m, 2, M_UPDATE, R.string.ed_update_check, null);
            add(m, 2, M_EXIT, R.string.ed_exit, null);
        } else if (which == MENU_EDIT) {
            editItems(m, 0);
        } else if (which == MENU_SEARCH) {
            searchItems(m, 0);
        } else if (which == MENU_COMBINED) { // schmales Display: Bearbeiten + Suchen + Tools
            editItems(m, 0);
            searchItems(m, 1);
            toolsItems(m, 2);
        } else if (which == MENU_VIEW) {
            add(m, M_DARK, dark ? R.string.ed_light : R.string.ed_dark, null);
            m.add(0, M_WRAP, 0, R.string.ed_wrap).setCheckable(true).setChecked(wrap);
            m.add(0, M_NUMBERS, 0, R.string.ed_numbers).setCheckable(true).setChecked(numbers);
            m.add(0, M_SPECIAL, 0, getString(R.string.ed_special) + "      " + getString(R.string.ed_ctrl) + "+Shift+8")
                    .setCheckable(true).setChecked(special);
            m.add(0, M_EMOJI, 0, getString(R.string.ed_emoji_codes) + "      " + getString(R.string.ed_ctrl) + "+Shift+E")
                    .setCheckable(true).setChecked(emojiCodes);
            m.add(1, M_FONT, 0, R.string.ed_font);
        } else if (which == MENU_TOOLS) {
            toolsItems(m, 0);
        }
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            public boolean onMenuItemClick(MenuItem item) {
                command(item.getItemId());
                return true;
            }
        });
        pm.show();
    }

    private void editItems(Menu m, int g) {
        add(m, g, M_UNDO, R.string.ed_undo, "Strg+Z");
        add(m, g, M_REDO, R.string.ed_redo, "Strg+Y");
        add(m, g, M_ALL, R.string.ed_select_all, "Strg+A");
        m.add(g, M_EOL, 0, getString(R.string.ed_eol, cur != null ? cur.codec.lineEndLabel() : ""));
        add(m, g, M_CHAR_CODE, R.string.ed_char_code, "Strg+Shift+U");
    }

    /** Codes wie "1F600", "U+1F600", "\\u{1F600}", "0x1F600", "&#x1F600;" (mehrere mit Leerzeichen/Komma) -> Text; null = ungültig. */
    static String parseCodes(String in) {
        StringBuilder sb = new StringBuilder();
        for (String p : in.trim().split("[\\s,]+")) {
            if (p.isEmpty()) continue;
            String h = p.replaceAll("(?i)^(u\\+|\\\\u\\{|\\\\u|0x|&#x)", "").replaceAll("[};]$", "");
            try {
                int cp = Integer.parseInt(h, 16);
                if (!Character.isValidCodePoint(cp) || (cp >= 0xD800 && cp <= 0xDFFF)) return null;
                sb.appendCodePoint(cp);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    static String toCodes(CharSequence s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = Character.codePointAt(s, i);
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%04X", cp));
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    /** Zeichen per Code bearbeiten/einfügen; das Ergebnis aktualisiert sich beim Tippen. start == end = einfügen. */
    private void charCodeDialog(final Doc d, final int start, final int end) {
        if (d == null || d.readOnly) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setTypeface(android.graphics.Typeface.MONOSPACE);
        in.setHint("1F600");
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        if (end > start) in.setText(toCodes(d.edit.getText().subSequence(start, end)));
        box.addView(in, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final TextView result = new TextView(this);
        result.setTextSize(34);
        result.setGravity(Gravity.CENTER);
        result.setMinWidth(dp(64));
        result.setPadding(dp(12), 0, 0, 0);
        box.addView(result);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(end > start ? R.string.ed_char_edit : R.string.ed_char_code_title)
                .setView(box)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        String r = parseCodes(in.getText().toString());
                        if (r == null || !docs.contains(d)) return;
                        int len = d.edit.length(), a = Math.min(start, len), b = Math.min(end, len);
                        d.edit.getText().replace(a, b, r); // normale Änderung -> Rückgängig geht
                        d.edit.setSelection(Math.min(d.edit.length(), a + r.length()));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        final Runnable update = new Runnable() {
            public void run() {
                String r = parseCodes(in.getText().toString());
                result.setText(r == null ? "?" : r);
                android.widget.Button ok = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
                if (ok != null) ok.setEnabled(r != null);
            }
        };
        in.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void afterTextChanged(android.text.Editable s) {
                update.run();
            }
        });
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            public void onShow(DialogInterface di) {
                update.run();
                in.requestFocus();
                in.selectAll();
            }
        });
        if (dlg.getWindow() != null)
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dlg.show();
    }

    private void searchItems(Menu m, int g) {
        add(m, g, M_FIND, R.string.ed_find, "Strg+F");
        add(m, g, M_NEXT, R.string.ed_find_next, "F3");
        add(m, g, M_PREV, R.string.ed_find_prev, "Shift+F3");
        add(m, g, M_FIND_ALL, R.string.ed_find_all, "Strg+Shift+F");
        add(m, g, M_GOTO, R.string.ed_goto, "Strg+G");
    }

    private void toolsItems(Menu m, int g) {
        add(m, g, M_JSON, R.string.ed_format_json, "Strg+Alt+J");
        add(m, g, M_XML, R.string.ed_format_xml, "Strg+Alt+X");
        add(m, g, M_CSS, R.string.ed_format_css, "Strg+Alt+C");
        add(m, g, M_COMPARE, R.string.ed_compare, null);
    }

    /** Zeilenende/Kodierung geändert: wirkt beim nächsten Speichern (Notiz: lädt automatisch hoch). */
    private void formatChanged(Doc d) {
        d.rev++;
        markDirty(d, true);
        scheduleSave();
        if (d.note) requestUpload();
        updateStatus();
    }

    private static final String[] EOLS = {TextCodec.CRLF, TextCodec.LF, TextCodec.CR};
    private static final String[] EOL_LABELS = {"Windows (CR LF)", "Unix (LF)", "Macintosh (CR)"};
    private static final String[] ENC_LABELS = {"UTF-8", "UTF-8-BOM", "ANSI", "UTF-16 LE BOM", "UTF-16 BE BOM"};

    private void showFormatMenu(View anchor, final boolean eol) {
        if (cur == null) return;
        final Doc d = cur;
        PopupMenu pm = new PopupMenu(this, anchor);
        Menu m = pm.getMenu();
        String[] labels = eol ? EOL_LABELS : ENC_LABELS;
        String now = eol ? d.codec.lineEndLabel() : d.codec.charsetLabel();
        for (int i = 0; i < labels.length; i++) m.add(1, i, i, labels[i]).setChecked(labels[i].equals(now));
        m.setGroupCheckable(1, true, true);
        m.setGroupEnabled(1, !d.readOnly);
        pm.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            public boolean onMenuItemClick(MenuItem item) {
                if (!docs.contains(d) || d.readOnly) return true;
                final int i = item.getItemId();
                if (eol) {
                    if (!EOLS[i].equals(d.codec.lineEnd)) {
                        d.codec.lineEnd = EOLS[i];
                        formatChanged(d);
                    }
                } else if (!ENC_LABELS[i].equals(d.codec.charsetLabel())) {
                    if (i == 2 && !Charset.forName("windows-1252").newEncoder().canEncode(d.edit.getText())) {
                        new AlertDialog.Builder(EditorActivity.this)
                                .setTitle(d.name)
                                .setMessage(R.string.ed_ansi_lossy)
                                .setPositiveButton(R.string.ed_convert, new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface di, int w) {
                                        setEncoding(d, i);
                                    }
                                })
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                    } else {
                        setEncoding(d, i);
                    }
                }
                return true;
            }
        });
        pm.show();
    }

    private void setEncoding(Doc d, int i) {
        d.codec.charset = i == 2 ? Charset.forName("windows-1252")
                : i == 3 ? StandardCharsets.UTF_16LE : i == 4 ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_8;
        d.codec.bom = i != 0 && i != 2;
        formatChanged(d);
    }

    private void add(Menu m, int id, int label, String shortcut) {
        add(m, 0, id, label, shortcut);
    }

    private void add(Menu m, int group, int id, int label, String shortcut) {
        m.add(group, id, 0, shortcut == null ? getString(label)
                : getString(label) + "      " + shortcut.replace("Strg", getString(R.string.ed_ctrl)));
    }

    private void command(int id) {
        switch (id) {
            case M_NEW: newDoc(); break;
            case M_OPEN: openPicker(); break;
            case M_SAVE: if (cur != null) save(cur); break;
            case M_SAVE_AS: if (cur != null) saveAs(cur); break;
            case M_CLOSE: if (cur != null) closeDoc(cur); break;
            case M_EXIT: exitApp(); break;
            case M_UNDO: if (cur != null) undo(cur, false); break;
            case M_REDO: if (cur != null) undo(cur, true); break;
            case M_ALL: if (cur != null) cur.edit.selectAll(); break;
            case M_EOL:
                if (cur != null && !cur.readOnly) {
                    cur.codec.lineEnd = TextCodec.CRLF.equals(cur.codec.lineEnd) ? TextCodec.LF : TextCodec.CRLF;
                    formatChanged(cur);
                }
                break;
            case M_FIND: showFind(); break;
            case M_NEXT: find(true); break;
            case M_PREV: find(false); break;
            case M_GOTO: gotoLine(); break;
            case M_FIND_ALL: findAll(); break;
            case M_JSON: format("JSON"); break;
            case M_XML: format("XML"); break;
            case M_CSS: format("CSS"); break;
            case M_COMPARE: {
                Doc other = markedDoc();
                if (other == null) Toast.makeText(this, R.string.ed_compare_hint, Toast.LENGTH_LONG).show();
                else compare(cur, other);
                break;
            }
            case M_DARK: dark = !dark; prefs.edit().putBoolean("dark", dark).apply(); applyColors(); break;
            case M_WRAP: wrap = !wrap; prefs.edit().putBoolean("wrap", wrap).apply(); applyColors(); break;
            case M_NUMBERS: numbers = !numbers; prefs.edit().putBoolean("numbers", numbers).apply(); applyColors(); break;
            case M_FONT: fontDialog(); break;
            case M_CHAR_CODE:
                if (cur != null) {
                    int a = Math.max(0, Math.min(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd()));
                    charCodeDialog(cur, a, Math.max(cur.edit.getSelectionStart(), cur.edit.getSelectionEnd()));
                }
                break;
            case M_SPECIAL: special = !special; prefs.edit().putBoolean("special", special).apply(); applyColors(); break;
            case M_EMOJI: emojiCodes = !emojiCodes; prefs.edit().putBoolean("emojiCodes", emojiCodes).apply(); applyColors(); break;
            case M_ALL_FILES: askAllFiles(true); break;
            case M_SYNC: requestSync(); break;
            case M_RENAME: if (cur != null && cur.note) renameNote(cur); break;
            case M_UPDATE: Updater.checkNow(this, true); break;
            case M_LOGIN:
                if (OneDrive.isLoggedIn(this)) {
                    OneDrive.logout(this);
                    Toast.makeText(this, R.string.ed_logged_out, Toast.LENGTH_SHORT).show();
                } else {
                    startActivityForResult(new Intent(this, OneDriveLoginActivity.class), REQ_LOGIN);
                }
                break;
        }
    }

    private static final String[] FONTS = {"monospace", "serif-monospace", "sans-serif", "sans-serif-condensed", "serif"};
    private static final String[] FONT_LABELS = {"Monospace", "Monospace Serif", "Sans Serif", "Sans Serif Condensed", "Serif"};

    // Eigene Schriften (.ttf/.otf) liegen in files/fonts; in den Prefs als "file:<Dateiname>"
    private final java.util.HashMap<String, android.graphics.Typeface> fontCache = new java.util.HashMap<>();

    private java.io.File fontsDir() {
        java.io.File f = new java.io.File(getFilesDir(), "fonts");
        f.mkdirs();
        return f;
    }

    private android.graphics.Typeface typeface(String fam) {
        if (fam == null || !fam.startsWith("file:"))
            return android.graphics.Typeface.create(fam, android.graphics.Typeface.NORMAL);
        android.graphics.Typeface t = fontCache.get(fam);
        if (t == null) {
            try {
                t = android.graphics.Typeface.createFromFile(new java.io.File(fontsDir(), fam.substring(5)));
            } catch (Exception e) {
                t = android.graphics.Typeface.MONOSPACE; // Datei weg/kaputt
            }
            fontCache.put(fam, t);
        }
        return t;
    }

    /** Systemschriften + eigene Dateien: {Werte, Anzeigenamen}. */
    private List<String[]> fontList() {
        List<String[]> l = new ArrayList<>();
        for (int i = 0; i < FONTS.length; i++) l.add(new String[]{FONTS[i], FONT_LABELS[i]});
        java.io.File[] files = fontsDir().listFiles();
        if (files != null) {
            java.util.Arrays.sort(files);
            for (java.io.File f : files) {
                String n = f.getName();
                int dot = n.lastIndexOf('.');
                l.add(new String[]{"file:" + n, dot > 0 ? n.substring(0, dot) : n});
            }
        }
        return l;
    }

    private void pickFontFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(i, REQ_FONT);
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** Gewählte Schriftdatei in files/fonts kopieren, prüfen, auswählen und den Dialog wieder öffnen. */
    private void importFont(final Uri uri) {
        new Thread(new Runnable() {
            public void run() {
                String name = displayName(uri).replaceAll("[\\\\/:*?\"<>|]", "_");
                if (!name.toLowerCase(Locale.ROOT).matches(".*\\.(ttf|otf|ttc)$")) name += ".ttf";
                java.io.File dst = new java.io.File(fontsDir(), name);
                String err = null;
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new java.io.FileOutputStream(dst)) {
                    if (in == null) throw new java.io.IOException("no input");
                    out.write(OneDrive.readAll(in));
                } catch (Exception e) {
                    err = String.valueOf(e.getMessage());
                }
                if (err == null) {
                    android.graphics.Typeface t = null;
                    try {
                        t = android.graphics.Typeface.createFromFile(dst);
                    } catch (Exception ignore) {
                    }
                    if (t == null || t == android.graphics.Typeface.DEFAULT) err = getString(R.string.ed_font_invalid);
                }
                if (err != null) dst.delete();
                final String error = err, fam = "file:" + name;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (error != null) {
                            Toast.makeText(EditorActivity.this, error, Toast.LENGTH_LONG).show();
                        } else {
                            fontCache.remove(fam);
                            fontFamily = fam;
                            prefs.edit().putString("fontFamily", fontFamily).apply();
                            zoom(Integer.MIN_VALUE);
                        }
                        fontDialog();
                    }
                });
            }
        }).start();
    }

    /** Schriftart + Größe mit Vorschau; Strg++ / Strg+- / Strg+0 bleiben zusätzlich. */
    private void fontDialog() {
        final List<String[]> fonts = fontList();
        int sel = 0;
        for (int i = 0; i < fonts.size(); i++) if (fonts.get(i)[0].equals(fontFamily)) sel = i;
        final int[] pick = {sel};
        final int[] size = {Math.round(fontSp)};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final android.widget.RadioGroup group = new android.widget.RadioGroup(this);
        final TextView preview = new TextView(this);
        for (int i = 0; i < fonts.size(); i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setId(1000 + i);
            rb.setText(fonts.get(i)[1]);
            rb.setTypeface(typeface(fonts.get(i)[0]));
            group.addView(rb);
        }
        group.check(1000 + pick[0]);
        box.addView(group);
        final android.widget.Button fromFile = new android.widget.Button(this);
        fromFile.setText(R.string.ed_font_from_file);
        fromFile.setAllCaps(false);
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        fl.gravity = Gravity.START;
        box.addView(fromFile, fl);
        final TextView sizeLabel = new TextView(this);
        sizeLabel.setPadding(0, dp(12), 0, 0);
        box.addView(sizeLabel);
        final android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(40 - 8);
        bar.setProgress(Math.max(0, Math.min(32, size[0] - 8)));
        box.addView(bar);
        preview.setText("AaBbCc 0123 {}[]() äöü ß €\nif (x == 1) return \"Hallo\";");
        preview.setBackgroundColor(cBg);
        preview.setTextColor(cText);
        preview.setPadding(dp(8), dp(8), dp(8), dp(8));
        preview.setHorizontallyScrolling(true);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.topMargin = dp(8);
        box.addView(preview, pl);
        TextView keys = new TextView(this);
        keys.setText(R.string.ed_font_keys);
        keys.setTextSize(13);
        keys.setAlpha(0.75f);
        keys.setPadding(0, dp(10), 0, dp(4));
        box.addView(keys);
        final Runnable update = new Runnable() {
            public void run() {
                sizeLabel.setText(getString(R.string.ed_font_size, size[0]));
                preview.setTypeface(typeface(fonts.get(pick[0])[0]));
                preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, size[0]);
            }
        };
        group.setOnCheckedChangeListener(new android.widget.RadioGroup.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.RadioGroup g, int id) {
                pick[0] = id - 1000;
                update.run();
            }
        });
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar s, int p, boolean user) {
                size[0] = p + 8;
                update.run();
            }

            public void onStartTrackingTouch(android.widget.SeekBar s) {
            }

            public void onStopTrackingTouch(android.widget.SeekBar s) {
            }
        });
        update.run();
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.ed_font_title)
                .setView(sv)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface di, int w) {
                        fontFamily = fonts.get(pick[0])[0];
                        prefs.edit().putString("fontFamily", fontFamily).apply();
                        fontSp = size[0];
                        zoom(Integer.MIN_VALUE); // übernehmen + speichern
                    }
                })
                .setNeutralButton(R.string.ed_font_default, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            public void onShow(DialogInterface di) {
                // "Standard" setzt nur die Auswahl zurück, Dialog bleibt offen
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        group.check(1000);
                        bar.setProgress(14 - 8);
                    }
                });
                fromFile.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        fontSp = size[0]; // gewählte Größe nicht verlieren
                        dlg.dismiss();
                        pickFontFile();
                    }
                });
            }
        });
        dlg.show();
    }

    private void zoom(int step) {
        if (step != Integer.MIN_VALUE) fontSp = step == 0 ? 14f : Math.max(8f, Math.min(40f, fontSp + step));
        prefs.edit().putFloat("font", fontSp).apply();
        android.graphics.Typeface tf = typeface(fontFamily);
        for (Doc d : docs) {
            d.edit.setTypeface(tf);
            d.edit.setFontSp(fontSp);
        }
    }

    // ---------------------------------------------------------------- Tastenkürzel wie unter Windows

    /** Strg + Mausrad: Schrift größer/kleiner (wie unter Windows). */
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (e.getActionMasked() == android.view.MotionEvent.ACTION_SCROLL
                && ((e.getMetaState() & KeyEvent.META_CTRL_ON) != 0 || ctrlHeld)) {
            float v = e.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL);
            if (v != 0) {
                zoom(v > 0 ? 1 : -1);
                return true;
            }
        }
        return super.dispatchGenericMotionEvent(e);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_CTRL_LEFT || e.getKeyCode() == KeyEvent.KEYCODE_CTRL_RIGHT) {
            ctrlHeld = e.getAction() == KeyEvent.ACTION_DOWN;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            int k = e.getKeyCode();
            boolean shift = e.isShiftPressed();
            if (e.isCtrlPressed()) {
                // Strg++: auf deutscher Tastatur liegt "+" nicht auf KEYCODE_PLUS -> nach Zeichen prüfen
                int ch = e.getUnicodeChar(e.getMetaState()
                        & ~(KeyEvent.META_CTRL_MASK | KeyEvent.META_ALT_MASK | KeyEvent.META_META_MASK));
                if (ch == '+') {
                    zoom(1);
                    return true;
                }
                switch (k) {
                    case KeyEvent.KEYCODE_S:
                        if (cur != null) {
                            if (e.isAltPressed() || shift) saveAs(cur);
                            else save(cur);
                        }
                        return true;
                    case KeyEvent.KEYCODE_N: newDoc(); return true;
                    case KeyEvent.KEYCODE_O: openPicker(); return true;
                    case KeyEvent.KEYCODE_W: if (cur != null) closeDoc(cur); return true;
                    case KeyEvent.KEYCODE_Z: if (cur != null) undo(cur, shift); return true;
                    case KeyEvent.KEYCODE_Y: if (cur != null) undo(cur, true); return true;
                    case KeyEvent.KEYCODE_F:
                        if (shift) findAll();
                        else showFind();
                        return true;
                    case KeyEvent.KEYCODE_J:
                        if (!e.isAltPressed()) break;
                        format("JSON");
                        return true;
                    case KeyEvent.KEYCODE_X:
                        if (!e.isAltPressed()) break;
                        format("XML");
                        return true;
                    case KeyEvent.KEYCODE_C:
                        if (!e.isAltPressed()) break;
                        format("CSS");
                        return true;
                    case KeyEvent.KEYCODE_G: gotoLine(); return true;
                    case KeyEvent.KEYCODE_8: if (!shift) break; command(M_SPECIAL); return true;
                    case KeyEvent.KEYCODE_E: if (!shift) break; command(M_EMOJI); return true;
                    case KeyEvent.KEYCODE_U: if (!shift) break; command(M_CHAR_CODE); return true;
                    case KeyEvent.KEYCODE_TAB:
                    case KeyEvent.KEYCODE_PAGE_DOWN:
                    case KeyEvent.KEYCODE_PAGE_UP:
                        if (cur != null && docs.size() > 1) {
                            boolean back = k == KeyEvent.KEYCODE_PAGE_UP || (k == KeyEvent.KEYCODE_TAB && shift);
                            int i = docs.indexOf(cur) + (back ? -1 : 1);
                            select(docs.get((i + docs.size()) % docs.size()));
                        }
                        return true;
                    case KeyEvent.KEYCODE_PLUS:
                    case KeyEvent.KEYCODE_EQUALS:
                    case KeyEvent.KEYCODE_NUMPAD_ADD: zoom(1); return true;
                    case KeyEvent.KEYCODE_MINUS:
                    case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: zoom(-1); return true;
                    case KeyEvent.KEYCODE_0:
                    case KeyEvent.KEYCODE_NUMPAD_0: zoom(0); return true;
                }
            }
            if (k == KeyEvent.KEYCODE_F2 && cur != null && cur.note) {
                renameNote(cur);
                return true;
            }
            if (k == KeyEvent.KEYCODE_F3) {
                find(!shift);
                return true;
            }
            if (k == KeyEvent.KEYCODE_ESCAPE && results.getVisibility() == View.VISIBLE) {
                closeResults();
                return true;
            }
            if (k == KeyEvent.KEYCODE_ESCAPE && findBar.getVisibility() == View.VISIBLE) {
                findBar.setVisibility(View.GONE);
                if (cur != null) cur.edit.requestFocus();
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }
}
