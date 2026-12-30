package com.defha.pageinspector;

import java.util.HashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure ADB-equivalent generation (JVM-testable, no Android imports).
 *
 * Honesty contract: a command is generated ONLY from something actually
 * observed (a page transition, or an element with real screen bounds).
 * When the data cannot support a command (focus/selection/marker/pause,
 * a scroll without delta, a click whose bounds were not captured) the
 * result is an Arabic explanatory comment and NO invented command.
 */
public final class Adb {
    private Adb() {}

    /** Sleep cap in replay scripts: long real gaps do not stall replay. */
    public static final long MAX_SLEEP_MS = 10000;

    public static boolean hasBounds(int l, int t, int r, int b) {
        return r > l && b > t;
    }
    public static int centerX(int l, int r) { return (l + r) / 2; }
    public static int centerY(int t, int b) { return (t + b) / 2; }

    /** Equivalent command for one observed event, or "" when none is honest. */
    public static String forEvent(int type, String pkg, String cls,
                                  int bl, int bt, int br, int bb,
                                  int scrollDx, int scrollDy) {
        switch (type) {
            case Events.T_WINDOW_STATE:
                if (CodeGen.nz(pkg).isEmpty() || CodeGen.nz(cls).isEmpty()) return "";
                return CodeGen.adbCommand(pkg, cls);
            case Events.T_CLICKED:
                if (!hasBounds(bl, bt, br, bb)) return "";
                return "adb shell input tap " + centerX(bl, br) + " " + centerY(bt, bb);
            case Events.T_LONG_CLICKED:
                if (!hasBounds(bl, bt, br, bb)) return "";
                return "adb shell input swipe " + centerX(bl, br) + " " + centerY(bt, bb)
                        + " " + centerX(bl, br) + " " + centerY(bt, bb) + " 600";
            case Events.T_SCROLLED: {
                if (!hasBounds(bl, bt, br, bb)) return "";
                if (scrollDx == 0 && scrollDy == 0) return "";
                int cx = centerX(bl, br), cy = centerY(bt, bb);
                // Content scrolled by (dx,dy) => the finger swiped the other
                // way. Approximate replay of the same scroll distance.
                int x2 = clamp(cx - scrollDx, bl + 4, br - 4);
                int y2 = clamp(cy - scrollDy, bt + 4, bb - 4);
                if (x2 == cx && y2 == cy) return "";
                return "adb shell input swipe " + cx + " " + cy + " " + x2 + " " + y2 + " 300";
            }
            default:
                return "";
        }
    }

    static int clamp(int v, int lo, int hi) {
        if (hi < lo) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    /** Arabic explanation when there is no honest command ("" when there is one). */
    public static String commentForEvent(int type, int bl, int bt, int br, int bb,
                                         int scrollDx, int scrollDy) {
        switch (type) {
            case Events.T_CLICKED:
            case Events.T_LONG_CLICKED:
                return hasBounds(bl, bt, br, bb) ? ""
                        : "لا أمر ADB: حدود العنصر لم تُلتقط لهذه الضغطة (بيانات قديمة أو عنصر بلا حدود ظاهرة)";
            case Events.T_SCROLLED:
                if (!hasBounds(bl, bt, br, bb))
                    return "لا أمر ADB: حدود منطقة التمرير لم تُلتقط";
                return (scrollDx == 0 && scrollDy == 0)
                        ? "لا أمر ADB: حدث تمرير بلا مقدار/اتجاه مبلغ عنه — لا نخترع مسافة"
                        : "";
            case Events.T_FOCUSED:
                return "تركيز على عنصر — لا أمر ADB مكافئ مباشر (التركيز نتيجة تنقّل، ليس فعل إدخال)";
            case Events.T_SELECTED:
                return "اختيار عنصر — لا أمر ADB مكافئ مباشر";
            case Events.T_TEXT_CHANGED:
                return "كتابة في حقل — لا نسجّل النص أبدًا، فلا أمر input text";
            case Events.T_WINDOW_CONTENT:
                return "تغيّر محتوى الشاشة — ملاحظة فقط، لا أمر مكافئ";
            default:
                if (Events.isDevice(type))
                    return "حدث جهاز مرصود — لا أمر ADB يعيد إنتاجه (يحدث من النظام نفسه)";
                return "لا أمر ADB مكافئ لهذا الحدث";
        }
    }

    public static String forEv(Events.Ev e) {
        if (e == null) return "";
        return forEvent(e.type, e.pkg, e.cls, e.bl, e.bt, e.br, e.bb, e.scrollDx, e.scrollDy);
    }
    public static String commentForEv(Events.Ev e) {
        if (e == null) return "";
        return commentForEvent(e.type, e.bl, e.bt, e.br, e.bb, e.scrollDx, e.scrollDy);
    }

    /** Equivalent command for one session item, or "" when none is honest. */
    public static String forItem(Sessions.Item it) {
        if (it == null) return "";
        switch (it.kind) {
            case Sessions.K_PAGE:
                if (it.pkg.isEmpty() || it.cls.isEmpty()) return "";
                return CodeGen.adbCommand(it.pkg, it.cls);
            case Sessions.K_EVENT:
                return forEvent(it.type, it.pkg, it.cls, it.bl, it.bt, it.br, it.bb,
                        it.scrollDx, it.scrollDy);
            case Sessions.K_ADBCMD:
                return it.label.isEmpty() ? "" : "adb shell " + it.label;
            default:
                return "";
        }
    }
    public static String commentForItem(Sessions.Item it) {
        if (it == null) return "";
        switch (it.kind) {
            case Sessions.K_PAGE:
            case Sessions.K_EVENT:
                return it.kind == Sessions.K_PAGE ? ""
                        : commentForEvent(it.type, it.bl, it.bt, it.br, it.bb,
                                it.scrollDx, it.scrollDy);
            case Sessions.K_MARKER: return "علامة ⚑ وضعها المستخدم — لا أمر مكافئ";
            case Sessions.K_PAUSE: return "إيقاف مؤقت للتسجيل — لا أمر مكافئ";
            case Sessions.K_RESUME: return "استئناف التسجيل — لا أمر مكافئ";
            case Sessions.K_START: return "بدء التسجيل — لا أمر مكافئ";
            case Sessions.K_END: return "انتهاء التسجيل — لا أمر مكافئ";
            case Sessions.K_EXIT: return "خروج من التطبيق المستهدف — لا أمر مكافئ";
            case Sessions.K_RETURN: return "عودة إلى التطبيق المستهدف — لا أمر مكافئ";
            case Sessions.K_DEVICE:
                return "حدث جهاز مرصود — لا أمر ADB يعيد إنتاجه (يحدث من النظام نفسه)";
            case Sessions.K_LOGCAT:
                return "سطر logcat مرصود عبر اتصال ADB — لا أمر يعيد إنتاجه";
            case Sessions.K_ADBCMD:
                return "أمر نفّذناه فعليًا عبر ADB — الأمر نفسه مسجل في العنصر";
            default: return "لا أمر ADB مكافئ";
        }
    }

    // ---------- commands we actually executed ----------
    /** One command executed by this app itself, with its real result. */
    public static final class Cmd {
        public long time;
        public String pkg = "", cls = "", command = "", result = "", source = "";
        public String output = "", device = "", tag = "";
        public boolean ok;
        public Cmd() {}
        public Cmd(long t, String pkg, String cls, String command, boolean ok,
                   String result, String source) {
            time = t; this.pkg = CodeGen.nz(pkg); this.cls = CodeGen.nz(cls);
            this.command = CodeGen.nz(command); this.ok = ok;
            this.result = CodeGen.nz(result); this.source = CodeGen.nz(source);
        }
    }

    /** Single-quote a shell argument (for -d URIs etc.). */
    public static String shellQuote(String s) {
        return "'" + CodeGen.nz(s).replace("'", "'\\''") + "'";
    }

    /** adb equivalent of an intent we fired: component, action and/or data. */
    public static String intentCommand(String pkg, String cls, String action, String data) {
        StringBuilder b = new StringBuilder("adb shell am start");
        if (!CodeGen.nz(pkg).isEmpty() && !CodeGen.nz(cls).isEmpty()) {
            String full = cls.startsWith(".") ? pkg + cls : cls;
            b.append(" -n ").append(CodeGen.component(pkg, full));
        } else if (!CodeGen.nz(action).isEmpty()) {
            b.append(" -a ").append(action);
        }
        if (!CodeGen.nz(data).isEmpty()) b.append(" -d ").append(shellQuote(data));
        return b.toString();
    }

    public static String encodeCmd(Cmd c) {
        return c.time + "\t" + c.pkg + "\t" + c.cls + "\t" + CodeGen.escape(c.command)
                + "\t" + (c.ok ? 1 : 0) + "\t" + CodeGen.escape(c.result)
                + "\t" + CodeGen.escape(c.source)
                + "\t" + CodeGen.escape(c.output) + "\t" + CodeGen.escape(c.device)
                + "\t" + CodeGen.escape(c.tag);
    }
    public static Cmd decodeCmd(String line) {
        if (line == null) return null;
        String[] f = line.split("\t", -1);
        if (f.length < 7) return null;
        try {
            Cmd c = new Cmd(Long.parseLong(f[0]), f[1], f[2], CodeGen.unescape(f[3]),
                    "1".equals(f[4]), CodeGen.unescape(f[5]), CodeGen.unescape(f[6]));
            if (f.length >= 10) {
                c.output = CodeGen.unescape(f[7]);
                c.device = CodeGen.unescape(f[8]);
                c.tag = CodeGen.unescape(f[9]);
            }
            return c;
        } catch (NumberFormatException e) { return null; }
    }

    // ---------- replay script ----------
    static String scriptComment(String s) {
        return "# " + CodeGen.nz(s).replace("\n", " ").replace("\r", " ");
    }

    /**
     * Replay script (.sh) for a session: adb commands in timeline order with
     * sleep between them from the relative (effective) gaps, capped.
     * Items without an honest command become explanatory comments.
     */
    public static String replayScript(Sessions.Session s) {
        StringBuilder b = new StringBuilder();
        b.append("#!/bin/sh\n");
        b.append(scriptComment("سكريبت إعادة تشغيل — كاشف الصفحة")).append('\n');
        b.append(scriptComment("الجلسة: " + s.name)).append('\n');
        b.append(scriptComment("البدء: " + Sessions.dateTimeStr(s.startedAt)
                + "  المدة الفعلية: " + Sessions.clock(s.effectiveAt(s.lastActivityTime())))).append('\n');
        b.append(scriptComment("تحذير: إحداثيات الضغط لنفس الجهاز والدقة والاتجاه وقت التسجيل فقط؛")).append('\n');
        b.append(scriptComment("على جهاز/دقة/اتجاه آخر قد تضغط أماكن مختلفة.")).append('\n');
        b.append(scriptComment("تحذير: صفحة غير مصدّرة (exported=false) قد يرفضها النظام عند am start.")).append('\n');
        b.append(scriptComment("الفواصل sleep من الزمن النسبي الفعلي وبسقف "
                + (MAX_SLEEP_MS / 1000) + " ثوانٍ للفاصل الواحد.")).append('\n');
        b.append("set -u\n\n");
        long prevEff = -1;
        for (Sessions.Item it : s.items) {
            String cmd = forItem(it);
            StringBuilder head = new StringBuilder();
            head.append(Sessions.rel(it.relEffectiveMs)).append("  ")
                .append(Sessions.itemTitle(it));
            if (!it.pkg.isEmpty()) head.append("  [").append(it.pkg);
            if (!it.cls.isEmpty()) head.append(" / ").append(CodeGen.simpleName(it.cls));
            if (!it.pkg.isEmpty()) head.append(']');
            if (!it.resId.isEmpty())
                head.append("  الاسم البرمجي: ").append(Events.shortResId(it.resId));
            if (it.sw > 0 && it.sh > 0)
                head.append("  شاشة ").append(it.sw).append('x').append(it.sh)
                    .append(it.orient == 2 ? " أفقي" : " عمودي");
            b.append(scriptComment(head.toString())).append('\n');
            if (cmd.isEmpty()) {
                String c = commentForItem(it);
                if (!c.isEmpty()) b.append(scriptComment(c)).append('\n');
                continue;
            }
            if (prevEff >= 0) {
                long gap = it.relEffectiveMs - prevEff;
                if (gap > 0) {
                    long sleepMs = Math.min(gap, MAX_SLEEP_MS);
                    b.append("sleep ").append(String.format(Locale.US, "%.3f", sleepMs / 1000.0));
                    if (gap > MAX_SLEEP_MS)
                        b.append("  ").append(scriptComment("الفاصل الحقيقي "
                                + Sessions.clock(gap) + " — قُصّ للسقف"));
                    b.append('\n');
                }
            }
            b.append(cmd).append('\n');
            prevEff = it.relEffectiveMs;
        }
        b.append("\n").append(scriptComment("انتهى السكريبت")).append('\n');
        return b.toString();
    }

    /** Script from a plain command list (per-app commands section). */
    public static String scriptFromCommands(String title, List<String[]> rows) {
        // rows: {comment, command}
        StringBuilder b = new StringBuilder();
        b.append("#!/bin/sh\n");
        b.append(scriptComment(title)).append('\n');
        b.append(scriptComment("تحذير: إحداثيات الضغط لنفس الجهاز والدقة والاتجاه وقت التسجيل فقط؛")).append('\n');
        b.append(scriptComment("صفحة غير مصدّرة قد يرفضها النظام عند am start.")).append('\n');
        b.append("set -u\n\n");
        for (String[] r : rows) {
            if (r.length > 0 && !CodeGen.nz(r[0]).isEmpty())
                b.append(scriptComment(r[0])).append('\n');
            if (r.length > 1 && !CodeGen.nz(r[1]).isEmpty())
                b.append(r[1]).append('\n');
            else if (r.length > 2 && !CodeGen.nz(r[2]).isEmpty())
                b.append(scriptComment(r[2])).append('\n');
        }
        return b.toString();
    }


    // ---------- executed-command classification ----------
    private static final Pattern PKG_RE =
            Pattern.compile("\\b([a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+)\\b");

    /** Extract the target package from a shell command, or "" if none is clear. */
    public static String targetPackage(String command) {
        String c = CodeGen.nz(command).trim();
        // am start -n pkg/.Activity
        Matcher m = Pattern.compile("-n\\s+([\\w.]+)/").matcher(c);
        if (m.find()) return m.group(1);
        // pm path/uninstall/clear/dump/enable/disable/grant/revoke <pkg>
        m = Pattern.compile("\\bpm\\s+(?:path|uninstall|clear|dump|enable|disable|grant|revoke|hide|unhide|suspend|unsuspend)\\s+(?:--user\\s+\\d+\\s+)?([\\w.]+)").matcher(c);
        if (m.find()) return m.group(1);
        // monkey -p pkg / cmd package ... pkg / appops ... pkg
        m = Pattern.compile("(?:monkey\\s+-p|appops\\s+\\w+)\\s+([\\w.]+)").matcher(c);
        if (m.find() && m.group(1).contains(".")) return m.group(1);
        // dumpsys package/activity ... pkg  |  pidof pkg  |  cmd activity ... pkg
        m = Pattern.compile("(?:dumpsys\\s+(?:package|activity)|pidof)\\s+(?:\\w+\\s+)*?([a-zA-Z][\\w]*(?:\\.[\\w]+)+)\\s*$").matcher(c);
        if (m.find()) return m.group(1);
        // generic: first dotted token that looks like a package and is not a
        // known non-package (settings keys, file paths, actions we know)
        m = PKG_RE.matcher(c);
        while (m.find()) {
            String t = m.group(1);
            if (t.startsWith("android.") || t.startsWith("com.android.shell")) continue;
            if (t.contains(".settings.") || t.endsWith(".apk")) continue;
            return t;
        }
        return "";
    }

    private static final String[] DANGEROUS = {
        "\\brm\\b", "\\breboot\\b", "\\bpoweroff\\b", "\\bshutdown\\b",
        "\\bpm\\s+uninstall\\b", "\\bpm\\s+clear\\b", "\\bpm\\s+disable\\b",
        "\\bsettings\\s+put\\b", "\\bsvc\\b", "\\bkill\\b", "\\bkillall\\b",
        "\\bsetprop\\b", "\\bstop\\b", "\\bstart\\b\\s*$", "\\bwipe\\b",
        "\\bdd\\b\\s+if=", ">\\s*/", "\\bchmod\\b", "\\bchown\\b",
        "\\binput\\s+keyevent\\s+26\\b", "\\bcmd\\s+power\\b",
    };
    /** Arabic reason when a command needs confirmation, else "". */
    public static String dangerousReason(String command) {
        String c = " " + CodeGen.nz(command).trim() + " ";
        for (String pat : DANGEROUS)
            if (Pattern.compile(pat).matcher(c).find())
                return "نمط خطير (" + pat.replace("\\b", "").replace("\\s+", " ")
                        + ") — قد يحذف بيانات أو يغيّر إعدادات أو يعيد تشغيل الجهاز";
        return "";
    }

    /** Truncate command output honestly with a visible marker. */
    public static String capOutput(String out, int maxChars) {
        String s = CodeGen.nz(out);
        if (s.length() <= maxChars) return s;
        return s.substring(0, maxChars) + "\n… [اقتُطعت المخرجات: عُرض أول "
                + maxChars + " حرف من " + s.length() + "]";
    }

    // ---------- logcat ----------
    private static final Pattern LOGCAT_TAG = Pattern.compile(
            "^\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+\\s+\\d+\\s+\\d+\\s+[VDIWEF]\\s+([^:\\s]+)\\s*:\\s*(.*)$");
    private static final String[] LOGCAT_TAGS = {
        "ActivityTaskManager", "ActivityManager", "InputDispatcher",
        "PackageManager", "WindowManager", "am_", "wm_"
    };
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(password|passwd|pwd|token|secret|otp|pin\\s*code|api[_-]?key|authorization)\\s*[:=]\\s*\\S+");

    /** Redact sensitive values from a log line; never keep them. */
    public static String redact(String line) {
        return SENSITIVE.matcher(CodeGen.nz(line)).replaceAll("$1=[محجوب]");
    }
    public static boolean looksSensitive(String line) {
        return SENSITIVE.matcher(CodeGen.nz(line)).find();
    }

    public static final class LogLine {
        public String tag = "", message = "", pkg = "", cls = "";
        public boolean relevant;
    }

    /** Parse one `logcat -v threadtime` line; relevant = activity/input/package. */
    public static LogLine parseLogcat(String line) {
        LogLine out = new LogLine();
        String s = redact(CodeGen.nz(line).trim());
        Matcher m = LOGCAT_TAG.matcher(s);
        String msg = s;
        if (m.matches()) { out.tag = m.group(1); msg = m.group(2); }
        out.message = Events.truncate(msg, 300);
        String hay = out.tag + " " + msg;
        for (String t : LOGCAT_TAGS) if (hay.contains(t)) { out.relevant = true; break; }
        if (!out.relevant && (msg.contains("START u0") || msg.contains("Displayed ")
                || msg.contains("cmp=") || msg.contains("Intent {"))) out.relevant = true;
        // attribute to a package: cmp=pkg/.Cls first, then pkg=, then dotted token
        Matcher cmp = Pattern.compile("cmp=([\\w.]+)/([\\w.$]+)").matcher(msg);
        if (cmp.find()) {
            out.pkg = cmp.group(1);
            String c = cmp.group(2);
            out.cls = c.startsWith(".") ? out.pkg + c : c;
            out.relevant = true;
            return out;
        }
        Matcher pk = Pattern.compile("(?:pkg|package)[=:\\s]+([a-zA-Z][\\w]*(?:\\.[\\w]+)+)").matcher(msg);
        if (pk.find()) { out.pkg = pk.group(1); return out; }
        Matcher disp = Pattern.compile("Displayed\\s+([\\w.]+)/([\\w.$]+)").matcher(msg);
        if (disp.find()) {
            out.pkg = disp.group(1);
            String c = disp.group(2);
            out.cls = c.startsWith(".") ? out.pkg + c : c;
            out.relevant = true;
            return out;
        }
        if (out.relevant) out.pkg = targetPackage(msg);
        return out;
    }

    /** Ready command groups for the console: {group, label, shellCommand}. */
    public static final String[][] PRESETS = {
        {"الصفحة الحالية", "النشاط في المقدمة", "dumpsys activity activities | grep -E 'topResumedActivity|ResumedActivity'"},
        {"الصفحة الحالية", "النافذة المركّزة", "dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp'"},
        {"الصفحة الحالية", "كل الأنشطة", "dumpsys activity activities"},
        {"التطبيقات", "قائمة الحزم", "pm list packages"},
        {"التطبيقات", "حزم الطرف الثالث", "pm list packages -3"},
        {"الإعدادات", "إعدادات آمنة (مثال)", "settings get secure android_id"},
        {"الإعدادات", "كل إعدادات النظام", "settings list system"},
        {"الإدخال", "زر الرجوع", "input keyevent 4"},
        {"الإدخال", "زر الرئيسية", "input keyevent 3"},
        {"الإدخال", "الأخيرة", "input keyevent 187"},
        {"الجهاز", "الموديل والإصدار", "getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk"},
        {"الجهاز", "البطارية", "dumpsys battery"},
        {"السجل", "آخر 100 سطر logcat", "logcat -d -t 100"},
        {"السجل", "أخطاء logcat فقط", "logcat -d -t 200 *:E"},
    };

    // ---------- usage-event dedup ----------
    /**
     * Drops duplicate observations of the same thing from two sources
     * (accessibility + UsageEvents): same key inside the window is a dup.
     */
    public static final class Deduper {
        private final Map<String, Long> last = new HashMap<>();
        private final long windowMs;
        public Deduper(long windowMs) { this.windowMs = windowMs; }
        /** True when this observation is new and should be kept. */
        public synchronized boolean keep(String key, long time) {
            Long prev = last.get(key);
            if (prev != null && time - prev >= 0 && time - prev < windowMs) return false;
            last.put(key, time);
            return true;
        }
        public synchronized void note(String key, long time) { last.put(key, time); }
    }

    // ---------- overlay geometry / auto-hide (pure) ----------
    /** Panel auto-hides after idle seconds; never while confirming stop. */
    public static boolean autoHideDue(long lastTouchMs, long nowMs, int idleSeconds,
                                      boolean panelOpen, boolean confirming) {
        if (!panelOpen || confirming || idleSeconds <= 0) return false;
        return nowMs - lastTouchMs >= idleSeconds * 1000L;
    }
    /** Clamp a position so at least {@code keepVisible} px of the view stays on screen. */
    public static int clampPos(int pos, int viewSize, int screenSize, int keepVisible) {
        int min = -(viewSize - keepVisible);
        int max = screenSize - keepVisible;
        if (max < min) return min;
        return Math.max(min, Math.min(max, pos));
    }
    /**
     * Snap x to the nearest edge, half-hidden: only keepVisible px shows.
     * Returns the snapped x. When snapping is off the clamped x is returned.
     */
    public static int snapX(int x, int viewSize, int screenW, int keepVisible, boolean snap) {
        int clamped = clampPos(x, viewSize, screenW, keepVisible);
        if (!snap) return clamped;
        int center = x + viewSize / 2;
        return center <= screenW / 2 ? -(viewSize - keepVisible) : screenW - keepVisible;
    }
    /** Bubble diameter dp for the size setting (0 small, 1 medium). */
    public static int bubbleDp(int sizeSetting) { return sizeSetting == 1 ? 54 : 44; }
    /** Bubble alpha 0..1 for the transparency setting (0 light, 1 medium, 2 solid). */
    public static float bubbleAlpha(int alphaSetting) {
        switch (alphaSetting) {
            case 0: return 0.55f;
            case 2: return 1.0f;
            default: return 0.8f;
        }
    }
}
