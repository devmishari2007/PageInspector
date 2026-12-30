package com.defha.pageinspector;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure recording-session logic (JVM-testable, no Android imports).
 *
 * A session is one ordered timeline: page transitions + interaction events +
 * markers + pause/resume separators + scope exit/return notes. Typed text and
 * password content never reach this class (Events.safeLabel gates them first).
 *
 * On-disk format (append-only, crash-safe — see Recorder):
 *   H \t id \t startedAt \t scope \t targetPkg \t esc(name) \t esc(targetLabel)
 *   I \t time \t relTotalMs \t relEffectiveMs \t kind \t type \t pkg \t cls
 *        \t esc(label) \t resId \t elemClass \t esc(note)
 *   M \t time \t key \t esc(value)        (name / truncated)
 * A file without an END item is an unfinished (recoverable) session.
 */
public final class Sessions {
    private Sessions() {}

    public static final int SCOPE_ALL = 0;
    public static final int SCOPE_CURRENT = 1;

    public static final int ST_RECORDING = 1;
    public static final int ST_PAUSED = 2;
    public static final int ST_FINISHED = 3;

    public static final int K_START = 1;
    public static final int K_PAGE = 2;
    public static final int K_EVENT = 3;
    public static final int K_MARKER = 4;
    public static final int K_PAUSE = 5;
    public static final int K_RESUME = 6;
    public static final int K_EXIT = 7;
    public static final int K_RETURN = 8;
    public static final int K_END = 9;
    public static final int K_DEVICE = 10;
    public static final int K_LOGCAT = 11;
    public static final int K_ADBCMD = 12;

    public static final int MAX_ITEMS = 5000;
    public static final int WARN_ITEMS = 4500;
    public static final long CONTENT_THROTTLE_MS = 1500;

    public static final class Item {
        public long time, relTotalMs, relEffectiveMs;
        public int kind, type;
        public String pkg = "", cls = "", label = "", resId = "", elemClass = "", note = "";
        // Element bounds + display at capture (0 unknown, e.g. v1.1 records).
        public int bl, bt, br, bb, sw, sh, orient, scrollDx, scrollDy;
        public Item() {}
        Item(long time, long relTotal, long relEff, int kind, int type,
             String pkg, String cls, String label, String resId, String elemClass, String note) {
            this.time = time; this.relTotalMs = relTotal; this.relEffectiveMs = relEff;
            this.kind = kind; this.type = type;
            this.pkg = CodeGen.nz(pkg); this.cls = CodeGen.nz(cls);
            this.label = CodeGen.nz(label); this.resId = CodeGen.nz(resId);
            this.elemClass = CodeGen.nz(elemClass); this.note = CodeGen.nz(note);
        }
    }

    public static final class Session {
        public String id = "", name = "", targetPkg = "", targetLabel = "";
        public long startedAt, endedAt, pauseStartedAt, accumulatedPauseMs;
        public int scope = SCOPE_ALL, state = ST_RECORDING;
        public boolean truncated, inTarget = true;
        public final List<Item> items = new ArrayList<>();
        /** Set when a page/event was refused because the cap was reached. */
        public transient boolean capJustHit;

        public boolean isActive() { return state == ST_RECORDING || state == ST_PAUSED; }
        public boolean isPaused() { return state == ST_PAUSED; }
        public boolean nearCap() { return items.size() >= WARN_ITEMS; }
        public boolean atCap() { return items.size() >= MAX_ITEMS; }

        public long totalAt(long now) {
            long end = state == ST_FINISHED && endedAt > 0 ? endedAt : now;
            return Math.max(0, end - startedAt);
        }
        /** Recording time excluding pauses (a live pause is excluded too). */
        public long effectiveAt(long now) {
            long end = state == ST_FINISHED && endedAt > 0 ? endedAt : now;
            long pause = accumulatedPauseMs;
            if (state == ST_PAUSED && pauseStartedAt > 0) pause += Math.max(0, end - pauseStartedAt);
            return Math.max(0, (end - startedAt) - pause);
        }
        public long lastActivityTime() {
            long t = startedAt;
            for (Item it : items) if (it.time > t) t = it.time;
            return t;
        }
        public int countKind(int kind) {
            int n = 0; for (Item it : items) if (it.kind == kind) n++; return n;
        }
        public int pageCount() { return countKind(K_PAGE); }
        public int eventCount() { return countKind(K_EVENT); }
        public int markerCount() { return countKind(K_MARKER); }
        public int clickCount() {
            int n = 0;
            for (Item it : items)
                if (it.kind == K_EVENT && (it.type == Events.T_CLICKED
                        || it.type == Events.T_LONG_CLICKED)) n++;
            return n;
        }

        private Item newItem(long now, int kind, int type, String pkg, String cls,
                             String label, String resId, String elemClass, String note) {
            Item it = new Item(now, Math.max(0, now - startedAt), effectiveAt(now),
                    kind, type, pkg, cls, label, resId, elemClass, note);
            items.add(it);
            return it;
        }
        /** Cap applies to page/event items only; markers and separators always fit. */
        private boolean capBlocks(int kind) {
            if ((kind == K_PAGE || kind == K_EVENT) && atCap()) {
                truncated = true; capJustHit = true; return true;
            }
            return false;
        }

        public Item startItem(long now, String pkg, String cls) {
            return newItem(now, K_START, 0, pkg, cls, "", "", "",
                    scope == SCOPE_CURRENT ? "النطاق: التطبيق الحالي فقط" : "النطاق: كل التطبيقات");
        }

        /**
         * Record a page transition. Scope CURRENT: leaving the target package
         * records one EXIT note and other apps' pages are not recorded;
         * coming back records RETURN + the page. Consecutive duplicates merge.
         */
        public List<Item> addPage(long now, String pkg, String cls, String note) {
            List<Item> out = new ArrayList<>();
            if (state != ST_RECORDING) return out;
            pkg = CodeGen.nz(pkg); cls = CodeGen.nz(cls);
            if (scope == SCOPE_CURRENT && !targetPkg.isEmpty() && !targetPkg.equals(pkg)) {
                if (inTarget) {
                    inTarget = false;
                    out.add(newItem(now, K_EXIT, 0, pkg, cls, "", "", "",
                            "خروج من التطبيق المستهدف إلى " + pkg));
                }
                return out;
            }
            if (scope == SCOPE_CURRENT && !inTarget) {
                inTarget = true;
                out.add(newItem(now, K_RETURN, 0, pkg, cls, "", "", "", "عودة إلى التطبيق المستهدف"));
            }
            // consecutive duplicate page (same pkg+cls as last PAGE item) merges
            for (int i = items.size() - 1; i >= 0; i--) {
                Item last = items.get(i);
                if (last.kind == K_PAGE) {
                    if (last.pkg.equals(pkg) && last.cls.equals(cls)) return out;
                    break;
                }
                if (last.kind == K_EXIT || last.kind == K_RETURN) break;
            }
            if (capBlocks(K_PAGE)) return out;
            out.add(newItem(now, K_PAGE, 0, pkg, cls, "", "", "", note));
            return out;
        }

        /** Record an interaction event. Returns the item or null (paused/scope/throttle/cap). */
        public Item addEvent(long now, int type, String pkg, String cls,
                             String label, String resId, String elemClass) {
            if (state != ST_RECORDING) return null;
            pkg = CodeGen.nz(pkg);
            if (scope == SCOPE_CURRENT && !targetPkg.isEmpty() && !targetPkg.equals(pkg)) return null;
            if (type == Events.T_WINDOW_CONTENT || type == Events.T_TEXT_CHANGED) {
                for (int i = items.size() - 1; i >= 0; i--) {
                    Item last = items.get(i);
                    if (last.kind == K_EVENT && last.type == type && last.pkg.equals(pkg)) {
                        if (now - last.time < CONTENT_THROTTLE_MS) return null;
                        break;
                    }
                }
            }
            if (capBlocks(K_EVENT)) return null;
            return newItem(now, K_EVENT, type, pkg, cls, label, resId, elemClass, "");
        }

        /** Same, carrying element bounds/screen/scroll for the ADB equivalent. */
        public Item addEvent(long now, int type, String pkg, String cls,
                             String label, String resId, String elemClass,
                             int bl, int bt, int br, int bb,
                             int sw, int sh, int orient, int scrollDx, int scrollDy) {
            Item it = addEvent(now, type, pkg, cls, label, resId, elemClass);
            if (it != null) {
                it.bl = bl; it.bt = bt; it.br = br; it.bb = bb;
                it.sw = sw; it.sh = sh; it.orient = orient;
                it.scrollDx = scrollDx; it.scrollDy = scrollDy;
            }
            return it;
        }

        /**
         * Device event (screen on/off/unlock, package install/remove/update,
         * UsageEvents). Scope CURRENT keeps screen events (no package) and
         * the target's own, excludes other apps'.
         */
        public Item addDevice(long now, int devType, String pkg, String cls, String note) {
            if (state != ST_RECORDING) return null;
            pkg = CodeGen.nz(pkg);
            if (scope == SCOPE_CURRENT && !targetPkg.isEmpty()
                    && !pkg.isEmpty() && !targetPkg.equals(pkg)) return null;
            if (capBlocks(K_EVENT)) return null;
            return newItem(now, K_DEVICE, devType, pkg, cls, "", "", "", note);
        }

        /** A logcat line captured over our own ADB connection during the session. */
        public Item addLogcat(long now, String pkg, String cls, String line) {
            if (state != ST_RECORDING) return null;
            pkg = CodeGen.nz(pkg);
            if (scope == SCOPE_CURRENT && !targetPkg.isEmpty()
                    && !pkg.isEmpty() && !targetPkg.equals(pkg)) return null;
            if (capBlocks(K_EVENT)) return null;
            return newItem(now, K_LOGCAT, 0, pkg, cls, "", "", "",
                    Events.truncate(Adb.redact(line), 300));
        }

        /** A command WE executed over ADB during the session, with its result. */
        public Item addAdbCommand(long now, String pkg, String command, String resultNote) {
            if (!isActive()) return null;
            return newItem(now, K_ADBCMD, 0, pkg, "", command, "", "",
                    Events.truncate(resultNote, 300));
        }

        public Item marker(long now, String pkg, String cls) {
            if (!isActive()) return null;
            return newItem(now, K_MARKER, 0, pkg, cls, "", "", "",
                    "علامة " + (markerCount() + 1));
        }

        public Item pause(long now) {
            if (state != ST_RECORDING) return null;
            Item it = newItem(now, K_PAUSE, 0, "", "", "", "", "", "إيقاف مؤقت");
            state = ST_PAUSED; pauseStartedAt = now;
            return it;
        }

        public Item resume(long now) {
            if (state != ST_PAUSED) return null;
            long dur = Math.max(0, now - pauseStartedAt);
            accumulatedPauseMs += dur;
            state = ST_RECORDING; pauseStartedAt = 0;
            return newItem(now, K_RESUME, 0, "", "", "", "", "", String.valueOf(dur));
        }

        public Item end(long now) {
            if (state == ST_FINISHED) return null;
            if (state == ST_PAUSED && pauseStartedAt > 0)
                accumulatedPauseMs += Math.max(0, now - pauseStartedAt);
            state = ST_FINISHED; endedAt = now; pauseStartedAt = 0;
            return newItem(now, K_END, 0, "", "", "", "", "", "انتهى التسجيل");
        }

        /**
         * Recovery after the process died mid-recording: insert a PAUSE item
         * backdated to the last recorded activity, so the dead gap counts as
         * paused time (excluded from effective duration), never as recording.
         */
        public Item recoverPause() {
            if (state != ST_RECORDING) return null;
            long at = lastActivityTime();
            Item it = newItem(at, K_PAUSE, 0, "", "", "", "", "",
                    "انقطع التسجيل هنا (أُغلق التطبيق أو أُعيد تشغيل الهاتف) — استُرجعت الجلسة");
            state = ST_PAUSED; pauseStartedAt = at;
            return it;
        }
    }

    public static Session create(String id, long now, int scope,
                                 String targetPkg, String targetLabel) {
        Session s = new Session();
        s.id = CodeGen.nz(id); s.startedAt = now; s.scope = scope;
        s.targetPkg = CodeGen.nz(targetPkg); s.targetLabel = CodeGen.nz(targetLabel);
        s.name = autoName(scope == SCOPE_CURRENT ? targetLabel : "", now);
        s.state = ST_RECORDING; s.inTarget = true;
        return s;
    }

    public static String autoName(String appLabel, long startedAt) {
        String base = CodeGen.nz(appLabel).trim();
        if (base.isEmpty()) base = "جلسة تسجيل";
        return base + " — " + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                .format(new Date(startedAt));
    }

    // ---------- formatting ----------
    /** mm:ss, or h:mm:ss past an hour. */
    public static String clock(long ms) {
        long sec = Math.max(0, ms) / 1000;
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }
    public static String rel(long ms) { return "+" + clock(ms); }
    public static String timeStr(long t) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(t));
    }
    public static String dateTimeStr(long t) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(t));
    }

    public static String kindNameAr(Item it) {
        switch (it.kind) {
            case K_START: return "بدء التسجيل";
            case K_PAGE: return "صفحة";
            case K_EVENT: return Events.typeNameAr(it.type);
            case K_MARKER: return "علامة";
            case K_PAUSE: return "إيقاف مؤقت";
            case K_RESUME: return "استئناف";
            case K_EXIT: return "خروج من المستهدف";
            case K_RETURN: return "عودة للمستهدف";
            case K_END: return "انتهاء التسجيل";
            case K_DEVICE: return Events.typeNameAr(it.type);
            case K_LOGCAT: return "سجل نظام (logcat)";
            case K_ADBCMD: return "أمر ADB منفّذ";
            default: return "عنصر";
        }
    }
    public static String kindKey(Item it) {
        switch (it.kind) {
            case K_START: return "start";
            case K_PAGE: return "page";
            case K_EVENT: return "event";
            case K_MARKER: return "marker";
            case K_PAUSE: return "pause";
            case K_RESUME: return "resume";
            case K_EXIT: return "exit";
            case K_RETURN: return "return";
            case K_END: return "end";
            case K_DEVICE: return "device";
            case K_LOGCAT: return "logcat";
            case K_ADBCMD: return "adb_command";
            default: return "item";
        }
    }

    /** One-line title for timeline rows / export. */
    public static String itemTitle(Item it) {
        switch (it.kind) {
            case K_PAGE: return CodeGen.simpleName(it.cls);
            case K_EVENT: {
                StringBuilder b = new StringBuilder(Events.typeNameAr(it.type));
                if (!it.label.isEmpty()) b.append(": «").append(it.label).append('»');
                else if (!it.resId.isEmpty()) b.append(": ").append(Events.shortResId(it.resId));
                return b.toString();
            }
            case K_MARKER: return "⚑ " + it.note;
            case K_PAUSE: return "❚❚ " + it.note;
            case K_RESUME: {
                long dur = parseLong(it.note);
                return "▶ استئناف" + (dur > 0 ? " (مدة الإيقاف " + clock(dur) + ")" : "");
            }
            case K_START: return "● بدء التسجيل";
            case K_END: return "■ انتهاء التسجيل";
            case K_DEVICE: return Events.typeNameAr(it.type)
                    + (it.note.isEmpty() ? "" : ": " + it.note);
            case K_LOGCAT: return "سجل نظام: " + Events.truncate(it.note, 80);
            case K_ADBCMD: return "أمر ADB: " + Events.truncate(it.label, 80);
            case K_EXIT: return "↗ " + it.note;
            case K_RETURN: return "↩ " + it.note;
            default: return kindNameAr(it);
        }
    }
    static long parseLong(String s) {
        try { return Long.parseLong(CodeGen.nz(s).trim()); } catch (Exception e) { return 0; }
    }

    // ---------- summary ----------
    /** Navigation path: page simple-names in order, consecutive duplicates merged. */
    public static List<String> navPath(Session s) {
        List<String> out = new ArrayList<>();
        for (Item it : s.items) {
            if (it.kind != K_PAGE) continue;
            String n = CodeGen.simpleName(it.cls);
            if (out.isEmpty() || !out.get(out.size() - 1).equals(n)) out.add(n);
        }
        return out;
    }
    public static String navPathText(Session s) {
        List<String> p = navPath(s);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < p.size(); i++) { if (i > 0) b.append(" ← "); b.append(p.get(i)); }
        return b.toString();
    }
    /** Unique pages in first-seen order: rows of {pkg, cls, count}. */
    public static List<String[]> uniquePages(Session s) {
        Map<String, String[]> map = new LinkedHashMap<>();
        for (Item it : s.items) {
            if (it.kind != K_PAGE) continue;
            String key = it.pkg + "\n" + it.cls;
            String[] row = map.get(key);
            if (row == null) map.put(key, new String[]{it.pkg, it.cls, "1"});
            else row[2] = String.valueOf(Integer.parseInt(row[2]) + 1);
        }
        return new ArrayList<>(map.values());
    }
    /** Most-pressed buttons: rows of {label, resId, count}, count desc. */
    public static List<String[]> topButtons(Session s, int limit) {
        Map<String, String[]> map = new LinkedHashMap<>();
        for (Item it : s.items) {
            if (it.kind != K_EVENT) continue;
            if (it.type != Events.T_CLICKED && it.type != Events.T_LONG_CLICKED) continue;
            String key = !it.resId.isEmpty() ? "id:" + it.resId
                    : !it.label.isEmpty() ? "tx:" + it.label : "cls:" + it.elemClass;
            String[] row = map.get(key);
            if (row == null) map.put(key, new String[]{it.label, it.resId, "1", it.elemClass});
            else {
                row[2] = String.valueOf(Integer.parseInt(row[2]) + 1);
                if (row[0].isEmpty()) row[0] = it.label;
            }
        }
        List<String[]> out = new ArrayList<>(map.values());
        Collections.sort(out, (a, b) -> {
            int d = Integer.parseInt(b[2]) - Integer.parseInt(a[2]);
            return d != 0 ? d : a[0].compareTo(b[0]);
        });
        if (limit > 0 && out.size() > limit) out = new ArrayList<>(out.subList(0, limit));
        return out;
    }

    /** mode: 0 all, 1 pages, 2 clicks, 3 markers. Query matches text fields. */
    public static List<Item> filter(Session s, int mode, String query) {
        List<Item> out = new ArrayList<>();
        String q = CodeGen.nz(query).trim().toLowerCase();
        for (Item it : s.items) {
            boolean modeOk;
            switch (mode) {
                case 1: modeOk = it.kind == K_PAGE || it.kind == K_EXIT || it.kind == K_RETURN; break;
                case 2: modeOk = it.kind == K_EVENT && (it.type == Events.T_CLICKED
                        || it.type == Events.T_LONG_CLICKED); break;
                case 3: modeOk = it.kind == K_MARKER; break;
                default: modeOk = true;
            }
            if (!modeOk) continue;
            if (!q.isEmpty()
                    && !it.label.toLowerCase().contains(q)
                    && !it.resId.toLowerCase().contains(q)
                    && !it.pkg.toLowerCase().contains(q)
                    && !it.cls.toLowerCase().contains(q)
                    && !kindNameAr(it).contains(q)
                    && !it.note.toLowerCase().contains(q)) continue;
            out.add(it);
        }
        return out;
    }

    // ---------- codec ----------
    public static String encodeHeader(Session s) {
        return "H\t" + s.id + "\t" + s.startedAt + "\t" + s.scope + "\t" + s.targetPkg
                + "\t" + CodeGen.escape(s.name) + "\t" + CodeGen.escape(s.targetLabel);
    }
    public static String encodeItem(Item it) {
        return "I\t" + it.time + "\t" + it.relTotalMs + "\t" + it.relEffectiveMs
                + "\t" + it.kind + "\t" + it.type + "\t" + it.pkg + "\t" + it.cls
                + "\t" + CodeGen.escape(it.label) + "\t" + it.resId + "\t" + it.elemClass
                + "\t" + CodeGen.escape(it.note)
                + "\t" + it.bl + "\t" + it.bt + "\t" + it.br + "\t" + it.bb
                + "\t" + it.sw + "\t" + it.sh + "\t" + it.orient
                + "\t" + it.scrollDx + "\t" + it.scrollDy;
    }
    public static String encodeMeta(long time, String key, String value) {
        return "M\t" + time + "\t" + key + "\t" + CodeGen.escape(value);
    }

    /** Decode a whole session file. Returns null if the header is missing/corrupt. */
    public static Session decode(String content) {
        if (content == null) return null;
        Session s = null;
        for (String line : content.split("\n")) {
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", -1);
            try {
                if ("H".equals(f[0]) && f.length >= 7) {
                    s = new Session();
                    s.id = f[1]; s.startedAt = Long.parseLong(f[2]);
                    s.scope = Integer.parseInt(f[3]); s.targetPkg = f[4];
                    s.name = CodeGen.unescape(f[5]); s.targetLabel = CodeGen.unescape(f[6]);
                    s.state = ST_RECORDING; s.inTarget = true;
                } else if (s != null && "I".equals(f[0]) && f.length >= 12) {
                    Item it = new Item(Long.parseLong(f[1]), Long.parseLong(f[2]),
                            Long.parseLong(f[3]), Integer.parseInt(f[4]), Integer.parseInt(f[5]),
                            f[6], f[7], CodeGen.unescape(f[8]), f[9], f[10],
                            CodeGen.unescape(f[11]));
                    // v1.2 appended bounds/screen/scroll; v1.1 lines stop at
                    // 12 fields and decode with zeros — migration, no loss.
                    if (f.length >= 21) {
                        it.bl = Integer.parseInt(f[12]); it.bt = Integer.parseInt(f[13]);
                        it.br = Integer.parseInt(f[14]); it.bb = Integer.parseInt(f[15]);
                        it.sw = Integer.parseInt(f[16]); it.sh = Integer.parseInt(f[17]);
                        it.orient = Integer.parseInt(f[18]);
                        it.scrollDx = Integer.parseInt(f[19]); it.scrollDy = Integer.parseInt(f[20]);
                    }
                    s.items.add(it);
                    applyDecoded(s, it);
                } else if (s != null && "M".equals(f[0]) && f.length >= 4) {
                    if ("name".equals(f[2])) s.name = CodeGen.unescape(f[3]);
                    else if ("truncated".equals(f[2])) s.truncated = "1".equals(f[3]);
                }
            } catch (NumberFormatException ignored) { /* skip corrupt line, keep the rest */ }
        }
        return s;
    }
    private static void applyDecoded(Session s, Item it) {
        switch (it.kind) {
            case K_PAUSE: s.state = ST_PAUSED; s.pauseStartedAt = it.time; break;
            case K_RESUME:
                s.accumulatedPauseMs += parseLong(it.note);
                s.state = ST_RECORDING; s.pauseStartedAt = 0; break;
            case K_END:
                if (s.state == ST_PAUSED && s.pauseStartedAt > 0)
                    s.accumulatedPauseMs += Math.max(0, it.time - s.pauseStartedAt);
                s.state = ST_FINISHED; s.endedAt = it.time; s.pauseStartedAt = 0; break;
            case K_EXIT: s.inTarget = false; break;
            case K_RETURN: s.inTarget = true; break;
            default: break;
        }
    }
    public static String encodeAll(Session s) {
        StringBuilder b = new StringBuilder(encodeHeader(s)).append('\n');
        for (Item it : s.items) b.append(encodeItem(it)).append('\n');
        if (s.truncated) b.append(encodeMeta(s.lastActivityTime(), "truncated", "1")).append('\n');
        return b.toString();
    }

    // ---------- export ----------
    public static String itemToText(Item it) {
        StringBuilder b = new StringBuilder();
        b.append(rel(it.relEffectiveMs)).append("  (").append(timeStr(it.time)).append(")  ")
         .append(itemTitle(it));
        if (it.kind == K_EVENT) {
            if (!it.resId.isEmpty())
                b.append("\n    الاسم البرمجي: ").append(Events.shortResId(it.resId))
                 .append("  (").append(it.resId).append(')');
            else b.append("\n    لا يوجد اسم برمجي ظاهر لهذا العنصر");
            if (!it.elemClass.isEmpty()) b.append("\n    الكلاس: ").append(it.elemClass);
        }
        if (!it.pkg.isEmpty() && !it.cls.isEmpty())
            b.append("\n    ").append(CodeGen.component(it.pkg, it.cls));
        else if (!it.pkg.isEmpty()) b.append("\n    ").append(it.pkg);
        if (it.kind == K_PAGE && !it.note.isEmpty()) b.append("  (").append(it.note).append(')');
        String cmd = Adb.forItem(it);
        if (!cmd.isEmpty()) b.append("\n    ").append(cmd);
        else {
            String c = Adb.commentForItem(it);
            if (!c.isEmpty()) b.append("\n    # ").append(c);
        }
        if (it.sw > 0 && it.sh > 0)
            b.append("\n    شاشة ").append(it.sw).append('x').append(it.sh)
             .append(it.orient == 2 ? " أفقي" : " عمودي");
        return b.toString();
    }

    public static String exportText(Session s, long now) {
        StringBuilder b = new StringBuilder();
        b.append("جلسة تسجيل — كاشف الصفحة\n");
        b.append("الاسم: ").append(s.name).append('\n');
        b.append("البدء: ").append(dateTimeStr(s.startedAt));
        if (s.endedAt > 0) b.append("   الانتهاء: ").append(dateTimeStr(s.endedAt));
        else b.append("   (غير منتهية)");
        b.append('\n');
        b.append("النطاق: ").append(s.scope == SCOPE_CURRENT
                ? "التطبيق الحالي فقط (" + (s.targetLabel.isEmpty() ? s.targetPkg : s.targetLabel)
                        + " — " + s.targetPkg + ")"
                : "كل التطبيقات").append('\n');
        b.append("المدة الفعلية (بدون الإيقافات): ").append(clock(s.effectiveAt(now)))
         .append("   المدة الكلية: ").append(clock(s.totalAt(now))).append('\n');
        b.append("صفحات: ").append(s.pageCount()).append("   أحداث: ").append(s.eventCount())
         .append("   ضغطات: ").append(s.clickCount()).append("   علامات: ").append(s.markerCount());
        if (s.truncated) b.append("\nتنبيه: بلغت الجلسة الحد الأقصى (").append(MAX_ITEMS)
                .append(" عنصر) فتوقّف تسجيل عناصر جديدة — لم يُحذف شيء.");
        b.append("\n\nمسار التنقّل:\n").append(navPathText(s).isEmpty() ? "(لا صفحات)" : navPathText(s));
        b.append("\n\nالصفحات الفريدة:\n");
        for (String[] r : uniquePages(s)) {
            b.append("• ").append(CodeGen.component(r[0], r[1]))
             .append("  (×").append(r[2]).append(")\n  ")
             .append(CodeGen.kotlinCode(r[0], r[1]).replace("\n", "\n  ")).append('\n');
        }
        b.append("\nأكثر الأزرار ضغطًا:\n");
        List<String[]> top = topButtons(s, 20);
        if (top.isEmpty()) b.append("(لا ضغطات)\n");
        for (String[] r : top) {
            b.append("• ×").append(r[2]).append("  ");
            if (!r[0].isEmpty()) b.append('«').append(r[0]).append("»  ");
            if (!r[1].isEmpty()) b.append(Events.shortResId(r[1])).append("  (").append(r[1]).append(')');
            else b.append("لا يوجد اسم برمجي ظاهر لهذا العنصر");
            b.append('\n');
        }
        b.append("\nالخط الزمني:\n");
        for (Item it : s.items) b.append(itemToText(it)).append('\n');
        return b.toString();
    }

    static String escJson(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < CodeGen.nz(s).length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.toString();
    }
    private static String jq(String s) { return "\"" + escJson(s) + "\""; }

    /**
     * JSON export, schemaVersion 1:
     * {schemaVersion, app, exportedAt, session:{id,name,startedAt,endedAt,finished,
     *  scope:"all"|"current", targetPackage, targetLabel, effectiveMs, totalMs,
     *  truncated, counters:{pages,events,clicks,markers,items}},
     *  summary:{navigationPath:[pageSimpleName...],
     *   uniquePages:[{package,page,component,count,kotlin}],
     *   topButtons:[{label,resourceId,resourceIdShort,count}]},
     *  items:[{time, relTotalMs, relEffectiveMs, kind, type, typeAr, package, page,
     *   label, resourceId, resourceIdShort, elementClass, note, adbCommand,
 *   bounds:[l,t,r,b], screen:[w,h,orientation]}]}  (v1.2 additive fields)
     * All times are epoch milliseconds; rel* are offsets from session start
     * (relEffectiveMs excludes paused periods).
     */
    public static String exportJson(Session s, long now) {
        StringBuilder b = new StringBuilder();
        b.append("{\n  \"schemaVersion\": 1,\n  \"app\": \"PageInspector\",\n");
        b.append("  \"exportedAt\": ").append(now).append(",\n");
        b.append("  \"session\": {\n");
        b.append("    \"id\": ").append(jq(s.id)).append(",\n");
        b.append("    \"name\": ").append(jq(s.name)).append(",\n");
        b.append("    \"startedAt\": ").append(s.startedAt).append(",\n");
        b.append("    \"endedAt\": ").append(s.endedAt).append(",\n");
        b.append("    \"finished\": ").append(s.state == ST_FINISHED).append(",\n");
        b.append("    \"scope\": ").append(jq(s.scope == SCOPE_CURRENT ? "current" : "all")).append(",\n");
        b.append("    \"targetPackage\": ").append(jq(s.targetPkg)).append(",\n");
        b.append("    \"targetLabel\": ").append(jq(s.targetLabel)).append(",\n");
        b.append("    \"effectiveMs\": ").append(s.effectiveAt(now)).append(",\n");
        b.append("    \"totalMs\": ").append(s.totalAt(now)).append(",\n");
        b.append("    \"truncated\": ").append(s.truncated).append(",\n");
        b.append("    \"counters\": {\"pages\": ").append(s.pageCount())
         .append(", \"events\": ").append(s.eventCount())
         .append(", \"clicks\": ").append(s.clickCount())
         .append(", \"markers\": ").append(s.markerCount())
         .append(", \"items\": ").append(s.items.size()).append("}\n  },\n");
        b.append("  \"summary\": {\n    \"navigationPath\": [");
        List<String> path = navPath(s);
        for (int i = 0; i < path.size(); i++) { if (i > 0) b.append(", "); b.append(jq(path.get(i))); }
        b.append("],\n    \"uniquePages\": [");
        List<String[]> uniq = uniquePages(s);
        for (int i = 0; i < uniq.size(); i++) {
            String[] r = uniq.get(i);
            if (i > 0) b.append(", ");
            b.append("{\"package\": ").append(jq(r[0]))
             .append(", \"page\": ").append(jq(r[1]))
             .append(", \"component\": ").append(jq(CodeGen.component(r[0], r[1])))
             .append(", \"count\": ").append(r[2])
             .append(", \"kotlin\": ").append(jq(CodeGen.kotlinCode(r[0], r[1]))).append('}');
        }
        b.append("],\n    \"topButtons\": [");
        List<String[]> top = topButtons(s, 20);
        for (int i = 0; i < top.size(); i++) {
            String[] r = top.get(i);
            if (i > 0) b.append(", ");
            b.append("{\"label\": ").append(jq(r[0]))
             .append(", \"resourceId\": ").append(jq(r[1]))
             .append(", \"resourceIdShort\": ").append(jq(Events.shortResId(r[1])))
             .append(", \"count\": ").append(r[2]).append('}');
        }
        b.append("]\n  },\n  \"items\": [");
        for (int i = 0; i < s.items.size(); i++) {
            Item it = s.items.get(i);
            if (i > 0) b.append(',');
            b.append("\n    {\"time\": ").append(it.time)
             .append(", \"relTotalMs\": ").append(it.relTotalMs)
             .append(", \"relEffectiveMs\": ").append(it.relEffectiveMs)
             .append(", \"kind\": ").append(jq(kindKey(it)))
             .append(", \"type\": ").append(it.type)
             .append(", \"typeAr\": ").append(jq(kindNameAr(it)))
             .append(", \"package\": ").append(jq(it.pkg))
             .append(", \"page\": ").append(jq(it.cls))
             .append(", \"label\": ").append(jq(it.label))
             .append(", \"resourceId\": ").append(jq(it.resId))
             .append(", \"resourceIdShort\": ").append(jq(Events.shortResId(it.resId)))
             .append(", \"elementClass\": ").append(jq(it.elemClass))
             .append(", \"note\": ").append(jq(it.note))
             .append(", \"adbCommand\": ").append(jq(Adb.forItem(it)))
             .append(", \"bounds\": [").append(it.bl).append(", ").append(it.bt)
             .append(", ").append(it.br).append(", ").append(it.bb).append("]")
             .append(", \"screen\": [").append(it.sw).append(", ").append(it.sh)
             .append(", ").append(it.orient).append("]}");
        }
        b.append("\n  ]\n}\n");
        return b.toString();
    }
}
