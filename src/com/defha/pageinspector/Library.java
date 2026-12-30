package com.defha.pageinspector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure per-app organization of everything recorded (JVM-testable).
 *
 * The log is distributed by app: page history + general events + recording
 * sessions + commands we executed are merged, deduplicated across sources
 * (the same page/click recorded generally and inside a session counts
 * once), and grouped under their package. v1.0/v1.1 records decode through
 * the old codecs and land here unchanged — that is the migration.
 */
public final class Library {
    private Library() {}

    public static final class Entry {
        public long time;
        public String pkg = "", cls = "", title = "", detail = "", command = "",
                comment = "", sessionId = "", sessionName = "", resId = "", label = "";
        public int type;          // Events type, or 0 for page/command rows
        public boolean isPage, isClick, isCommand, isDevice, isLogcat;
    }

    public static final class AppAgg {
        public String pkg = "";
        public int pages, clicks, events, sessions, commands;
        public long lastActivity;
        public final List<Entry> entries = new ArrayList<>(); // newest first
        public final Map<String, Integer> pageCounts = new LinkedHashMap<>();
        public final Map<String, String[]> buttonCounts = new LinkedHashMap<>(); // key->{label,resId,count}
        public final List<String> sessionIds = new ArrayList<>();

        public int activityScore() { return pages + clicks + events + commands; }
    }

    private static AppAgg agg(Map<String, AppAgg> map, String pkg) {
        if (pkg == null || pkg.isEmpty()) pkg = "(الجهاز)";
        AppAgg a = map.get(pkg);
        if (a == null) { a = new AppAgg(); a.pkg = pkg; map.put(pkg, a); }
        return a;
    }

    /** Dedup key: same observation from general log and a session. */
    private static String dedupKey(long time, String pkg, String cls, int type, String resId) {
        // 2-second buckets: general + session copies share the same ms in
        // practice; bucketing also absorbs tiny clock differences.
        return (time / 2000) + "|" + pkg + "|" + cls + "|" + type + "|" + resId;
    }

    public static Map<String, AppAgg> build(List<CodeGen.Page> history,
                                            List<Events.Ev> events,
                                            List<Sessions.Session> sessions,
                                            List<Adb.Cmd> commands) {
        Map<String, AppAgg> map = new LinkedHashMap<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();

        if (history != null) for (CodeGen.Page p : history) {
            if (!p.isActivity) continue;
            String key = dedupKey(p.time, p.pkg, p.cls, Events.T_WINDOW_STATE, "");
            if (seen.put(key, Boolean.TRUE) != null) continue;
            Entry e = new Entry();
            e.time = p.time; e.pkg = p.pkg; e.cls = p.cls; e.isPage = true;
            e.type = Events.T_WINDOW_STATE;
            e.title = "صفحة: " + CodeGen.simpleName(p.cls);
            e.detail = CodeGen.component(p.pkg, p.cls)
                    + (p.exported == 0 ? "  •  غير مصدّرة" : p.exported == 1 ? "  •  مصدّرة" : "");
            e.command = CodeGen.adbCommand(p.pkg, p.cls);
            add(map, e);
        }
        if (events != null) for (Events.Ev ev : events) {
            if (ev.type == Events.T_WINDOW_STATE) continue; // pages come from history/sessions
            String key = dedupKey(ev.time, ev.pkg, ev.cls, ev.type, ev.resId);
            if (seen.put(key, Boolean.TRUE) != null) continue;
            add(map, entryOf(ev, "", ""));
        }
        if (sessions != null) for (Sessions.Session s : sessions) {
            // attribute session to target + every package it touched
            Map<String, Boolean> touched = new LinkedHashMap<>();
            if (!s.targetPkg.isEmpty()) touched.put(s.targetPkg, Boolean.TRUE);
            for (Sessions.Item it : s.items) {
                if (!it.pkg.isEmpty()) touched.put(it.pkg, Boolean.TRUE);
                Entry e = entryOfItem(s, it);
                if (e == null) continue;
                int dedupType = it.kind == Sessions.K_PAGE ? Events.T_WINDOW_STATE : it.type;
                String key = dedupKey(it.time, it.pkg, it.cls, dedupType, it.resId);
                if ((it.kind == Sessions.K_PAGE || it.kind == Sessions.K_EVENT)
                        && seen.put(key, Boolean.TRUE) != null) {
                    // already counted from the general log; still note session
                    continue;
                }
                add(map, e);
            }
            for (String pkg : touched.keySet()) {
                AppAgg a = agg(map, pkg);
                if (!a.sessionIds.contains(s.id)) {
                    a.sessionIds.add(s.id);
                    a.sessions++;
                }
                if (s.startedAt > a.lastActivity) a.lastActivity = s.startedAt;
            }
        }
        if (commands != null) for (Adb.Cmd c : commands) {
            Entry e = new Entry();
            e.time = c.time; e.pkg = c.pkg; e.cls = c.cls; e.isCommand = true;
            e.title = (c.ok ? "أمر منفّذ ✓ " : "أمر منفّذ ✗ ") + c.source;
            e.detail = c.command + (c.result.isEmpty() ? "" : "\n" + c.result)
                    + (c.output.isEmpty() ? "" : "\n" + c.output);
            e.command = c.command;
            e.label = c.tag;
            add(map, e);
        }
        for (AppAgg a : map.values())
            Collections.sort(a.entries, (x, y) -> Long.compare(y.time, x.time));
        return map;
    }

    private static void add(Map<String, AppAgg> map, Entry e) {
        AppAgg a = agg(map, e.pkg);
        a.entries.add(e);
        if (e.time > a.lastActivity) a.lastActivity = e.time;
        if (e.isPage) {
            a.pages++;
            Integer n = a.pageCounts.get(e.cls);
            a.pageCounts.put(e.cls, n == null ? 1 : n + 1);
        } else if (e.isCommand) {
            a.commands++;
        } else {
            a.events++;
            if (e.isClick) {
                a.clicks++;
                String key = !e.resId.isEmpty() ? "id:" + e.resId
                        : !e.label.isEmpty() ? "tx:" + e.label : "t:" + e.title;
                String[] row = a.buttonCounts.get(key);
                if (row == null) a.buttonCounts.put(key, new String[]{e.label, e.resId, "1"});
                else row[2] = String.valueOf(Integer.parseInt(row[2]) + 1);
            }
        }
    }

    public static Entry entryOf(Events.Ev ev, String sessionId, String sessionName) {
        Entry e = new Entry();
        e.time = ev.time; e.pkg = ev.pkg; e.cls = ev.cls; e.type = ev.type;
        e.resId = ev.resId; e.label = ev.label;
        e.isClick = ev.type == Events.T_CLICKED || ev.type == Events.T_LONG_CLICKED;
        e.isDevice = Events.isDevice(ev.type);
        e.title = Events.typeNameAr(ev.type)
                + (ev.label.isEmpty() ? "" : ": «" + ev.label + "»");
        StringBuilder d = new StringBuilder();
        if (!ev.resId.isEmpty())
            d.append("الاسم البرمجي: ").append(Events.shortResId(ev.resId))
             .append("\n").append(ev.resId);
        else if (e.isClick) d.append("لا يوجد اسم برمجي ظاهر لهذا العنصر");
        if (!ev.elemClass.isEmpty()) {
            if (d.length() > 0) d.append('\n');
            d.append("الكلاس: ").append(ev.elemClass);
        }
        if (!ev.pkg.isEmpty() && !ev.cls.isEmpty()) {
            if (d.length() > 0) d.append('\n');
            d.append(CodeGen.component(ev.pkg, ev.cls));
        }
        e.detail = d.toString();
        e.command = Adb.forEv(ev);
        e.comment = Adb.commentForEv(ev);
        e.sessionId = sessionId; e.sessionName = sessionName;
        return e;
    }

    public static Entry entryOfItem(Sessions.Session s, Sessions.Item it) {
        switch (it.kind) {
            case Sessions.K_PAGE: {
                Entry e = new Entry();
                e.time = it.time; e.pkg = it.pkg; e.cls = it.cls; e.isPage = true;
                e.type = Events.T_WINDOW_STATE;
                e.title = "صفحة: " + CodeGen.simpleName(it.cls);
                e.detail = CodeGen.component(it.pkg, it.cls);
                e.command = Adb.forItem(it);
                e.sessionId = s.id; e.sessionName = s.name;
                return e;
            }
            case Sessions.K_EVENT:
            case Sessions.K_DEVICE: {
                Events.Ev ev = new Events.Ev(it.time, it.type, it.pkg, it.cls,
                        it.label, it.resId, it.elemClass);
                ev.bl = it.bl; ev.bt = it.bt; ev.br = it.br; ev.bb = it.bb;
                ev.sw = it.sw; ev.sh = it.sh; ev.orient = it.orient;
                ev.scrollDx = it.scrollDx; ev.scrollDy = it.scrollDy;
                Entry e = entryOf(ev, s.id, s.name);
                if (it.kind == Sessions.K_DEVICE && !it.note.isEmpty())
                    e.title = Events.typeNameAr(it.type) + ": " + it.note;
                return e;
            }
            case Sessions.K_LOGCAT: {
                Entry e = new Entry();
                e.time = it.time; e.pkg = it.pkg; e.cls = it.cls; e.isLogcat = true;
                e.title = "سجل نظام (logcat)";
                e.detail = it.note;
                e.comment = "سطر logcat مرصود عبر اتصال ADB — لا أمر يعيد إنتاجه";
                e.sessionId = s.id; e.sessionName = s.name;
                return e;
            }
            case Sessions.K_ADBCMD: {
                Entry e = new Entry();
                e.time = it.time; e.pkg = it.pkg; e.cls = it.cls; e.isCommand = true;
                e.title = "أمر ADB منفّذ أثناء الجلسة";
                e.detail = it.label + (it.note.isEmpty() ? "" : "\n" + it.note);
                e.command = it.label;
                e.sessionId = s.id; e.sessionName = s.name;
                return e;
            }
            default:
                return null; // markers/pauses/start/end stay in the session view
        }
    }

    /** sort: 0 newest activity first, 1 most activity first. */
    public static List<AppAgg> sorted(Map<String, AppAgg> map, int sort) {
        List<AppAgg> out = new ArrayList<>(map.values());
        Collections.sort(out, (a, b) -> sort == 1
                ? Integer.compare(b.activityScore(), a.activityScore())
                : Long.compare(b.lastActivity, a.lastActivity));
        return out;
    }

    public static List<AppAgg> filter(List<AppAgg> list, String query,
                                      java.util.function.Function<String, String> labelOf,
                                      java.util.function.Function<String, Boolean> isSystem,
                                      int filter) { // 0 all 1 user 2 system
        List<AppAgg> out = new ArrayList<>();
        String q = CodeGen.nz(query).trim().toLowerCase();
        for (AppAgg a : list) {
            boolean sys = isSystem != null && Boolean.TRUE.equals(isSystem.apply(a.pkg));
            if (filter == 1 && sys) continue;
            if (filter == 2 && !sys) continue;
            String label = labelOf == null ? "" : CodeGen.nz(labelOf.apply(a.pkg));
            if (!q.isEmpty() && !a.pkg.toLowerCase().contains(q)
                    && !label.toLowerCase().contains(q)) continue;
            out.add(a);
        }
        return out;
    }

    /** Buttons of one app, most pressed first: {label,resId,count}. */
    public static List<String[]> topButtons(AppAgg a) {
        List<String[]> out = new ArrayList<>(a.buttonCounts.values());
        Collections.sort(out, (x, y) -> Integer.parseInt(y[2]) - Integer.parseInt(x[2]));
        return out;
    }

    /** Command rows for copy-all / script export: {comment, command, noCmdComment}. */
    public static List<String[]> commandRows(AppAgg a) {
        List<Entry> chrono = new ArrayList<>(a.entries);
        Collections.reverse(chrono);
        List<String[]> rows = new ArrayList<>();
        for (Entry e : chrono) {
            String head = Sessions.dateTimeStr(e.time) + "  " + e.title
                    + (e.sessionName.isEmpty() ? "" : "  [جلسة: " + e.sessionName + "]");
            rows.add(new String[]{head, e.command, e.comment});
        }
        return rows;
    }
}
