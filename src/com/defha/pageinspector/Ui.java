package com.defha.pageinspector;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Shared dark UI helpers + copy/open actions used by activity and overlay. */
public final class Ui {
    private Ui() {}
    public static final int BG = 0xFF10141B, CARD = 0xFF1A2130, CARD2 = 0xFF232D42;
    public static final int TEXT = 0xFFF2F5FA, MUTED = 0xFF9FB0C6, ACCENT = 0xFF4CC9F0;
    public static final int GREEN = 0xFF3DDC97, AMBER = 0xFFFFC857, RED = 0xFFFF6B6B;

    public static int dp(Context c, int v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    public static GradientDrawable bg(int color, int radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(c, radiusDp));
        return g;
    }
    public static TextView tv(Context c, String s, float size, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }
    public static Button btn(Context c, String s, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s); b.setTextSize(13); b.setTextColor(TEXT);
        b.setBackground(bg(CARD2, 10, c));
        b.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        b.setMinHeight(dp(c, 40)); b.setMinimumHeight(dp(c, 40));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3));
        b.setLayoutParams(lp);
        return b;
    }
    /** Button with an explicit background colour (record red, stop, ...). */
    public static Button btnColor(Context c, String s, int color, View.OnClickListener l) {
        Button b = btn(c, s, l);
        b.setBackground(bg(color, 10, c));
        return b;
    }
    public static final int REC_RED = 0xFFB3261E, REC_DARK = 0xFF5A1A17;
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(bg(CARD, 14, c));
        l.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        l.setLayoutParams(lp);
        return l;
    }
    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    public static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_SHORT).show(); }

    public static void copy(Context c, String label, String text) {
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        toast(c, "نُسخ: " + label);
    }

    public static String appLabel(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return String.valueOf(pm.getApplicationLabel(ai));
        } catch (Exception e) { return ""; }
    }
    public static boolean isSystemApp(Context c, String pkg) {
        try {
            ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (Exception e) { return false; }
    }

    /**
     * Try opening a page with a normal Intent; returns Arabic result.
     * Every attempt is recorded in the executed-commands log with its
     * ADB equivalent and real result.
     */
    public static String tryOpen(Context c, String pkg, String cls) {
        String command = Adb.intentCommand(pkg, cls, "", "");
        try {
            Intent i = new Intent().setComponent(new ComponentName(pkg, cls));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            String msg = "تم إرسال طلب الفتح — إن ظهرت الصفحة فقد نجح.";
            recordCmd(c, pkg, cls, command, true, msg, "جرّب فتح صفحة");
            return msg;
        } catch (SecurityException e) {
            String msg = "رفض النظام: هذه الصفحة غير مصدّرة (exported=false) أو محمية بإذن، "
                 + "ولا يستطيع تطبيق آخر فتحها مباشرة. الحلول: افتح التطبيق من صفحته الأولى، "
                 + "أو رابط عميق (Deep Link) إن وُجد، أو ADB/root.";
            recordCmd(c, pkg, cls, command, false, msg, "جرّب فتح صفحة");
            return msg;
        } catch (Exception e) {
            String msg = "تعذّر الفتح: " + e.getClass().getSimpleName()
                 + (e.getMessage() != null ? " — " + e.getMessage() : "");
            recordCmd(c, pkg, cls, command, false, msg, "جرّب فتح صفحة");
            return msg;
        }
    }

    public static void recordCmd(Context c, String pkg, String cls, String command,
                                 boolean ok, String result, String source) {
        try {
            Adb.Cmd cmd = new Adb.Cmd(System.currentTimeMillis(), pkg, cls,
                    command, ok, result, source);
            Store.addCommand(c, cmd);
            Recorder.onAdbCommandExecuted(cmd);
        } catch (Exception ignored) {}
    }

    /** Share a text file (e.g. replay .sh) via our read-only provider. */
    public static void shareFile(Context c, String fileName, String content, String mime) {
        try {
            java.io.File dir = new java.io.File(c.getCacheDir(), "shared");
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir,
                    fileName.replaceAll("[^A-Za-z0-9._-]", "_"));
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            android.net.Uri uri = android.net.Uri.parse(
                    "content://" + c.getPackageName() + ".shprovider/" + f.getName());
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(mime);
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.putExtra(Intent.EXTRA_SUBJECT, fileName);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(i, fileName);
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            c.startActivity(chooser);
        } catch (Exception e) {
            shareText(c, fileName, content);
        }
    }

    public static void shareText(Context c, String title, String text) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, title);
        i.putExtra(Intent.EXTRA_TEXT, text);
        Intent chooser = Intent.createChooser(i, title);
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(chooser);
    }
}
