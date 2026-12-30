package com.defha.pageinspector;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;

/** Local-only persistence + live state shared between service, overlay and UI. */
public final class Store {
    private Store() {}
    private static final String PREF = "pageinspector";

    public static volatile CodeGen.Page current;       // last captured page/window
    public static volatile Events.Ev lastEvent;
    public static volatile Events.Ev lastClick;
    public static volatile int sessionEventCount;
    public static volatile String inspectSnapshot = "";
    public static volatile String inspectTitle = "";
    public static Runnable listener; // UI/overlay refresh hook (main thread)

    public static void notifyChanged() { Runnable r = listener; if (r != null) r.run(); }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }
    public static boolean tracking(Context c) { return sp(c).getBoolean("tracking", true); }
    public static boolean eventTracking(Context c) { return sp(c).getBoolean("events", true); }
    public static boolean bubbleOn(Context c) { return sp(c).getBoolean("bubble", true); }
    public static boolean showEventLine(Context c) { return sp(c).getBoolean("eventLine", true); }
    public static void set(Context c, String key, boolean v) { sp(c).edit().putBoolean(key, v).apply(); }
    /** Recording scope: Sessions.SCOPE_ALL / SCOPE_CURRENT (saved choice). */
    public static int scope(Context c) { return sp(c).getInt("recScope", Sessions.SCOPE_ALL); }
    public static void setScope(Context c, int v) { sp(c).edit().putInt("recScope", v).apply(); }
    /** Floating bar mini mode while recording. */
    public static boolean mini(Context c) { return sp(c).getBoolean("recMini", false); }
    public static void setMini(Context c, boolean v) { sp(c).edit().putBoolean("recMini", v).apply(); }
    public static String lastSessionId(Context c) { return sp(c).getString("lastSessionId", ""); }
    public static void setLastSessionId(Context c, String id) {
        sp(c).edit().putString("lastSessionId", id == null ? "" : id).apply();
    }

    public static synchronized List<CodeGen.Page> history(Context c) {
        List<CodeGen.Page> out = new ArrayList<>();
        String raw = sp(c).getString("history", "");
        if (raw != null && !raw.isEmpty())
            for (String line : raw.split("\n")) { CodeGen.Page p = CodeGen.decode(line); if (p != null) out.add(p); }
        return out;
    }
    public static synchronized void saveHistory(Context c, List<CodeGen.Page> hist) {
        StringBuilder b = new StringBuilder();
        for (CodeGen.Page p : hist) { if (b.length() > 0) b.append('\n'); b.append(CodeGen.encode(p)); }
        sp(c).edit().putString("history", b.toString()).apply();
    }
    public static synchronized void addHistory(Context c, CodeGen.Page p) {
        List<CodeGen.Page> h = history(c);
        CodeGen.addToHistory(h, p);
        saveHistory(c, h);
    }
    public static synchronized void clearHistory(Context c) { sp(c).edit().remove("history").apply(); }

    public static synchronized List<Events.Ev> events(Context c) {
        List<Events.Ev> out = new ArrayList<>();
        String raw = sp(c).getString("eventsLog", "");
        if (raw != null && !raw.isEmpty())
            for (String line : raw.split("\n")) { Events.Ev e = Events.decode(line); if (e != null) out.add(e); }
        return out;
    }
    public static synchronized boolean addEvent(Context c, Events.Ev e) {
        List<Events.Ev> list = events(c);
        if (!Events.addThrottled(list, e, 1500)) return false;
        StringBuilder b = new StringBuilder();
        for (Events.Ev x : list) { if (b.length() > 0) b.append('\n'); b.append(Events.encode(x)); }
        sp(c).edit().putString("eventsLog", b.toString()).apply();
        return true;
    }
    public static synchronized void clearEvents(Context c) { sp(c).edit().remove("eventsLog").apply(); }

    // ---- executed commands log (ours: intent lab / try-open / ADB console) ----
    public static final int MAX_COMMANDS = 500;
    public static synchronized List<Adb.Cmd> commands(Context c) {
        List<Adb.Cmd> out = new ArrayList<>();
        String raw = sp(c).getString("cmdLog", "");
        if (raw != null && !raw.isEmpty())
            for (String line : raw.split("\n")) {
                Adb.Cmd cmd = Adb.decodeCmd(line);
                if (cmd != null) out.add(cmd);
            }
        return out;
    }
    public static synchronized void addCommand(Context c, Adb.Cmd cmd) {
        List<Adb.Cmd> list = commands(c);
        list.add(0, cmd);
        while (list.size() > MAX_COMMANDS) list.remove(list.size() - 1);
        StringBuilder b = new StringBuilder();
        for (Adb.Cmd x : list) { if (b.length() > 0) b.append('\n'); b.append(Adb.encodeCmd(x)); }
        sp(c).edit().putString("cmdLog", b.toString()).apply();
        notifyChanged();
    }
    public static synchronized void clearCommands(Context c) {
        sp(c).edit().remove("cmdLog").apply();
    }

    // ---- overlay settings (one place) ----
    public static int overlaySize(Context c) { return sp(c).getInt("ovSize", 0); }        // 0 small 1 medium
    public static int overlayAlpha(Context c) { return sp(c).getInt("ovAlpha", 1); }      // 0 light 1 med 2 solid
    public static int overlayAutoHideSec(Context c) { return sp(c).getInt("ovAutoHide", 6); } // 0 = off
    public static boolean overlaySnap(Context c) { return sp(c).getBoolean("ovSnap", true); }
    public static boolean overlayHidden(Context c) { return sp(c).getBoolean("ovHidden", false); }
    public static int overlayX(Context c) { return sp(c).getInt("ovX", -1); }
    public static int overlayY(Context c) { return sp(c).getInt("ovY", -1); }
    public static void setInt(Context c, String k, int v) { sp(c).edit().putInt(k, v).apply(); }
    public static void setOverlayPos(Context c, int x, int y) {
        sp(c).edit().putInt("ovX", x).putInt("ovY", y).apply();
    }

    // ---- ADB console settings ----
    public static String adbHost(Context c) { return sp(c).getString("adbHost", "127.0.0.1"); }
    public static int adbPort(Context c) { return sp(c).getInt("adbPort", 5555); }
    public static boolean logcatCapture(Context c) { return sp(c).getBoolean("logcatCapture", true); }
    public static void setString(Context c, String k, String v) {
        sp(c).edit().putString(k, v == null ? "" : v).apply();
    }
}
