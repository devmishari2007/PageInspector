package com.defha.pageinspector;

import java.util.ArrayList;
import java.util.List;

/** Pure event classification/formatting (JVM-testable). Types mirror AccessibilityEvent constants. */
public final class Events {
    private Events() {}
    public static final int MAX_EVENTS = 800;
    // AccessibilityEvent type values (stable platform constants)
    public static final int T_CLICKED = 0x00000001;
    public static final int T_LONG_CLICKED = 0x00000002;
    public static final int T_SELECTED = 0x00000004;
    public static final int T_FOCUSED = 0x00000008;
    public static final int T_TEXT_CHANGED = 0x00000010;
    public static final int T_WINDOW_STATE = 0x00000020;
    public static final int T_WINDOW_CONTENT = 0x00000800;
    public static final int T_SCROLLED = 0x00001000;
    // Device events observed via broadcasts / UsageEvents (not accessibility).
    public static final int DEV_SCREEN_ON = 9001;
    public static final int DEV_SCREEN_OFF = 9002;
    public static final int DEV_UNLOCK = 9003;
    public static final int DEV_PKG_ADDED = 9004;
    public static final int DEV_PKG_REMOVED = 9005;
    public static final int DEV_PKG_REPLACED = 9006;
    public static final int DEV_USAGE_RESUME = 9007;
    public static final int DEV_USAGE_PAUSE = 9008;
    public static final int DEV_USAGE_INTERACTION = 9009;
    public static final int DEV_USAGE_SHORTCUT = 9010;
    public static final int DEV_USAGE_CONFIG = 9011;
    public static final int DEV_ADB_DISCONNECT = 9012;

    public static boolean isDevice(int type) { return type >= 9001 && type <= 9012; }

    public static final class Ev {
        public long time; public int type;
        public String pkg = "", cls = "", label = "", resId = "", elemClass = "";
        // Element screen bounds + display size/orientation at capture time
        // (0 when unknown, e.g. records migrated from v1.0/v1.1).
        public int bl, bt, br, bb, sw, sh, orient, scrollDx, scrollDy;
        public Ev() {}
        public Ev(long t, int ty, String p, String c, String l, String r, String ec) {
            time = t; type = ty; pkg = CodeGen.nz(p); cls = CodeGen.nz(c);
            label = CodeGen.nz(l); resId = CodeGen.nz(r); elemClass = CodeGen.nz(ec);
        }
    }

    public static String typeNameAr(int type) {
        switch (type) {
            case T_CLICKED: return "ضغط زر";
            case T_LONG_CLICKED: return "ضغط مطوّل";
            case T_FOCUSED: return "تركيز على عنصر";
            case T_SELECTED: return "اختيار عنصر";
            case T_TEXT_CHANGED: return "كتابة في حقل";
            case T_WINDOW_STATE: return "انتقال صفحة";
            case T_WINDOW_CONTENT: return "تغيّر محتوى الشاشة";
            case T_SCROLLED: return "تمرير";
            case DEV_SCREEN_ON: return "تشغيل الشاشة";
            case DEV_SCREEN_OFF: return "إطفاء الشاشة";
            case DEV_UNLOCK: return "فتح قفل الشاشة";
            case DEV_PKG_ADDED: return "تثبيت تطبيق";
            case DEV_PKG_REMOVED: return "حذف تطبيق";
            case DEV_PKG_REPLACED: return "تحديث تطبيق";
            case DEV_USAGE_RESUME: return "استئناف نشاط (Usage)";
            case DEV_USAGE_PAUSE: return "إيقاف نشاط (Usage)";
            case DEV_USAGE_INTERACTION: return "تفاعل مستخدم (Usage)";
            case DEV_USAGE_SHORTCUT: return "اختصار (Usage)";
            case DEV_USAGE_CONFIG: return "تغيّر إعدادات الجهاز (Usage)";
            case DEV_ADB_DISCONNECT: return "انقطاع اتصال ADB";
            default: return "حدث";
        }
    }

    public static boolean isTracked(int type) {
        return type == T_CLICKED || type == T_LONG_CLICKED || type == T_FOCUSED
            || type == T_SELECTED || type == T_TEXT_CHANGED
            || type == T_WINDOW_STATE || type == T_WINDOW_CONTENT || type == T_SCROLLED;
    }

    /**
     * Privacy gate for element label: password fields and typed text are NEVER kept.
     * Returns the label safe to show/store ("" when it must be hidden).
     */
    public static String safeLabel(int type, boolean isPassword, String text, String contentDesc) {
        if (isPassword) return "";
        if (type == T_TEXT_CHANGED) return ""; // show only «كتابة في حقل», never content
        String t = CodeGen.nz(text).trim();
        if (!t.isEmpty()) return truncate(t, 120);
        return truncate(CodeGen.nz(contentDesc).trim(), 120);
    }

    public static String truncate(String s, int max) {
        s = CodeGen.nz(s).replace('\n', ' ').trim();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    /** One-line summary for the floating third line / live card. */
    public static String summary(Ev e) {
        if (e == null) return "";
        StringBuilder b = new StringBuilder(typeNameAr(e.type));
        if (!e.label.isEmpty()) b.append(": ").append(truncate(e.label, 40));
        else if (!e.resId.isEmpty()) b.append(": ").append(shortResId(e.resId));
        return b.toString();
    }

    public static String shortResId(String resId) {
        String s = CodeGen.nz(resId);
        int i = s.lastIndexOf('/');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    public static String encode(Ev e) {
        return e.time + "\t" + e.type + "\t" + e.pkg + "\t" + e.cls + "\t"
             + CodeGen.escape(e.label) + "\t" + e.resId + "\t" + e.elemClass
             + "\t" + e.bl + "\t" + e.bt + "\t" + e.br + "\t" + e.bb
             + "\t" + e.sw + "\t" + e.sh + "\t" + e.orient
             + "\t" + e.scrollDx + "\t" + e.scrollDy;
    }
    public static Ev decode(String line) {
        if (line == null) return null;
        String[] f = line.split("\t", -1);
        if (f.length < 7) return null;
        try {
            Ev e = new Ev(Long.parseLong(f[0]), Integer.parseInt(f[1]), f[2], f[3],
                    CodeGen.unescape(f[4]), f[5], f[6]);
            // v1.2 appended bounds/screen/scroll; v1.0/v1.1 lines have 7
            // fields and decode with zeros (unknown) — migration, no loss.
            if (f.length >= 16) {
                e.bl = Integer.parseInt(f[7]); e.bt = Integer.parseInt(f[8]);
                e.br = Integer.parseInt(f[9]); e.bb = Integer.parseInt(f[10]);
                e.sw = Integer.parseInt(f[11]); e.sh = Integer.parseInt(f[12]);
                e.orient = Integer.parseInt(f[13]);
                e.scrollDx = Integer.parseInt(f[14]); e.scrollDy = Integer.parseInt(f[15]);
            }
            return e;
        } catch (NumberFormatException ex) { return null; }
    }

    /** Newest-first add with content-change flood throttle: same pkg+type within windowMs is dropped. */
    public static boolean addThrottled(List<Ev> list, Ev e, long windowMs) {
        if (e.type == T_WINDOW_CONTENT || e.type == T_TEXT_CHANGED || e.type == T_SCROLLED) {
            for (Ev old : list) {
                if (old.type == e.type && old.pkg.equals(e.pkg) && e.time - old.time < windowMs) return false;
                break; // only newest matters for flood control
            }
        }
        list.add(0, e);
        while (list.size() > MAX_EVENTS) list.remove(list.size() - 1);
        return true;
    }

    public static String toText(List<Ev> list, java.util.function.Function<Long,String> timeOf) {
        StringBuilder b = new StringBuilder();
        for (Ev e : list) {
            b.append(timeOf.apply(e.time)).append("  ").append(typeNameAr(e.type));
            if (!e.label.isEmpty()) b.append("  «").append(e.label).append('»');
            if (!e.resId.isEmpty()) b.append("  ").append(e.resId);
            if (!e.elemClass.isEmpty()) b.append("  ").append(CodeGen.simpleName(e.elemClass));
            b.append("  ").append(CodeGen.component(e.pkg, e.cls)).append('\n');
            String cmd = Adb.forEv(e);
            if (!cmd.isEmpty()) b.append("    ").append(cmd).append('\n');
            else {
                String c = Adb.commentForEv(e);
                if (!c.isEmpty()) b.append("    # ").append(c).append('\n');
            }
        }
        return b.toString();
    }

    public static List<Ev> filter(List<Ev> list, String q) {
        List<Ev> out = new ArrayList<>();
        String s = CodeGen.nz(q).trim().toLowerCase();
        for (Ev e : list) {
            if (s.isEmpty() || e.pkg.toLowerCase().contains(s) || e.cls.toLowerCase().contains(s)
                || e.label.toLowerCase().contains(s) || e.resId.toLowerCase().contains(s)
                || typeNameAr(e.type).contains(s)) out.add(e);
        }
        return out;
    }
}
