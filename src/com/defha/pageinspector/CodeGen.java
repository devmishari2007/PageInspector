package com.defha.pageinspector;

import java.util.ArrayList;
import java.util.List;

/** Pure logic: code generation, shortening, filtering, history codec. No Android imports (JVM-testable). */
public final class CodeGen {
    private CodeGen() {}

    public static final String OWN_PACKAGE = "com.defha.pageinspector";
    public static final int MAX_HISTORY = 500;

    /** One captured page/window. */
    public static final class Page {
        public long time;
        public String pkg = "";
        public String cls = "";
        public String title = "";
        public boolean isActivity;
        public boolean isSystem;
        public int exported = -1; // -1 unknown, 0 no, 1 yes
        public Page() {}
        public Page(long t, String p, String c, String ti, boolean act, boolean sys, int exp) {
            time = t; pkg = nz(p); cls = nz(c); title = nz(ti);
            isActivity = act; isSystem = sys; exported = exp;
        }
    }

    public static String nz(String s) { return s == null ? "" : s; }

    /** ".MainActivity" style short class if it lives under the package, else full class. */
    public static String shortClass(String pkg, String cls) {
        pkg = nz(pkg); cls = nz(cls);
        if (!pkg.isEmpty() && cls.startsWith(pkg + ".")) return cls.substring(pkg.length());
        return cls;
    }

    /** Last segment for compact display: "MainActivity". */
    public static String simpleName(String cls) {
        cls = nz(cls);
        int i = cls.lastIndexOf('.');
        return i >= 0 && i + 1 < cls.length() ? cls.substring(i + 1) : cls;
    }

    /** ComponentName flatten form: pkg/.Activity or pkg/full.Class */
    public static String component(String pkg, String cls) {
        return nz(pkg) + "/" + shortClass(pkg, cls);
    }

    public static String kotlinCode(String pkg, String cls) {
        return "val intent = Intent().setClassName(\"" + nz(pkg) + "\", \"" + nz(cls) + "\")\n"
             + "intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n"
             + "startActivity(intent)";
    }

    public static String javaCode(String pkg, String cls) {
        return "Intent intent = new Intent().setClassName(\"" + nz(pkg) + "\", \"" + nz(cls) + "\");\n"
             + "intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);\n"
             + "startActivity(intent);";
    }

    public static String adbCommand(String pkg, String cls) {
        return "adb shell am start -n " + component(pkg, cls);
    }

    public static String allText(Page p, String appLabel) {
        StringBuilder b = new StringBuilder();
        if (appLabel != null && !appLabel.isEmpty()) b.append("التطبيق: ").append(appLabel).append('\n');
        b.append("الحزمة: ").append(p.pkg).append('\n');
        b.append(p.isActivity ? "الصفحة: " : "النافذة: ").append(p.cls).append('\n');
        b.append("ComponentName: ").append(component(p.pkg, p.cls)).append('\n');
        if (!p.title.isEmpty()) b.append("عنوان النافذة: ").append(p.title).append('\n');
        b.append("تطبيق نظام: ").append(p.isSystem ? "نعم" : "لا").append('\n');
        b.append("مصدّرة (exported): ")
         .append(p.exported == 1 ? "نعم" : p.exported == 0 ? "لا" : "غير معروف").append('\n');
        b.append("\nKotlin:\n").append(kotlinCode(p.pkg, p.cls)).append('\n');
        b.append("\nJava:\n").append(javaCode(p.pkg, p.cls)).append('\n');
        b.append("\nADB:\n").append(adbCommand(p.pkg, p.cls)).append('\n');
        return b.toString();
    }

    /**
     * Should an accessibility window event be ignored?
     * ownPkg: our package; imePkg: current default keyboard package (may be "").
     */
    public static boolean shouldIgnore(String pkg, String cls, String imePkg) {
        if (pkg == null || pkg.isEmpty() || cls == null || cls.isEmpty()) return true;
        if (OWN_PACKAGE.equals(pkg)) return true;
        if (imePkg != null && !imePkg.isEmpty() && imePkg.equals(pkg)) return true;
        // SystemUI transient panels / recents overlays are not app pages.
        if ("com.android.systemui".equals(pkg)) return true;
        return false;
    }

    /** Heuristic only; the service confirms via PackageManager when possible. */
    public static boolean looksLikeWindow(String cls) {
        String s = simpleName(cls);
        return s.contains("Dialog") || s.contains("Popup") || s.contains("Toast")
            || s.contains("Menu") || s.endsWith("Window");
    }

    // ---- history codec: one line per entry, tab separated, title escaped ----
    public static String encode(Page p) {
        return p.time + "\t" + p.pkg + "\t" + p.cls + "\t" + escape(p.title)
             + "\t" + (p.isActivity ? 1 : 0) + "\t" + (p.isSystem ? 1 : 0) + "\t" + p.exported;
    }

    public static Page decode(String line) {
        if (line == null) return null;
        String[] f = line.split("\t", -1);
        if (f.length < 7) return null;
        try {
            return new Page(Long.parseLong(f[0]), f[1], f[2], unescape(f[3]),
                    "1".equals(f[4]), "1".equals(f[5]), Integer.parseInt(f[6]));
        } catch (NumberFormatException e) { return null; }
    }

    static String escape(String s) {
        return nz(s).replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }
    static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 't' ? '\t' : n == 'n' ? '\n' : n);
            } else b.append(c);
        }
        return b.toString();
    }

    /** Add newest-first, skip consecutive duplicate page, cap size. Returns list (mutated). */
    public static List<Page> addToHistory(List<Page> hist, Page p) {
        if (!hist.isEmpty()) {
            Page last = hist.get(0);
            if (last.pkg.equals(p.pkg) && last.cls.equals(p.cls)) {
                last.time = p.time;
                if (!p.title.isEmpty()) last.title = p.title;
                return hist;
            }
        }
        hist.add(0, p);
        while (hist.size() > MAX_HISTORY) hist.remove(hist.size() - 1);
        return hist;
    }

    public static String historyToText(List<Page> hist, java.util.function.Function<String,String> labelOf,
                                       java.util.function.Function<Long,String> timeOf) {
        StringBuilder b = new StringBuilder();
        for (Page p : hist) {
            b.append(timeOf.apply(p.time)).append("  ");
            String label = labelOf == null ? "" : nz(labelOf.apply(p.pkg));
            if (!label.isEmpty()) b.append(label).append("  ");
            b.append(component(p.pkg, p.cls));
            if (!p.isActivity) b.append("  (نافذة)");
            b.append('\n');
        }
        return b.toString();
    }

    public static List<Page> filterHistory(List<Page> hist, String query,
                                           java.util.function.Function<String,String> labelOf) {
        List<Page> out = new ArrayList<>();
        String q = nz(query).trim().toLowerCase();
        for (Page p : hist) {
            if (q.isEmpty()
                || p.pkg.toLowerCase().contains(q) || p.cls.toLowerCase().contains(q)
                || p.title.toLowerCase().contains(q)
                || (labelOf != null && nz(labelOf.apply(p.pkg)).toLowerCase().contains(q))) out.add(p);
        }
        return out;
    }
}
