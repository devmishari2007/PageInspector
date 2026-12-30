package com.defha.pageinspector;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;

/**
 * Device events an ordinary app may observe: screen on/off/unlock and
 * package install/remove/update broadcasts, plus UsageEvents polling
 * (only when the user granted usage access). Deduplicated against the
 * accessibility stream so the same resume is not recorded twice.
 * Everything feeds the general log (if tracking) and a live session.
 */
public final class DeviceEvents {
    private DeviceEvents() {}

    private static boolean registered;
    private static Context appCtx;
    private static final Adb.Deduper dedup = new Adb.Deduper(3000);
    private static long lastUsagePoll;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static boolean polling;

    private static final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            long now = System.currentTimeMillis();
            int type;
            String pkg = "", note = "";
            switch (action) {
                case Intent.ACTION_SCREEN_ON: type = Events.DEV_SCREEN_ON; break;
                case Intent.ACTION_SCREEN_OFF: type = Events.DEV_SCREEN_OFF; break;
                case Intent.ACTION_USER_PRESENT: type = Events.DEV_UNLOCK; break;
                case Intent.ACTION_PACKAGE_ADDED:
                    type = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                            ? Events.DEV_PKG_REPLACED : Events.DEV_PKG_ADDED;
                    pkg = pkgOf(intent);
                    break;
                case Intent.ACTION_PACKAGE_REMOVED:
                    if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
                    type = Events.DEV_PKG_REMOVED;
                    pkg = pkgOf(intent);
                    break;
                case Intent.ACTION_PACKAGE_REPLACED:
                    type = Events.DEV_PKG_REPLACED;
                    pkg = pkgOf(intent);
                    break;
                default: return;
            }
            if (!pkg.isEmpty()) note = Ui.appLabel(context, pkg);
            emit(context, type, pkg, "", note, now);
        }
        private String pkgOf(Intent i) {
            return i.getData() != null ? i.getData().getSchemeSpecificPart() : "";
        }
    };

    public static synchronized void ensureRegistered(Context ctx) {
        appCtx = ctx.getApplicationContext();
        if (registered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_USER_PRESENT);
            appCtx.registerReceiver(receiver, f);
            IntentFilter pf = new IntentFilter();
            pf.addAction(Intent.ACTION_PACKAGE_ADDED);
            pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
            pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
            pf.addDataScheme("package");
            appCtx.registerReceiver(receiver, pf);
            registered = true;
        } catch (Exception ignored) {}
        ensurePolling();
    }

    /** Note an accessibility page capture so Usage resume dedups against it. */
    public static void notePage(String pkg, long time) {
        dedup.note("resume|" + pkg, time);
    }

    static void emit(Context ctx, int type, String pkg, String cls, String note, long now) {
        boolean recording = Recorder.isRecording();
        boolean general = Store.tracking(ctx) && Store.eventTracking(ctx);
        if (!recording && !general) return;
        if (CodeGen.OWN_PACKAGE.equals(pkg)) return;
        Events.Ev e = new Events.Ev(now, type, pkg, cls,
                Events.truncate(note, 120), "", "");
        if (general) Store.addEvent(ctx, e);
        if (recording) Recorder.onDevice(type, pkg, cls, note, now);
        Store.notifyChanged();
    }

    // ---------- UsageEvents polling (usage access is optional) ----------
    private static void ensurePolling() {
        if (polling) return;
        polling = true;
        lastUsagePoll = System.currentTimeMillis();
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                pollUsage();
                handler.postDelayed(this, 5000);
            }
        }, 5000);
    }

    private static void pollUsage() {
        if (appCtx == null) return;
        if (!Recorder.isRecording() && !Store.tracking(appCtx)) {
            lastUsagePoll = System.currentTimeMillis();
            return;
        }
        try {
            UsageStatsManager usm = (UsageStatsManager)
                    appCtx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return;
            long now = System.currentTimeMillis();
            UsageEvents ev = usm.queryEvents(lastUsagePoll, now);
            lastUsagePoll = now;
            if (ev == null) return;
            UsageEvents.Event e = new UsageEvents.Event();
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                int t = e.getEventType();
                int type;
                if (t == UsageEvents.Event.ACTIVITY_RESUMED) type = Events.DEV_USAGE_RESUME;
                else if (t == UsageEvents.Event.ACTIVITY_PAUSED) type = Events.DEV_USAGE_PAUSE;
                else if (t == UsageEvents.Event.USER_INTERACTION) type = Events.DEV_USAGE_INTERACTION;
                else if (t == UsageEvents.Event.SHORTCUT_INVOCATION) type = Events.DEV_USAGE_SHORTCUT;
                else if (t == UsageEvents.Event.CONFIGURATION_CHANGE) type = Events.DEV_USAGE_CONFIG;
                else continue;
                String pkg = e.getPackageName() == null ? "" : e.getPackageName();
                String cls = e.getClassName() == null ? "" : e.getClassName();
                long time = e.getTimeStamp();
                // dedup: accessibility already saw this resume
                if (type == Events.DEV_USAGE_RESUME
                        && !dedup.keep("resume|" + pkg, time)) continue;
                String note = "";
                if (type == Events.DEV_USAGE_SHORTCUT && e.getShortcutId() != null)
                    note = e.getShortcutId();
                emit(appCtx, type, pkg, cls, note, time);
            }
        } catch (Exception ignored) {
            // No usage access: query returns nothing/throws — stay silent,
            // the permission row in the UI explains the option.
        }
    }
}
