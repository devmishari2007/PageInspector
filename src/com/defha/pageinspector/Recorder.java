package com.defha.pageinspector;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Android side of recording sessions: incremental append-only persistence
 * (one file per session in filesDir/sessions/), ongoing notification with
 * pause/marker/stop actions, and short vibrations on state changes.
 * The session state machine itself lives in Sessions (pure, tested).
 */
public final class Recorder {
    private Recorder() {}

    public static volatile Sessions.Session active;
    private static Context appCtx;
    private static boolean warnedNearCap;
    private static long lastNotifAt;
    private static final int NOTIF_ID = 7101;
    private static final String CHANNEL = "recording";

    public static void init(Context ctx) { appCtx = ctx.getApplicationContext(); }
    private static Context ctx(Context c) {
        if (c != null) init(c);
        return appCtx;
    }
    public static boolean isRecording() {
        return active != null && active.state == Sessions.ST_RECORDING;
    }
    public static boolean isActive() { return active != null && active.isActive(); }

    // ---------- storage ----------
    private static File dir(Context c) {
        File d = new File(ctx(c).getFilesDir(), "sessions");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    private static File fileFor(Context c, String id) {
        return new File(dir(c), id.replaceAll("[^A-Za-z0-9_-]", "_") + ".txt");
    }
    private static void appendLine(Context c, String id, String line) {
        try (FileOutputStream out = new FileOutputStream(fileFor(c, id), true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception ignored) { /* next append retries; in-memory copy stays */ }
    }
    private static void appendItem(Context c, Sessions.Session s, Sessions.Item it) {
        if (it != null) appendLine(c, s.id, Sessions.encodeItem(it));
    }
    private static void appendItems(Context c, Sessions.Session s, List<Sessions.Item> items) {
        for (Sessions.Item it : items) appendItem(c, s, it);
    }

    public static Sessions.Session load(Context c, String id) {
        try {
            File f = fileFor(c, id);
            if (!f.exists()) return null;
            String content = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            return Sessions.decode(content);
        } catch (Exception e) { return null; }
    }

    /** All saved sessions, newest first. The live session (if any) is the in-memory object. */
    public static synchronized List<Sessions.Session> listSessions(Context c) {
        List<Sessions.Session> out = new ArrayList<>();
        File[] files = dir(c).listFiles((d, name) -> name.endsWith(".txt"));
        if (files != null) for (File f : files) {
            String id = f.getName().substring(0, f.getName().length() - 4);
            if (active != null && active.id.equals(id)) { out.add(active); continue; }
            Sessions.Session s = load(c, id);
            if (s != null) out.add(s);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.startedAt, a.startedAt));
        return out;
    }

    /** Unfinished sessions on disk that are not the live one (crash / reboot leftovers). */
    public static synchronized List<Sessions.Session> incompleteSessions(Context c) {
        List<Sessions.Session> out = new ArrayList<>();
        for (Sessions.Session s : listSessions(c))
            if (s.state != Sessions.ST_FINISHED && (active == null || !active.id.equals(s.id)))
                out.add(s);
        return out;
    }

    public static synchronized boolean rename(Context c, String id, String newName) {
        String name = CodeGen.nz(newName).trim();
        if (name.isEmpty()) return false;
        if (active != null && active.id.equals(id)) active.name = name;
        appendLine(c, id, Sessions.encodeMeta(System.currentTimeMillis(), "name", name));
        Store.notifyChanged();
        return true;
    }

    public static synchronized boolean delete(Context c, String id) {
        if (active != null && active.id.equals(id)) return false; // stop it first
        boolean ok = fileFor(c, id).delete();
        Store.notifyChanged();
        return ok;
    }

    // ---------- lifecycle ----------
    /** Returns null on success, or an Arabic error message. */
    public static synchronized String start(Context c, int scope) {
        ctx(c);
        if (isActive()) return "يوجد تسجيل جارٍ بالفعل — أنهِه أولًا.";
        if (InspectorService.instance == null)
            return "فعّل خدمة إمكانية الوصول أولًا — بدونها لا نلتقط الصفحات والأحداث.";
        CodeGen.Page cur = Store.current;
        if (scope == Sessions.SCOPE_CURRENT && cur == null)
            return "لا صفحة حالية ملتقطة بعد — تنقّل للتطبيق المطلوب أولًا أو اختر «كل التطبيقات».";
        long now = System.currentTimeMillis();
        String targetPkg = cur != null ? cur.pkg : "";
        String targetLabel = cur != null ? Ui.appLabel(appCtx, cur.pkg) : "";
        Sessions.Session s = Sessions.create("s" + now, now, scope, targetPkg, targetLabel);
        // header first, then items — the file is valid from this moment on
        try (FileOutputStream out = new FileOutputStream(fileFor(appCtx, s.id), false)) {
            out.write((Sessions.encodeHeader(s) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception e) {
            return "تعذّر إنشاء ملف الجلسة: " + e.getClass().getSimpleName();
        }
        active = s;
        warnedNearCap = false;
        appendItem(appCtx, s, s.startItem(now, targetPkg, cur != null ? cur.cls : ""));
        if (cur != null) appendItems(appCtx, s,
                s.addPage(now, cur.pkg, cur.cls, cur.isActivity ? "" : "نافذة"));
        Store.setScope(appCtx, scope);
        Overlay.collapse(appCtx);
        if (Store.logcatCapture(appCtx) && AdbClient.isConnected()) AdbClient.startLogcat();
        vibrate(appCtx, 45);
        showNotification(appCtx, true);
        Overlay.refresh(appCtx);
        Store.notifyChanged();
        return null;
    }

    public static synchronized String pause(Context c) {
        ctx(c);
        if (!isRecording()) return "لا تسجيل جارٍ.";
        appendItem(appCtx, active, active.pause(System.currentTimeMillis()));
        vibrate(appCtx, 30);
        showNotification(appCtx, true);
        Overlay.refresh(appCtx);
        Store.notifyChanged();
        return null;
    }

    public static synchronized String resume(Context c) {
        ctx(c);
        if (active == null || !active.isPaused()) return "لا جلسة متوقفة مؤقتًا.";
        if (InspectorService.instance == null)
            return "فعّل خدمة إمكانية الوصول أولًا — بدونها لن يُلتقط شيء.";
        appendItem(appCtx, active, active.resume(System.currentTimeMillis()));
        vibrate(appCtx, 45);
        showNotification(appCtx, true);
        Overlay.refresh(appCtx);
        Store.notifyChanged();
        return null;
    }

    public static synchronized String marker(Context c) {
        ctx(c);
        if (!isActive()) return "لا تسجيل جارٍ.";
        CodeGen.Page cur = Store.current;
        Sessions.Item it = active.marker(System.currentTimeMillis(),
                cur != null ? cur.pkg : "", cur != null ? cur.cls : "");
        appendItem(appCtx, active, it);
        vibrate(appCtx, 25);
        Overlay.refresh(appCtx);
        Store.notifyChanged();
        return it == null ? "تعذّرت إضافة العلامة."
                : "⚑ " + it.note + " عند " + Sessions.rel(it.relEffectiveMs);
    }

    /** Ends and saves the live session. Returns it, or null if none was active. */
    public static synchronized Sessions.Session stop(Context c) {
        ctx(c);
        if (!isActive()) return null;
        Sessions.Session s = active;
        appendItem(appCtx, s, s.end(System.currentTimeMillis()));
        if (s.truncated)
            appendLine(appCtx, s.id, Sessions.encodeMeta(s.endedAt, "truncated", "1"));
        active = null;
        Store.setLastSessionId(appCtx, s.id);
        AdbClient.stopLogcat();
        vibrate(appCtx, new long[]{0, 40, 70, 70});
        cancelNotification(appCtx);
        Overlay.refresh(appCtx);
        Store.notifyChanged();
        return s;
    }

    /** Resume an unfinished session from disk as paused (user presses resume). */
    public static synchronized String recover(Context c, String id) {
        ctx(c);
        if (isActive()) return "يوجد تسجيل جارٍ — أنهِه قبل استرجاع جلسة أخرى.";
        Sessions.Session s = load(appCtx, id);
        if (s == null) return "تعذّرت قراءة الجلسة.";
        if (s.state == Sessions.ST_FINISHED) return "هذه الجلسة منتهية أصلًا.";
        Sessions.Item gap = s.recoverPause(); // dead gap becomes a pause separator
        appendItem(appCtx, s, gap);
        active = s;
        warnedNearCap = s.nearCap();
        Overlay.collapse(appCtx);
        showNotification(appCtx, true);
        Overlay.refresh(appCtx);
        Store.notifyChanged();
        return null;
    }

    /** Finish an unfinished session at its last recorded activity and keep it. */
    public static synchronized String finishIncomplete(Context c, String id) {
        ctx(c);
        Sessions.Session s = load(appCtx, id);
        if (s == null) return "تعذّرت قراءة الجلسة.";
        if (s.state == Sessions.ST_FINISHED) return null;
        appendItem(appCtx, s, s.end(s.lastActivityTime()));
        if (s.truncated)
            appendLine(appCtx, s.id, Sessions.encodeMeta(s.endedAt, "truncated", "1"));
        Store.setLastSessionId(appCtx, s.id);
        Store.notifyChanged();
        return null;
    }

    // ---------- capture feed (called by InspectorService) ----------
    public static synchronized void onPage(CodeGen.Page p) {
        if (!isRecording() || p == null) return;
        List<Sessions.Item> added = active.addPage(p.time, p.pkg, p.cls,
                p.isActivity ? "" : "نافذة");
        appendItems(appCtx, active, added);
        afterCapture();
    }

    public static synchronized void onEvent(Events.Ev e) {
        if (!isRecording() || e == null) return;
        Sessions.Item it = active.addEvent(e.time, e.type, e.pkg, e.cls,
                e.label, e.resId, e.elemClass, e.bl, e.bt, e.br, e.bb,
                e.sw, e.sh, e.orient, e.scrollDx, e.scrollDy);
        appendItem(appCtx, active, it);
        afterCapture();
    }

    public static synchronized void onDevice(int devType, String pkg, String cls,
                                             String note, long now) {
        if (!isRecording()) return;
        appendItem(appCtx, active, active.addDevice(now, devType, pkg, cls, note));
        afterCapture();
    }

    // logcat capture: relevant lines only, redacted, throttled, capped by session cap
    private static long lastLogcatAt;
    private static String lastLogcatLine = "";
    public static synchronized void onLogcatLine(String line) {
        if (!isRecording() || appCtx == null || !Store.logcatCapture(appCtx)) return;
        Adb.LogLine parsed = Adb.parseLogcat(line);
        if (!parsed.relevant) return;
        long now = System.currentTimeMillis();
        if (line.equals(lastLogcatLine) && now - lastLogcatAt < 2000) return;
        if (now - lastLogcatAt < 250) return; // flood throttle: max ~4 lines/s
        lastLogcatAt = now;
        lastLogcatLine = line;
        String note = (parsed.tag.isEmpty() ? "" : parsed.tag + ": ") + parsed.message;
        appendItem(appCtx, active, active.addLogcat(now, parsed.pkg, parsed.cls, note));
        afterCapture();
    }

    /** A command we executed (console/intent lab) while a session is live. */
    public static synchronized void onAdbCommandExecuted(Adb.Cmd cmd) {
        if (!isActive() || cmd == null) return;
        appendItem(appCtx, active, active.addAdbCommand(cmd.time, cmd.pkg,
                cmd.command, (cmd.ok ? "✓ " : "✗ ") + cmd.result));
        afterCapture();
    }

    public static synchronized void onAdbDisconnected(String reason) {
        if (!isRecording() || appCtx == null) return;
        appendItem(appCtx, active, active.addDevice(System.currentTimeMillis(),
                Events.DEV_ADB_DISCONNECT, "", "",
                "انقطع اتصال ADB أثناء الجلسة — بقية التسجيل مستمرة: " + reason));
        afterCapture();
    }

    /**
     * Execute a shell command over our ADB connection on a background
     * thread, record it (command literally, time, endpoint, capped output,
     * success/failure, target package or user tag) and report back.
     */
    public interface ExecCallback { void done(Adb.Cmd cmd); }
    public static void execAndRecord(Context c, final String command,
                                     final String source, final String tag,
                                     final ExecCallback cb) {
        final Context ctx = c.getApplicationContext();
        init(ctx);
        new Thread(() -> {
            AdbClient.Result r = AdbClient.exec(command, 30000, 20000);
            Adb.Cmd cmd = new Adb.Cmd(System.currentTimeMillis(),
                    Adb.targetPackage(command), "", command, r.ok,
                    r.ok ? ("نجح خلال " + r.durationMs + "ms")
                            : ("فشل: " + r.error),
                    source);
            cmd.output = r.output;
            cmd.device = AdbClient.endpoint();
            cmd.tag = tag == null ? "" : tag;
            if (cmd.pkg.isEmpty() && !cmd.tag.isEmpty()) cmd.pkg = cmd.tag;
            Store.addCommand(ctx, cmd);
            onAdbCommandExecuted(cmd);
            if (cb != null) cb.done(cmd);
        }, "adb-exec").start();
    }

    private static void afterCapture() {
        if (active == null) return;
        if (active.capJustHit) {
            active.capJustHit = false;
            appendLine(appCtx, active.id,
                    Sessions.encodeMeta(System.currentTimeMillis(), "truncated", "1"));
            Ui.toast(appCtx, "⚠ بلغت الجلسة الحد الأقصى (" + Sessions.MAX_ITEMS
                    + " عنصر) — توقّف تسجيل عناصر جديدة، ولم يُحذف شيء. أنهِ الجلسة لحفظها.");
            showNotification(appCtx, true);
        } else if (!warnedNearCap && active.nearCap()) {
            warnedNearCap = true;
            Ui.toast(appCtx, "⚠ اقتربت الجلسة من الحد الأقصى (" + Sessions.MAX_ITEMS
                    + " عنصر) — عند بلوغه يتوقف تسجيل عناصر جديدة دون حذف.");
        }
        Overlay.refresh(appCtx);
        showNotification(appCtx, false);
        Store.notifyChanged();
    }

    // ---------- notification ----------
    private static PendingIntent actionIntent(Context c, String action, int code) {
        Intent i = new Intent(c, RecReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(c, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void showNotification(Context c, boolean force) {
        if (c == null || !isActive()) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastNotifAt < 2000) return;
        lastNotifAt = now;
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL,
                        "جلسات التسجيل", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("إشعار ثابت أثناء تسجيل جلسة تتبّع");
                nm.createNotificationChannel(ch);
            }
            Sessions.Session s = active;
            boolean paused = s.isPaused();
            Intent open = new Intent(c, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("tab", "sessions");
            PendingIntent openPi = PendingIntent.getActivity(c, 7100, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
            b.setSmallIcon(paused ? android.R.drawable.ic_media_pause
                            : android.R.drawable.ic_media_play)
             .setContentTitle((paused ? "❚❚ متوقف مؤقتًا — " : "● جارٍ التسجيل — ") + s.name)
             .setContentText("صفحات " + s.pageCount() + " • أحداث " + s.eventCount()
                     + " • ضغطات " + s.clickCount() + " • علامات " + s.markerCount()
                     + (s.scope == Sessions.SCOPE_CURRENT ? " • الحالي فقط" : " • كل التطبيقات"))
             .setOngoing(true)
             .setOnlyAlertOnce(true)
             .setContentIntent(openPi)
             .setShowWhen(!paused)
             .setWhen(now - s.effectiveAt(now))
             .setUsesChronometer(!paused);
            b.addAction(new Notification.Action.Builder(null,
                    paused ? "▶ استئناف" : "❚❚ إيقاف مؤقت",
                    actionIntent(c, paused ? RecReceiver.RESUME : RecReceiver.PAUSE, 7102)).build());
            b.addAction(new Notification.Action.Builder(null, "⚑ علامة",
                    actionIntent(c, RecReceiver.MARKER, 7103)).build());
            b.addAction(new Notification.Action.Builder(null, "■ إنهاء",
                    actionIntent(c, RecReceiver.STOP, 7104)).build());
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {
            // No POST_NOTIFICATIONS grant etc.: recording continues without it.
        }
    }

    static void cancelNotification(Context c) {
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {}
    }

    // ---------- vibration ----------
    static void vibrate(Context c, long ms) { vibrate(c, new long[]{0, ms}); }
    static void vibrate(Context c, long[] pattern) {
        try {
            Vibrator v;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager)
                        c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                v = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (v != null && v.hasVibrator())
                v.vibrate(VibrationEffect.createWaveform(pattern, -1));
        } catch (Exception ignored) {}
    }
}
