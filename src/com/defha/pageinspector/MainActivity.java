package com.defha.pageinspector;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private LinearLayout content;
    private String tab = "now";
    private String query = "";
    private int appFilter = 0; // 0 all 1 user 2 system
    private String selectedPkg = null;      // app whose pages/details shown
    private boolean selectedFullDetail;     // false=pages, true=full dev detail
    private String labPkg = "", labCls = "", labAction = "", labData = "", labResult = "";
    private String selectedSessionId = null;  // session detail shown in التسجيل tab
    private int sessionFilter = 0;            // 0 all 1 pages 2 clicks 3 markers
    private String logPkg = null;             // app whose log is open (السجل)
    private int logSection = 0;               // 0 overview 1 timeline 2 pages 3 buttons 4 commands 5 sessions
    private int logSort = 0;                  // 0 newest 1 most activity
    private int logFilter = 0;                // 0 all 1 user 2 system
    private String adbHostField = null, adbPortField = null, adbCmdField = "", adbTagField = "";
    private String adbStatus = "";
    // live-updated texts on the home tab (timer/counters/current page)
    private TextView livePageTv, liveExtraTv, recStateTv, recTimerTv;
    private final Handler uiTicker = new Handler(Looper.getMainLooper());
    private boolean uiTicking;

    private static final String[][] TABS = {
        {"now", "الآن"}, {"sessions", "التسجيل"}, {"log", "السجل"}, {"commands", "الأوامر"},
        {"apps", "التطبيقات"}, {"system", "النظام"}, {"dev", "المطوّر"}, {"help", "كيف يعمل؟"}
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        Recorder.init(this);
        if (getIntent() != null && getIntent().getStringExtra("tab") != null)
            tab = getIntent().getStringExtra("tab");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        LinearLayout head = Ui.row(this);
        head.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 4));
        head.addView(Ui.tv(this, "كاشف الصفحة", 22, Ui.TEXT, true));
        TextView sub = Ui.tv(this, "  أداة المبرمج • v1.3", 12, Ui.MUTED, false);
        head.addView(sub);
        root.addView(head);

        ScrollView sv = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 16));
        sv.addView(content);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(sv);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setBackgroundColor(Ui.CARD);
        LinearLayout nav = Ui.row(this);
        nav.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        for (String[] t : TABS) {
            final String key = t[0];
            android.widget.Button btn = Ui.btn(this, t[1], v -> {
                tab = key; query = ""; selectedPkg = null; selectedSessionId = null;
                logPkg = null; render();
            });
            btn.setTag("tab_" + key);
            nav.addView(btn);
        }
        hsv.addView(nav);
        root.addView(hsv);
        setContentView(root);
        DeviceEvents.ensureRegistered(this);
        AdbClient.setListener(new AdbClient.Listener() {
            public void onState(String stateAr) {
                adbStatus = stateAr;
                runOnUiThread(() -> { if ("commands".equals(tab)) render(); });
            }
            public void onLogcatLine(String line) { /* Recorder handles capture */ }
            public void onDisconnected(String reasonAr) {
                adbStatus = reasonAr;
                runOnUiThread(() -> { if ("commands".equals(tab)) render(); });
            }
        });
        Store.listener = () -> runOnUiThread(() -> {
            if ("now".equals(tab)) updateLiveTexts();
            Overlay.refresh(this);
        });
        render();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (i != null && i.getStringExtra("tab") != null) { tab = i.getStringExtra("tab"); render(); }
    }
    @Override protected void onResume() {
        super.onResume(); render(); Overlay.refresh(this); startUiTicker();
    }
    @Override protected void onPause() { super.onPause(); stopUiTicker(); }
    @Override public void onBackPressed() {
        if (selectedSessionId != null) { selectedSessionId = null; query = ""; render(); }
        else if (logPkg != null) { logPkg = null; query = ""; render(); }
        else if (selectedPkg != null) { selectedPkg = null; render(); }
        else if ("inspect".equals(tab)) { tab = "now"; render(); }
        else super.onBackPressed();
    }

    private void startUiTicker() {
        if (uiTicking) return;
        uiTicking = true;
        uiTicker.postDelayed(new Runnable() {
            @Override public void run() {
                if (!uiTicking) return;
                if (Recorder.isActive() && ("now".equals(tab) || "sessions".equals(tab)))
                    updateLiveTexts();
                uiTicker.postDelayed(this, 500);
            }
        }, 500);
    }
    private void stopUiTicker() {
        uiTicking = false;
        uiTicker.removeCallbacksAndMessages(null);
    }
    /** Refresh timer/counters/current-page texts without rebuilding the screen. */
    private void updateLiveTexts() {
        CodeGen.Page p = Store.current;
        if (livePageTv != null && p != null) {
            String label = Ui.appLabel(this, p.pkg);
            livePageTv.setText("١) التطبيق: " + (label.isEmpty() ? p.pkg : label)
                    + "\nالحزمة: " + p.pkg + "\n٢) "
                    + (p.isActivity ? "الصفحة: " : "النافذة: ") + p.cls);
        }
        Sessions.Session s = Recorder.active;
        if (recTimerTv != null && s != null)
            recTimerTv.setText((s.isPaused() ? "❚❚ " : "● ")
                    + Sessions.clock(s.effectiveAt(System.currentTimeMillis()))
                    + "  •  صفحات " + s.pageCount() + " • أحداث " + s.eventCount()
                    + " • ضغطات " + s.clickCount() + " • علامات " + s.markerCount());
    }

    // ---------- helpers ----------
    private TextView h(String s) {
        TextView t = Ui.tv(this, s, 17, Ui.TEXT, true);
        t.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 2));
        return t;
    }
    private TextView note(String s) {
        TextView t = Ui.tv(this, s, 12, Ui.MUTED, false);
        t.setPadding(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), Ui.dp(this, 6));
        return t;
    }
    private EditText searchBox(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setText(query); e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.MUTED); e.setSingleLine(true);
        e.setBackground(Ui.bg(Ui.CARD, 12, this));
        e.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        e.setLayoutParams(lp);
        e.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                String q = s.toString();
                if (!q.equals(query)) { query = q; renderListOnly(); }
            }
        });
        return e;
    }
    private LinearLayout listBox;
    private void renderListOnly() { if (listBox != null) { listBox.removeAllViews(); fillList(listBox); } }

    private String timeStr(long t) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(t));
    }
    private String dateStr(long t) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(t));
    }

    private void render() {
        content.removeAllViews();
        listBox = null;
        livePageTv = liveExtraTv = recStateTv = recTimerTv = null;
        switch (tab) {
            case "sessions": renderSessions(); break;
            case "log": renderLog(); break;
            case "commands": renderCommands(); break;
            case "apps": renderApps(); break;
            case "system": renderSystem(); break;
            case "dev": renderDev(); break;
            case "help": renderHelp(); break;
            case "inspect": renderInspect(); break;
            default: renderNow(); break;
        }
    }
    private void fillList(LinearLayout box) {
        switch (tab) {
            case "sessions":
                if (selectedSessionId != null) fillTimeline(box); else fillSessions(box);
                break;
            case "log": if (logPkg != null) fillLogDetail(box); else fillLogApps(box); break;
            case "commands": fillCmdLog(box); break;
            case "apps": if (selectedPkg != null) fillAppPages(box, selectedPkg); else fillApps(box); break;
            case "system": fillSystem(box); break;
            case "dev": if (selectedPkg != null && selectedFullDetail) fillComponents(box);
                        else fillDevApps(box); break;
        }
    }

    // ---------- الآن ----------
    private boolean accessibilityOn() {
        if (InspectorService.instance != null) return true;
        try {
            String s = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(getPackageName());
        } catch (Exception e) { return false; }
    }
    private boolean usageOn() {
        try {
            AppOpsManager ao = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
            int mode = ao.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) { return false; }
    }

    private void renderNow() {
        content.addView(h("وش بيسوي التطبيق ذحين"));
        LinearLayout live = Ui.card(this);
        CodeGen.Page p = Store.current;
        if (p == null) {
            live.addView(Ui.tv(this, "لا توجد صفحة ملتقطة بعد.\nفعّل إمكانية الوصول ثم تنقّل لأي تطبيق، وستظهر حزمته وصفحته هنا وفي الفقاعة العائمة بسطرين منفصلين.",
                    14, Ui.TEXT, false));
        } else {
            String label = Ui.appLabel(this, p.pkg);
            livePageTv = Ui.tv(this, "١) التطبيق: " + (label.isEmpty() ? p.pkg : label)
                    + "\nالحزمة: " + p.pkg + "\n٢) "
                    + (p.isActivity ? "الصفحة: " : "النافذة: ") + p.cls, 15, Ui.TEXT, true);
            live.addView(livePageTv);
            StringBuilder extra = new StringBuilder();
            if (!p.title.isEmpty()) extra.append("عنوان النافذة: ").append(p.title).append('\n');
            extra.append("تطبيق نظام: ").append(p.isSystem ? "نعم" : "لا")
                 .append("  •  مصدّرة: ").append(p.exported == 1 ? "نعم" : p.exported == 0 ? "لا" : "غير معروف")
                 .append("\nأحداث هذه الجلسة: ").append(Store.sessionEventCount);
            if (Store.lastClick != null) {
                extra.append("\nآخر عنصر ضُغط: ").append(Events.summary(Store.lastClick));
                extra.append("\nاسمه البرمجي: ").append(Store.lastClick.resId.isEmpty()
                        ? "لا يوجد اسم برمجي ظاهر لهذا العنصر" : Events.shortResId(Store.lastClick.resId));
            }
            if (Store.lastEvent != null)
                extra.append("\nآخر حدث: ").append(Events.summary(Store.lastEvent))
                     .append("  (").append(timeStr(Store.lastEvent.time)).append(')');
            liveExtraTv = Ui.tv(this, extra.toString(), 13, Ui.MUTED, false);
            live.addView(liveExtraTv);
            live.addView(pageActions(p, true));
        }
        content.addView(live);
        content.addView(note("نعرف ما يظهر على الشاشة: الصفحة الحالية والأزرار المضغوطة والتنقّل. لا نعرف العمليات الداخلية الخفية أو الشبكة داخل تطبيق آخر."));
        renderRecoveryCards();
        renderRecordingCard();

        content.addView(h("الأذونات"));
        LinearLayout perm = Ui.card(this);
        perm.addView(permRow("خدمة إمكانية الوصول (الأساسية: الحزمة + الصفحة + الأحداث)", accessibilityOn(),
                () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        perm.addView(permRow("الظهور فوق التطبيقات (الفقاعة العائمة)", Settings.canDrawOverlays(this),
                () -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())))));
        perm.addView(permRow("الوصول للاستخدام (اختياري: يعطي الحزمة فقط، بدون اسم الصفحة)", usageOn(),
                () -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))));
        if (usageOn()) {
            perm.addView(Ui.btn(this, "التقط الحزمة الحالية عبر Usage (بدون صفحة)", v -> usageCapture()));
        }
        content.addView(perm);

        content.addView(h("المفاتيح"));
        LinearLayout sw = Ui.card(this);
        sw.addView(switchRow("تتبّع الصفحات", Store.tracking(this), v -> Store.set(this, "tracking", v)));
        sw.addView(switchRow("تتبّع الأحداث (ضغط/تركيز/اختيار…)", Store.eventTracking(this),
                v -> Store.set(this, "events", v)));
        sw.addView(switchRow("الزر العائم الصغير", Store.bubbleOn(this), v -> {
            Store.set(this, "bubble", v); Overlay.refresh(this);
        }));
        sw.addView(switchRow("سطر آخر حدث داخل اللوحة", Store.showEventLine(this), v -> {
            Store.set(this, "eventLine", v); Overlay.refresh(this);
        }));
        sw.addView(switchRow("التقاط logcat أثناء الجلسة (عبر اتصال ADB)", Store.logcatCapture(this), v -> {
            Store.set(this, "logcatCapture", v);
            if (v && Recorder.isRecording() && AdbClient.isConnected()) AdbClient.startLogcat();
            if (!v) AdbClient.stopLogcat();
        }));
        content.addView(sw);
        if (Store.overlayHidden(this)) {
            LinearLayout showCard = Ui.card(this);
            showCard.addView(Ui.tv(this, "العائمة مخفية تمامًا (ضغطة مطولة على الزر الصغير).", 14, Ui.AMBER, true));
            showCard.addView(Ui.btn(this, "إظهار العائمة", v -> { Overlay.show(this); render(); }));
            content.addView(showCard);
        }
        content.addView(h("إعدادات العائمة"));
        LinearLayout ov = Ui.card(this);
        ov.addView(choiceRow("حجم الزر", new String[]{"صغير", "متوسط"}, Store.overlaySize(this),
                v -> { Store.setInt(this, "ovSize", v); Overlay.refresh(this); render(); }));
        ov.addView(choiceRow("الشفافية", new String[]{"خفيفة", "متوسطة", "كاملة"}, Store.overlayAlpha(this),
                v -> { Store.setInt(this, "ovAlpha", v); Overlay.refresh(this); render(); }));
        int ah = Store.overlayAutoHideSec(this);
        ov.addView(choiceRow("اختفاء اللوحة تلقائيًا", new String[]{"إيقاف", "٣ ثوانٍ", "٦ ثوانٍ", "١٠ ثوانٍ"},
                ah == 0 ? 0 : ah <= 3 ? 1 : ah <= 6 ? 2 : 3,
                v -> { Store.setInt(this, "ovAutoHide", v == 0 ? 0 : v == 1 ? 3 : v == 2 ? 6 : 10); render(); }));
        ov.addView(switchRow("الالتصاق بالحافة (نصف مخفي)", Store.overlaySnap(this), v -> {
            Store.set(this, "ovSnap", v); Overlay.refresh(this);
        }));
        content.addView(ov);
        content.addView(note("العائمة زر دائري صغير ملتصق بالحافة. ضغطة تفتح لوحة مدمجة أول زر فيها «✕ إخفاء» يخفيها فورًا، وتخفي نفسها بعد خمول. ضغطة مطولة على الزر الصغير تخفي العائمة تمامًا وتعود من الإشعار أو من هنا. أثناء التسجيل الزر نفسه يبين نقطة حمراء نابضة والزمن."));
    }

    private View permRow(String label, boolean on, Runnable open) {
        LinearLayout r = Ui.row(this);
        TextView t = Ui.tv(this, (on ? "● " : "○ ") + label, 13, on ? Ui.GREEN : Ui.TEXT, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t);
        if (on) r.addView(Ui.tv(this, "مفعّل", 13, Ui.GREEN, true));
        else r.addView(Ui.btn(this, "فعّل", v -> { try { open.run(); } catch (Exception e) { Ui.toast(this, "تعذّر فتح الإعدادات"); } }));
        return r;
    }
    private interface BoolCb { void run(boolean v); }
    private View switchRow(String label, boolean val, BoolCb cb) {
        LinearLayout r = Ui.row(this);
        TextView t = Ui.tv(this, label, 14, Ui.TEXT, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t);
        Switch s = new Switch(this);
        s.setChecked(val);
        s.setOnCheckedChangeListener((b, checked) -> cb.run(checked));
        r.addView(s);
        return r;
    }

    private interface IntCb { void run(int v); }
    private View choiceRow(String label, String[] options, int selected, IntCb cb) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(Ui.tv(this, label, 14, Ui.TEXT, false));
        LinearLayout r = Ui.row(this);
        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            r.addView(Ui.btn(this, (selected == i ? "● " : "○ ") + options[i], v -> cb.run(idx)));
        }
        box.addView(r);
        return box;
    }

    private void usageCapture() {
        try {
            UsageStatsManager usm = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            UsageEvents ev = usm.queryEvents(now - 120000, now);
            UsageEvents.Event e = new UsageEvents.Event();
            String pkg = null;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) pkg = e.getPackageName();
            }
            if (pkg == null) { Ui.toast(this, "لم يظهر تطبيق في المقدمة خلال آخر دقيقتين"); return; }
            CodeGen.Page p = new CodeGen.Page(now, pkg, "(Usage يعطي الحزمة فقط — لا اسم صفحة)",
                    "", false, Ui.isSystemApp(this, pkg), -1);
            Store.current = p;
            render(); Overlay.refresh(this);
        } catch (Exception ex) { Ui.toast(this, "تعذّر الالتقاط عبر Usage"); }
    }

    private View pageActions(final CodeGen.Page p) { return pageActions(p, false); }

    /** Copy/open action buttons for a page. Live variant resolves Store.current at tap time. */
    private View pageActions(final CodeGen.Page captured, final boolean live) {
        final CodeGen.Page p = captured;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        java.util.function.Supplier<CodeGen.Page> cur =
                () -> live && Store.current != null ? Store.current : p;
        LinearLayout r1 = Ui.row(this);
        r1.addView(Ui.btn(this, "نسخ الحزمة", v -> Ui.copy(this, "الحزمة", cur.get().pkg)));
        r1.addView(Ui.btn(this, "نسخ الصفحة", v -> Ui.copy(this, "الصفحة", cur.get().cls)));
        r1.addView(Ui.btn(this, "نسخ الكل", v -> Ui.copy(this, "كل التفاصيل",
                CodeGen.allText(cur.get(), Ui.appLabel(this, cur.get().pkg)))));
        box.addView(r1);
        LinearLayout r2 = Ui.row(this);
        r2.addView(Ui.btn(this, "كود Kotlin", v -> Ui.copy(this, "كود Kotlin",
                CodeGen.kotlinCode(cur.get().pkg, cur.get().cls))));
        r2.addView(Ui.btn(this, "كود Java", v -> Ui.copy(this, "كود Java",
                CodeGen.javaCode(cur.get().pkg, cur.get().cls))));
        r2.addView(Ui.btn(this, "أمر ADB", v -> Ui.copy(this, "أمر ADB",
                CodeGen.adbCommand(cur.get().pkg, cur.get().cls))));
        box.addView(r2);
        LinearLayout r3 = Ui.row(this);
        r3.addView(Ui.btn(this, "جرّب فتح الصفحة", v ->
                Ui.toast(this, Ui.tryOpen(this, cur.get().pkg, cur.get().cls))));
        r3.addView(Ui.btn(this, "فحص عناصر الشاشة", v -> {
            InspectorService s = InspectorService.instance;
            if (s == null) { Ui.toast(this, "فعّل خدمة إمكانية الوصول أولًا"); return; }
            Store.inspectTitle = "عناصر الشاشة الحالية (من داخل كاشف الصفحة — للفحص فوق تطبيق آخر استخدم الفقاعة)";
            Store.inspectSnapshot = s.snapshot();
            tab = "inspect"; render();
        }));
        box.addView(r3);
        if (p.exported == 0)
            box.addView(Ui.tv(this, "تنبيه: صفحة غير مصدّرة (exported=false) — النظام يرفض فتحها من تطبيق آخر مباشرة. الحلول: بداية التطبيق، Deep Link، أو ADB/root.",
                    12, Ui.AMBER, false));
        return box;
    }

    // ---------- تسجيل الجلسات ----------
    private void requestNotifPermission() {
        // Optional: recording works without it; asked once at first start.
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 42);
        } catch (Exception ignored) {}
    }

    private void startRecording() {
        requestNotifPermission();
        String err = Recorder.start(this, Store.scope(this));
        if (err != null) Ui.toast(this, err);
        else Ui.toast(this, "● بدأ التسجيل — تنقّل للتطبيق المطلوب، والزر الصغير يبين الزمن");
        render();
    }

    private void confirmStopDialog() {
        Sessions.Session s = Recorder.active;
        if (s == null) return;
        new AlertDialog.Builder(this)
                .setTitle("إنهاء التسجيل وحفظ الجلسة؟")
                .setMessage(s.name + "\nالمدة الفعلية: "
                        + Sessions.clock(s.effectiveAt(System.currentTimeMillis()))
                        + "\nصفحات " + s.pageCount() + " • أحداث " + s.eventCount()
                        + " • ضغطات " + s.clickCount() + " • علامات " + s.markerCount())
                .setPositiveButton("■ إنهاء وحفظ", (d, w) -> {
                    Sessions.Session done = Recorder.stop(this);
                    if (done != null) Ui.toast(this, "حُفظت الجلسة: " + done.name);
                    render();
                })
                .setNegativeButton("إلغاء — أكمل التسجيل", null)
                .show();
    }

    /** Unfinished sessions left by a kill/reboot: recover / finish / delete. */
    private void renderRecoveryCards() {
        for (final Sessions.Session s : Recorder.incompleteSessions(this)) {
            LinearLayout card = Ui.card(this);
            card.addView(Ui.tv(this, "⚠ جلسة غير مكتملة — " + s.name, 15, Ui.AMBER, true));
            card.addView(Ui.tv(this, "بدأت " + Sessions.dateTimeStr(s.startedAt)
                    + " • عناصر " + s.items.size() + " • صفحات " + s.pageCount()
                    + " • ضغطات " + s.clickCount()
                    + "\nانقطع التسجيل قبل إنهائه (أُغلق التطبيق أو أُعيد تشغيل الهاتف) — ما سُجّل محفوظ كما هو، وفترة الانقطاع لا تُحسب من زمن التسجيل.",
                    13, Ui.MUTED, false));
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, "استرجاع واستكمال", v -> {
                String err = Recorder.recover(this, s.id);
                Ui.toast(this, err != null ? err
                        : "استُرجعت الجلسة متوقفة مؤقتًا — اضغط «استئناف» للمتابعة");
                render();
            }));
            r.addView(Ui.btn(this, "إنهاء وحفظ", v -> {
                String err = Recorder.finishIncomplete(this, s.id);
                Ui.toast(this, err != null ? err : "حُفظت الجلسة كما هي");
                render();
            }));
            r.addView(Ui.btn(this, "حذف", v -> deleteSessionDialog(s)));
            card.addView(r);
            content.addView(card);
        }
    }

    private void renderRecordingCard() {
        content.addView(h("تسجيل جلسة تتبّع"));
        LinearLayout card = Ui.card(this);
        final Sessions.Session s = Recorder.active;
        if (s != null) {
            recStateTv = Ui.tv(this, (s.isPaused() ? "❚❚ متوقف مؤقتًا — " : "● جارٍ التسجيل — ")
                    + s.name, 16, s.isPaused() ? Ui.AMBER : Ui.RED, true);
            card.addView(recStateTv);
            recTimerTv = Ui.tv(this, "", 15, Ui.TEXT, true);
            card.addView(recTimerTv);
            card.addView(Ui.tv(this, "النطاق: " + (s.scope == Sessions.SCOPE_CURRENT
                    ? "التطبيق الحالي فقط (" + (s.targetLabel.isEmpty() ? s.targetPkg : s.targetLabel) + ")"
                    : "كل التطبيقات")
                    + " • بدأت " + Sessions.timeStr(s.startedAt), 12, Ui.MUTED, false));
            if (s.truncated) card.addView(Ui.tv(this, "⚠ بلغت الحد الأقصى (" + Sessions.MAX_ITEMS
                    + " عنصر) — عناصر جديدة لا تُسجَّل، ولم يُحذف شيء.", 12, Ui.AMBER, true));
            else if (s.nearCap()) card.addView(Ui.tv(this, "⚠ اقتربت من الحد الأقصى ("
                    + Sessions.MAX_ITEMS + " عنصر).", 12, Ui.AMBER, true));
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, s.isPaused() ? "▶ استئناف" : "❚❚ إيقاف مؤقت", v -> {
                String err = s.isPaused() ? Recorder.resume(this) : Recorder.pause(this);
                if (err != null) Ui.toast(this, err);
                render();
            }));
            r.addView(Ui.btn(this, "⚑ علامة", v -> Ui.toast(this, Recorder.marker(this))));
            r.addView(Ui.btnColor(this, "■ إنهاء", Ui.REC_RED, v -> confirmStopDialog()));
            card.addView(r);
            LinearLayout r2 = Ui.row(this);
            r2.addView(Ui.btn(this, Store.overlayHidden(this) ? "إظهار العائمة" : "العائمة: زر صغير", v -> {
                if (Store.overlayHidden(this)) Overlay.show(this);
                else Overlay.collapse(this);
                render();
            }));
            r2.addView(Ui.btn(this, "كل الجلسات", v -> {
                tab = "sessions"; selectedSessionId = null; query = ""; render();
            }));
            card.addView(r2);
        } else {
            card.addView(Ui.tv(this, "سجّل خطًا زمنيًا واحدًا لشيء معيّن: انتقالات الصفحات والضغطات بأسمائها البرمجية وعلاماتك، بزمن نسبي من بدء التسجيل. يُحفظ أثناء التسجيل فلا يضيع لو أُغلق التطبيق.",
                    13, Ui.MUTED, false));
            LinearLayout scopeRow = Ui.row(this);
            int scope = Store.scope(this);
            scopeRow.addView(Ui.btn(this, (scope == Sessions.SCOPE_ALL ? "● " : "○ ") + "كل التطبيقات",
                    v -> { Store.setScope(this, Sessions.SCOPE_ALL); render(); }));
            scopeRow.addView(Ui.btn(this, (scope == Sessions.SCOPE_CURRENT ? "● " : "○ ") + "التطبيق الحالي فقط",
                    v -> { Store.setScope(this, Sessions.SCOPE_CURRENT); render(); }));
            card.addView(scopeRow);
            android.widget.Button start = Ui.btnColor(this, "●  بدء التسجيل", Ui.REC_RED,
                    v -> startRecording());
            start.setTextSize(16);
            start.setMinHeight(Ui.dp(this, 52));
            start.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            card.addView(start);
            card.addView(Ui.tv(this, "«الحالي فقط» يقفل التسجيل على حزمة التطبيق لحظة البدء: خروجك منه يُسجَّل كحدث خروج/عودة، وأحداث التطبيقات الأخرى لا تدخل الجلسة. الإشعار الثابت أثناء التسجيل اختياري — التسجيل يعمل بدونه.",
                    12, Ui.MUTED, false));
            String lastId = Store.lastSessionId(this);
            if (!lastId.isEmpty()) {
                Sessions.Session last = Recorder.load(this, lastId);
                if (last != null) {
                    LinearLayout r = Ui.row(this);
                    TextView t = Ui.tv(this, "آخر جلسة: " + last.name + " ("
                            + Sessions.clock(last.effectiveAt(last.endedAt)) + ")",
                            13, Ui.TEXT, false);
                    t.setLayoutParams(new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    r.addView(t);
                    r.addView(Ui.btn(this, "افتحها", v -> {
                        tab = "sessions"; selectedSessionId = last.id; query = ""; render();
                    }));
                    card.addView(r);
                }
            }
        }
        content.addView(card);
        updateLiveTexts();
    }

    private String sessionMeta(Sessions.Session s) {
        long now = System.currentTimeMillis();
        long eff = s.effectiveAt(now), total = s.totalAt(now);
        StringBuilder b = new StringBuilder();
        b.append(Sessions.dateTimeStr(s.startedAt));
        b.append("  •  المدة الفعلية ").append(Sessions.clock(eff));
        if (total - eff >= 1000) b.append(" (الكلية ").append(Sessions.clock(total)).append(')');
        b.append("\n").append(s.scope == Sessions.SCOPE_CURRENT
                ? "الحالي فقط: " + (s.targetLabel.isEmpty() ? s.targetPkg : s.targetLabel)
                        + " — " + s.targetPkg
                : "كل التطبيقات");
        b.append("\nصفحات ").append(s.pageCount()).append(" • أحداث ").append(s.eventCount())
         .append(" • ضغطات ").append(s.clickCount()).append(" • علامات ").append(s.markerCount());
        if (s.state != Sessions.ST_FINISHED && Recorder.active != s)
            b.append("  •  ⚠ غير مكتملة");
        if (s.truncated) b.append("  •  ⚠ بلغت الحد الأقصى");
        return b.toString();
    }

    private void renderSessions() {
        if (selectedSessionId != null) { renderSessionDetail(); return; }
        content.addView(h("جلسات التسجيل"));
        content.addView(note("كل جلسة خط زمني محفوظ على هاتفك: صفحات وضغطات بأسمائها البرمجية وعلامات، بزمن نسبي ومطلق. النصوص المكتوبة وكلمات المرور لا تُسجَّل أبدًا."));
        if (!Recorder.isActive()) {
            LinearLayout top = Ui.row(this);
            top.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
            top.addView(Ui.btnColor(this, "● بدء تسجيل جديد", Ui.REC_RED, v -> startRecording()));
            content.addView(top);
        }
        renderRecoveryCards();
        content.addView(searchBox("ابحث باسم الجلسة أو التطبيق المستهدف…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillSessions(listBox);
    }

    private void fillSessions(LinearLayout box) {
        String q = query.trim().toLowerCase();
        int shown = 0;
        for (final Sessions.Session s : Recorder.listSessions(this)) {
            if (!q.isEmpty() && !s.name.toLowerCase().contains(q)
                    && !s.targetPkg.toLowerCase().contains(q)
                    && !s.targetLabel.toLowerCase().contains(q)) continue;
            if (++shown > 100) { box.addView(note("… يُعرض أول 100، ضيّق البحث.")); break; }
            LinearLayout card = Ui.card(this);
            boolean live = Recorder.active != null && Recorder.active.id.equals(s.id);
            card.addView(Ui.tv(this, (live ? (s.isPaused() ? "❚❚ " : "● ") : "") + s.name,
                    15, live ? Ui.RED : Ui.TEXT, true));
            card.addView(Ui.tv(this, sessionMeta(s), 12, Ui.MUTED, false));
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, "فتح", v -> {
                selectedSessionId = s.id; query = ""; sessionFilter = 0; render();
            }));
            r.addView(Ui.btn(this, "إعادة تسمية", v -> renameSessionDialog(s)));
            r.addView(Ui.btn(this, "مشاركة نص", v -> Ui.shareText(this, s.name,
                    Sessions.exportText(s, System.currentTimeMillis()))));
            if (!live) r.addView(Ui.btn(this, "حذف", v -> deleteSessionDialog(s)));
            card.addView(r);
            LinearLayout r2 = Ui.row(this);
            r2.addView(Ui.btn(this, "نسخ JSON", v -> Ui.copy(this, "JSON الجلسة",
                    Sessions.exportJson(s, System.currentTimeMillis()))));
            r2.addView(Ui.btn(this, "مشاركة JSON", v -> Ui.shareText(this, s.name + ".json",
                    Sessions.exportJson(s, System.currentTimeMillis()))));
            card.addView(r2);
            card.setOnClickListener(v -> {
                selectedSessionId = s.id; query = ""; sessionFilter = 0; render();
            });
            box.addView(card);
        }
        if (shown == 0) box.addView(note("لا جلسات بعد — ابدأ تسجيلًا من هنا أو من زر «● بدء التسجيل» بالعائمة فوق أي تطبيق."));
    }

    private Sessions.Session detailSession() {
        if (selectedSessionId == null) return null;
        if (Recorder.active != null && Recorder.active.id.equals(selectedSessionId))
            return Recorder.active;
        return Recorder.load(this, selectedSessionId);
    }

    private void renderSessionDetail() {
        final Sessions.Session s = detailSession();
        if (s == null) {
            content.addView(h("جلسة غير موجودة"));
            content.addView(Ui.btn(this, "→ كل الجلسات", v -> {
                selectedSessionId = null; query = ""; render();
            }));
            return;
        }
        content.addView(h(s.name));
        content.addView(note(sessionMeta(s)));
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        top.addView(Ui.btn(this, "→ كل الجلسات", v -> {
            selectedSessionId = null; query = ""; render();
        }));
        top.addView(Ui.btn(this, "إعادة تسمية", v -> renameSessionDialog(s)));
        top.addView(Ui.btn(this, "مشاركة نص", v -> Ui.shareText(this, s.name,
                Sessions.exportText(s, System.currentTimeMillis()))));
        content.addView(top);
        LinearLayout top2 = Ui.row(this);
        top2.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        top2.addView(Ui.btn(this, "نسخ JSON", v -> Ui.copy(this, "JSON الجلسة",
                Sessions.exportJson(s, System.currentTimeMillis()))));
        top2.addView(Ui.btn(this, "مشاركة JSON", v -> Ui.shareText(this, s.name + ".json",
                Sessions.exportJson(s, System.currentTimeMillis()))));
        boolean live = Recorder.active != null && Recorder.active.id.equals(s.id);
        if (!live) top2.addView(Ui.btn(this, "حذف الجلسة", v -> deleteSessionDialog(s)));
        content.addView(top2);
        LinearLayout top3 = Ui.row(this);
        top3.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        top3.addView(Ui.btn(this, "نسخ سكريبت إعادة التشغيل .sh", v ->
                Ui.copy(this, "سكريبت إعادة التشغيل", Adb.replayScript(s))));
        top3.addView(Ui.btn(this, "مشاركة .sh كملف", v ->
                Ui.shareFile(this, "replay-" + s.id + ".sh",
                        Adb.replayScript(s), "text/plain")));
        content.addView(top3);
        content.addView(note("السكريبت أوامر adb بترتيب الجلسة مع sleep بفواصل الزمن النسبي. إحداثيات الضغط لنفس الجهاز والدقة والاتجاه وقت التسجيل، والصفحة غير المصدّرة قد يرفضها النظام."));

        // professional summary
        content.addView(h("ملخص الجلسة"));
        LinearLayout sum = Ui.card(this);
        String path = Sessions.navPathText(s);
        sum.addView(Ui.tv(this, "مسار التنقّل:\n" + (path.isEmpty() ? "(لا صفحات)" : path),
                14, Ui.TEXT, false));
        sum.addView(Ui.tv(this, "الصفحات الفريدة (" + Sessions.uniquePages(s).size() + "):",
                14, Ui.TEXT, true));
        for (final String[] r : Sessions.uniquePages(s)) {
            LinearLayout row = Ui.row(this);
            TextView t = Ui.tv(this, CodeGen.component(r[0], r[1]) + "  (×" + r[2] + ")",
                    12, Ui.ACCENT, false);
            t.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(t);
            row.addView(Ui.btn(this, "كود Kotlin", v ->
                    Ui.copy(this, "كود Kotlin", CodeGen.kotlinCode(r[0], r[1]))));
            sum.addView(row);
        }
        sum.addView(Ui.tv(this, "أكثر الأزرار ضغطًا:", 14, Ui.TEXT, true));
        List<String[]> topBtns = Sessions.topButtons(s, 10);
        if (topBtns.isEmpty()) sum.addView(Ui.tv(this, "(لا ضغطات)", 13, Ui.MUTED, false));
        for (String[] r : topBtns) {
            StringBuilder b = new StringBuilder("×").append(r[2]).append("  ");
            if (!r[0].isEmpty()) b.append('«').append(r[0]).append("»  ");
            if (!r[1].isEmpty()) b.append(Events.shortResId(r[1]))
                    .append("  (").append(r[1]).append(')');
            else b.append("لا يوجد اسم برمجي ظاهر لهذا العنصر");
            sum.addView(Ui.tv(this, b.toString(), 13, Ui.TEXT, false));
        }
        content.addView(sum);

        content.addView(h("الخط الزمني"));
        LinearLayout f = Ui.row(this);
        f.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        String[] names = {"الكل", "صفحات", "ضغطات", "علامات"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            f.addView(Ui.btn(this, (sessionFilter == i ? "● " : "") + names[i],
                    v -> { sessionFilter = idx; render(); }));
        }
        content.addView(f);
        content.addView(searchBox("ابحث في الخط الزمني: نص، اسم برمجي، صفحة…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillTimeline(listBox);
    }

    private void fillTimeline(LinearLayout box) {
        Sessions.Session s = detailSession();
        if (s == null) { box.addView(note("لا جلسة.")); return; }
        List<Sessions.Item> items = Sessions.filter(s, sessionFilter, query);
        if (items.isEmpty()) { box.addView(note("لا عناصر مطابقة.")); return; }
        int shown = 0;
        for (final Sessions.Item it : items) {
            if (++shown > 300) {
                box.addView(note("… يُعرض أول 300 عنصر من " + items.size()
                        + " — استخدم الفلترة/البحث أو صدّر الجلسة كاملة."));
                break;
            }
            LinearLayout card = Ui.card(this);
            int color = it.kind == Sessions.K_MARKER ? Ui.AMBER
                    : it.kind == Sessions.K_PAUSE || it.kind == Sessions.K_RESUME ? Ui.AMBER
                    : it.kind == Sessions.K_PAGE ? Ui.ACCENT : Ui.TEXT;
            card.addView(Ui.tv(this, Sessions.rel(it.relEffectiveMs)
                    + "  (" + Sessions.timeStr(it.time) + ")  " + Sessions.itemTitle(it),
                    14, color, true));
            StringBuilder d = new StringBuilder();
            if (it.kind == Sessions.K_EVENT) {
                if (!it.resId.isEmpty())
                    d.append("الاسم البرمجي: ").append(Events.shortResId(it.resId))
                     .append("\n").append(it.resId);
                else d.append("لا يوجد اسم برمجي ظاهر لهذا العنصر");
                if (!it.elemClass.isEmpty()) d.append("\nالكلاس: ").append(it.elemClass);
            }
            if (!it.pkg.isEmpty() && !it.cls.isEmpty()) {
                if (d.length() > 0) d.append('\n');
                d.append(CodeGen.component(it.pkg, it.cls));
            }
            if (it.kind == Sessions.K_PAGE && !it.note.isEmpty())
                d.append("  (").append(it.note).append(')');
            if (d.length() > 0) card.addView(Ui.tv(this, d.toString(), 12, Ui.MUTED, false));
            String adbCmd = Adb.forItem(it);
            if (!adbCmd.isEmpty()) {
                LinearLayout ar = Ui.row(this);
                TextView at = Ui.tv(this, adbCmd, 12, Ui.GREEN, false);
                at.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                ar.addView(at);
                ar.addView(Ui.btn(this, "⧉ نسخ الأمر", v -> Ui.copy(this, "أمر ADB", adbCmd)));
                card.addView(ar);
            } else {
                String cmt = Adb.commentForItem(it);
                if (!cmt.isEmpty()) card.addView(Ui.tv(this, "# " + cmt, 11, Ui.MUTED, false));
            }
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, "⧉ نسخ العنصر", v ->
                    Ui.copy(this, "عنصر من الجلسة", Sessions.itemToText(it))));
            if (it.kind == Sessions.K_EVENT && !it.resId.isEmpty())
                r.addView(Ui.btn(this, "نسخ الاسم البرمجي", v ->
                        Ui.copy(this, "الاسم البرمجي", Events.shortResId(it.resId))));
            if (it.kind == Sessions.K_PAGE)
                r.addView(Ui.btn(this, "كود Kotlin", v ->
                        Ui.copy(this, "كود Kotlin", CodeGen.kotlinCode(it.pkg, it.cls))));
            card.addView(r);
            box.addView(card);
        }
    }

    private void renameSessionDialog(final Sessions.Session s) {
        final EditText e = field("اسم الجلسة", s.name);
        new AlertDialog.Builder(this)
                .setTitle("إعادة تسمية الجلسة")
                .setView(e)
                .setPositiveButton("حفظ", (d, w) -> {
                    if (Recorder.rename(this, s.id, e.getText().toString()))
                        Ui.toast(this, "حُفظ الاسم");
                    else Ui.toast(this, "الاسم فارغ");
                    render();
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void deleteSessionDialog(final Sessions.Session s) {
        new AlertDialog.Builder(this)
                .setTitle("حذف الجلسة؟")
                .setMessage("«" + s.name + "»\nسيُحذف خطها الزمني نهائيًا من هذا الهاتف.")
                .setPositiveButton("حذف", (d, w) -> {
                    if (Recorder.delete(this, s.id)) {
                        Ui.toast(this, "حُذفت الجلسة");
                        if (s.id.equals(selectedSessionId)) selectedSessionId = null;
                    } else Ui.toast(this, "أنهِ التسجيل الجاري قبل حذف جلسته");
                    render();
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    // ---------- السجل موزعًا حسب التطبيقات ----------
    private java.util.Map<String, Library.AppAgg> library() {
        return Library.build(Store.history(this), Store.events(this),
                Recorder.listSessions(this), Store.commands(this));
    }

    private void renderLog() {
        if (logPkg != null) { renderLogDetail(); return; }
        content.addView(h("السجل حسب التطبيقات"));
        content.addView(note("كل تطبيق سجلّه وحده: صفحاته وضغطاته بأسمائها البرمجية وأوامر ADB المكافئة وجلساته. بيانات v1.0/v1.1 ظهرت هنا تلقائيًا دون فقد."));
        content.addView(searchBox("ابحث باسم التطبيق أو حزمته…"));
        LinearLayout f = Ui.row(this);
        f.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        String[] sorts = {"الأحدث", "الأكثر نشاطًا"};
        for (int i = 0; i < sorts.length; i++) {
            final int idx = i;
            f.addView(Ui.btn(this, (logSort == i ? "● " : "") + sorts[i],
                    v -> { logSort = idx; render(); }));
        }
        String[] filters = {"الكل", "تطبيقاتي", "النظام"};
        for (int i = 0; i < filters.length; i++) {
            final int idx = i;
            f.addView(Ui.btn(this, (logFilter == i ? "● " : "") + filters[i],
                    v -> { logFilter = idx; render(); }));
        }
        content.addView(f);
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillLogApps(listBox);
        LinearLayout actions = Ui.row(this);
        actions.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), 0);
        actions.addView(Ui.btn(this, "مسح السجل العام (لا يمس الجلسات)", v ->
                new AlertDialog.Builder(this)
                        .setTitle("مسح السجل العام؟")
                        .setMessage("تُمسح سجلات الصفحات والأحداث والأوامر المنفذة. جلسات التسجيل تبقى كما هي.")
                        .setPositiveButton("مسح", (d, w) -> {
                            Store.clearHistory(this); Store.clearEvents(this);
                            Store.clearCommands(this); render();
                        })
                        .setNegativeButton("إلغاء", null).show()));
        content.addView(actions);
    }

    private void fillLogApps(LinearLayout box) {
        List<Library.AppAgg> apps = Library.filter(
                Library.sorted(library(), logSort), query,
                pkg -> Ui.appLabel(this, pkg),
                pkg -> Ui.isSystemApp(this, pkg), logFilter);
        if (apps.isEmpty()) {
            box.addView(note("لا بيانات بعد — تنقّل بين التطبيقات أو سجّل جلسة، وستتوزع هنا حسب التطبيق."));
            return;
        }
        int shown = 0;
        for (final Library.AppAgg a : apps) {
            if (++shown > 150) { box.addView(note("… يُعرض أول 150، ضيّق البحث.")); break; }
            LinearLayout card = Ui.card(this);
            LinearLayout head = Ui.row(this);
            try {
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageDrawable(getPackageManager().getApplicationIcon(a.pkg));
                int sz = Ui.dp(this, 36);
                iv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
                head.addView(iv);
            } catch (Exception ignored) {}
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(Ui.dp(this, 8), 0, 0, 0);
            String label = Ui.appLabel(this, a.pkg);
            texts.addView(Ui.tv(this, label.isEmpty() ? a.pkg : label, 15, Ui.TEXT, true));
            texts.addView(Ui.tv(this, a.pkg, 11, Ui.MUTED, false));
            head.addView(texts);
            card.addView(head);
            card.addView(Ui.tv(this, "صفحات " + a.pages + " • ضغطات " + a.clicks
                    + " • أحداث " + a.events + " • جلسات " + a.sessions
                    + " • أوامر " + a.commands
                    + "\nآخر نشاط: " + Sessions.dateTimeStr(a.lastActivity),
                    12, Ui.MUTED, false));
            card.setOnClickListener(v -> {
                logPkg = a.pkg; logSection = 0; query = ""; render();
            });
            box.addView(card);
        }
    }

    private Library.AppAgg logAgg() {
        if (logPkg == null) return null;
        return library().get(logPkg);
    }

    private void renderLogDetail() {
        final Library.AppAgg a = logAgg();
        String label = Ui.appLabel(this, logPkg);
        content.addView(h(label.isEmpty() ? logPkg : label));
        content.addView(note(logPkg));
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        top.addView(Ui.btn(this, "→ كل التطبيقات", v -> { logPkg = null; query = ""; render(); }));
        top.addView(Ui.btn(this, "نسخ الحزمة", v -> Ui.copy(this, "الحزمة", logPkg)));
        top.addView(Ui.btn(this, "صفحاته المثبتة", v -> {
            tab = "apps"; selectedPkg = logPkg; selectedFullDetail = false; query = ""; render();
        }));
        content.addView(top);
        if (a == null) { content.addView(note("لا بيانات لهذا التطبيق.")); return; }
        String[] sections = {"نظرة عامة", "الخط الزمني", "الصفحات", "الأزرار", "أوامر ADB", "الجلسات"};
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        LinearLayout chips = Ui.row(this);
        chips.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 2));
        for (int i = 0; i < sections.length; i++) {
            final int idx = i;
            chips.addView(Ui.btn(this, (logSection == i ? "● " : "") + sections[i],
                    v -> { logSection = idx; query = ""; render(); }));
        }
        hsv.addView(chips);
        content.addView(hsv);
        if (logSection == 1 || logSection == 4)
            content.addView(searchBox("ابحث داخل هذا التطبيق…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillLogDetail(listBox);
    }

    private void fillLogDetail(LinearLayout box) {
        Library.AppAgg a = logAgg();
        if (a == null) { box.addView(note("لا بيانات.")); return; }
        switch (logSection) {
            case 0: { // overview
                LinearLayout card = Ui.card(this);
                card.addView(Ui.tv(this, "صفحات مرصودة: " + a.pages
                        + "\nضغطات: " + a.clicks + "\nأحداث: " + a.events
                        + "\nجلسات: " + a.sessions + "\nأوامر منفذة/مكافئة: " + a.commands
                        + "\nآخر نشاط: " + Sessions.dateTimeStr(a.lastActivity),
                        14, Ui.TEXT, false));
                List<String[]> top = Library.topButtons(a);
                if (!top.isEmpty()) {
                    card.addView(Ui.tv(this, "أكثر زر ضغطًا: ×" + top.get(0)[2] + "  "
                            + (top.get(0)[1].isEmpty() ? "لا يوجد اسم برمجي ظاهر"
                                    : Events.shortResId(top.get(0)[1])), 13, Ui.ACCENT, false));
                }
                box.addView(card);
                box.addView(note("الخط الزمني لهذا التطبيق وحده في رقاقة «الخط الزمني»، وأوامره القابلة للنسخ والتصدير في «أوامر ADB»."));
                break;
            }
            case 1: { // timeline grouped by day/session
                String q = query.trim().toLowerCase();
                String lastGroup = "";
                int shown = 0;
                for (Library.Entry e : a.entries) {
                    if (!q.isEmpty() && !e.title.toLowerCase().contains(q)
                            && !e.detail.toLowerCase().contains(q)
                            && !e.command.toLowerCase().contains(q)) continue;
                    if (++shown > 300) { box.addView(note("… يُعرض أول 300، ضيّق البحث.")); break; }
                    String group = new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                            .format(new Date(e.time))
                            + (e.sessionName.isEmpty() ? "" : "  •  جلسة: " + e.sessionName);
                    if (!group.equals(lastGroup)) {
                        lastGroup = group;
                        box.addView(h(group));
                    }
                    box.addView(entryCard(e));
                }
                if (shown == 0) box.addView(note("لا عناصر مطابقة."));
                break;
            }
            case 2: { // pages
                if (a.pageCounts.isEmpty()) { box.addView(note("لا صفحات مرصودة بعد.")); break; }
                for (java.util.Map.Entry<String, Integer> en : a.pageCounts.entrySet()) {
                    final String cls = en.getKey();
                    LinearLayout card = Ui.card(this);
                    card.addView(Ui.tv(this, CodeGen.simpleName(cls) + "  (×" + en.getValue() + ")",
                            14, Ui.TEXT, true));
                    card.addView(Ui.tv(this, CodeGen.component(a.pkg, cls), 12, Ui.MUTED, false));
                    LinearLayout r = Ui.row(this);
                    r.addView(Ui.btn(this, "نسخ ADB", v ->
                            Ui.copy(this, "أمر ADB", CodeGen.adbCommand(a.pkg, cls))));
                    r.addView(Ui.btn(this, "كود Kotlin", v ->
                            Ui.copy(this, "كود Kotlin", CodeGen.kotlinCode(a.pkg, cls))));
                    r.addView(Ui.btn(this, "جرّب فتح", v ->
                            Ui.toast(this, Ui.tryOpen(this, a.pkg, cls))));
                    card.addView(r);
                    box.addView(card);
                }
                break;
            }
            case 3: { // buttons
                List<String[]> btns = Library.topButtons(a);
                if (btns.isEmpty()) { box.addView(note("لا ضغطات مرصودة بعد.")); break; }
                for (String[] r : btns) {
                    LinearLayout card = Ui.card(this);
                    StringBuilder b = new StringBuilder("×").append(r[2]).append("  ");
                    if (!r[0].isEmpty()) b.append('«').append(r[0]).append("»  ");
                    if (!r[1].isEmpty()) b.append(Events.shortResId(r[1]))
                            .append("\n").append(r[1]);
                    else b.append("لا يوجد اسم برمجي ظاهر لهذا العنصر");
                    card.addView(Ui.tv(this, b.toString(), 13, Ui.TEXT, false));
                    if (!r[1].isEmpty())
                        card.addView(Ui.btn(this, "⧉ نسخ الاسم البرمجي", v ->
                                Ui.copy(this, "الاسم البرمجي", Events.shortResId(r[1]))));
                    box.addView(card);
                }
                break;
            }
            case 4: { // ADB commands
                List<String[]> rows = Library.commandRows(a);
                LinearLayout actions = Ui.row(this);
                actions.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
                actions.addView(Ui.btn(this, "نسخ كل الأوامر", v -> {
                    StringBuilder b = new StringBuilder();
                    for (String[] r : rows) if (!r[1].isEmpty()) b.append(r[1]).append('\n');
                    Ui.copy(this, "أوامر " + a.pkg, b.toString());
                }));
                actions.addView(Ui.btn(this, "تصدير سكريبت .sh", v ->
                        Ui.shareFile(this, "commands-" + a.pkg + ".sh",
                                Adb.scriptFromCommands("أوامر " + a.pkg + " — كاشف الصفحة", rows),
                                "text/plain")));
                box.addView(actions);
                String q = query.trim().toLowerCase();
                int shown = 0;
                for (Library.Entry e : a.entries) {
                    if (e.command.isEmpty() && e.comment.isEmpty()) continue;
                    if (!q.isEmpty() && !e.command.toLowerCase().contains(q)
                            && !e.title.toLowerCase().contains(q)) continue;
                    if (++shown > 300) { box.addView(note("… يُعرض أول 300، ضيّق البحث.")); break; }
                    box.addView(entryCard(e));
                }
                if (shown == 0) box.addView(note("لا أوامر بعد."));
                break;
            }
            case 5: { // sessions of this app
                boolean any = false;
                for (final Sessions.Session s : Recorder.listSessions(this)) {
                    if (!a.sessionIds.contains(s.id)) continue;
                    any = true;
                    LinearLayout card = Ui.card(this);
                    card.addView(Ui.tv(this, s.name, 15, Ui.TEXT, true));
                    card.addView(Ui.tv(this, sessionMeta(s), 12, Ui.MUTED, false));
                    card.addView(Ui.btn(this, "فتح الجلسة", v -> {
                        tab = "sessions"; selectedSessionId = s.id; query = ""; render();
                    }));
                    box.addView(card);
                }
                if (!any) box.addView(note("لا جلسات لهذا التطبيق بعد."));
                break;
            }
        }
    }

    private View entryCard(final Library.Entry e) {
        LinearLayout card = Ui.card(this);
        int color = e.isPage ? Ui.ACCENT : e.isCommand ? Ui.GREEN
                : e.isLogcat ? Ui.AMBER : Ui.TEXT;
        card.addView(Ui.tv(this, Sessions.timeStr(e.time) + "  " + e.title, 14, color, true));
        if (!e.detail.isEmpty())
            card.addView(Ui.tv(this, Events.truncate(e.detail, 600), 12, Ui.MUTED, false));
        if (!e.command.isEmpty()) {
            LinearLayout r = Ui.row(this);
            TextView t = Ui.tv(this, e.command, 12, Ui.GREEN, false);
            t.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(t);
            r.addView(Ui.btn(this, "⧉", v -> Ui.copy(this, "أمر ADB", e.command)));
            card.addView(r);
        } else if (!e.comment.isEmpty()) {
            card.addView(Ui.tv(this, "# " + e.comment, 11, Ui.MUTED, false));
        }
        return card;
    }

    // ---------- أوامر الجهاز + وحدة ADB ----------
    private void renderCommands() {
        content.addView(h("وحدة أوامر ADB"));
        content.addView(note("تطبيق عادي لا يستطيع التنصّت على أوامر shell التي ينفذها تطبيق آخر داخليًا أو عبر Shizuku أو من جهاز آخر — صندوق أندرويد يمنع ذلك. الطريق الحقيقي: تطبيقنا نفسه عميل ADB على جهازك، ينفّذ الأوامر ويسجّل كل أمر ونتيجته، ويراقب logcat النظام عبر الاتصال نفسه."));
        LinearLayout conn = Ui.card(this);
        boolean connected = AdbClient.isConnected();
        conn.addView(Ui.tv(this, connected
                ? "● متصل بـ " + AdbClient.endpoint()
                : "○ غير متصل", 16, connected ? Ui.GREEN : Ui.TEXT, true));
        if (!adbStatus.isEmpty())
            conn.addView(Ui.tv(this, adbStatus, 12, Ui.MUTED, false));
        if (connected && !AdbClient.banner().isEmpty())
            conn.addView(Ui.tv(this, AdbClient.banner(), 11, Ui.MUTED, false));
        if (adbHostField == null) adbHostField = Store.adbHost(this);
        if (adbPortField == null) adbPortField = String.valueOf(Store.adbPort(this));
        final EditText fHost = field("العنوان (127.0.0.1 لجهازك نفسه)", adbHostField);
        final EditText fPort = field("المنفذ (5555)", adbPortField);
        conn.addView(fHost); conn.addView(fPort);
        LinearLayout cr = Ui.row(this);
        if (!connected) {
            cr.addView(Ui.btnColor(this, "اتصال", Ui.REC_RED, v -> {
                adbHostField = fHost.getText().toString().trim();
                adbPortField = fPort.getText().toString().trim();
                int port;
                try { port = Integer.parseInt(adbPortField); }
                catch (Exception e) { Ui.toast(this, "المنفذ غير صالح"); return; }
                Store.setString(this, "adbHost", adbHostField);
                Store.setInt(this, "adbPort", port);
                adbStatus = "جارٍ الاتصال…";
                render();
                new Thread(() -> {
                    String err = AdbClient.connect(this, adbHostField, port);
                    runOnUiThread(() -> {
                        if (err != null) Ui.toast(this, err);
                        else Ui.toast(this, "● متصل بـ adbd على " + AdbClient.endpoint());
                        render();
                    });
                }, "adb-connect").start();
            }));
        } else {
            cr.addView(Ui.btn(this, "قطع الاتصال", v -> {
                AdbClient.stopLogcat();
                AdbClient.disconnect();
                adbStatus = "قُطع الاتصال";
                render();
            }));
            cr.addView(Ui.btn(this, AdbClient.logcatRunning()
                    ? "إيقاف بث logcat" : "بدء بث logcat", v -> {
                if (AdbClient.logcatRunning()) AdbClient.stopLogcat();
                else AdbClient.startLogcat();
                render();
            }));
        }
        conn.addView(cr);
        conn.addView(Ui.tv(this, "فتح المنفذ 5555: من كمبيوتر بأمر adb tcpip 5555. إعادة تشغيل الهاتف تغلقه، وتصحيح USB/اللاسلكي لازم مفعّل. أول اتصال يطلب قبول بصمة RSA على شاشة الجهاز — قبولك هو موافقة المالك. اقتران Wireless Debugging (SPAKE2/TLS) غير منفذ في v1.3 — مؤجل صراحة.\nإذن INTERNET هنا لاتصال Socket بـ adbd جهازك فقط (حتى 127.0.0.1 يحتاجه) — لا خادم ولا وجهة خارجية مبرمجة، ولا يُرسل شيء إلا للعنوان الذي أكدته.",
                12, Ui.MUTED, false));
        content.addView(conn);

        content.addView(h("تنفيذ أمر"));
        LinearLayout exec = Ui.card(this);
        final EditText fCmd = field("أمر shell مثل: dumpsys activity activities", adbCmdField);
        final EditText fTag = field("وسم تطبيق اختياري (حزمة) إن لم يُستخرج من الأمر", adbTagField);
        exec.addView(fCmd); exec.addView(fTag);
        exec.addView(Ui.btnColor(this, "▶ نفّذ وسجّل", Ui.REC_RED, v -> {
            adbCmdField = fCmd.getText().toString().trim();
            adbTagField = fTag.getText().toString().trim();
            if (adbCmdField.isEmpty()) { Ui.toast(this, "اكتب أمرًا أولًا"); return; }
            if (!AdbClient.isConnected()) { Ui.toast(this, "اتصل بـ adbd أولًا"); return; }
            confirmDangerous(adbCmdField, () -> runConsoleCommand(adbCmdField, adbTagField));
        }));
        exec.addView(Ui.tv(this, "كل تنفيذ يُسجَّل تلقائيًا: الأمر حرفيًا والوقت والجهاز/المنفذ والمخرجات (مقتطعة بعلامة صادقة إن طالت) والنجاح/الفشل والتطبيق المستهدف — ويدخل سجل ذلك التطبيق. الأنماط الخطرة تطلب تأكيدًا يعرض الأمر كاملًا.",
                12, Ui.MUTED, false));
        content.addView(exec);

        content.addView(h("أوامر جاهزة"));
        String lastGroup = "";
        LinearLayout presetBox = null;
        for (final String[] preset : Adb.PRESETS) {
            if (!preset[0].equals(lastGroup)) {
                lastGroup = preset[0];
                presetBox = Ui.card(this);
                presetBox.addView(Ui.tv(this, lastGroup, 15, Ui.TEXT, true));
                content.addView(presetBox);
            }
            LinearLayout r = Ui.row(this);
            TextView t = Ui.tv(this, preset[1] + "\n" + preset[2], 12, Ui.TEXT, false);
            t.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(t);
            r.addView(Ui.btn(this, "▶", v -> {
                if (!AdbClient.isConnected()) { Ui.toast(this, "اتصل بـ adbd أولًا"); return; }
                confirmDangerous(preset[2], () -> runConsoleCommand(preset[2], ""));
            }));
            r.addView(Ui.btn(this, "⧉", v -> Ui.copy(this, "أمر", preset[2])));
            presetBox.addView(r);
        }

        content.addView(h("سجل الأوامر المنفذة"));
        content.addView(searchBox("ابحث في الأوامر المنفذة…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillCmdLog(listBox);

        content.addView(h("أوامر الجهاز — ما نراه وما يحجبه أندرويد"));
        LinearLayout info = Ui.card(this);
        String[] lines = {
            "• ما نسجّله فعليًا: أفعال ظاهرة (صفحة/ضغطة/تمرير) مع أمرها المكافئ adb، وأحداث جهاز (شاشة/قفل/تثبيت وحذف وتحديث تطبيقات، وUsageEvents إن مُنح الوصول)، وأوامر ننفذها نحن عبر اتصال ADB بمخرجاتها، وأسطر logcat نظام ذات صلة أثناء الجلسة.",
            "• ما يبقى محجوبًا عن أي تطبيق عادي: أوامر shell الداخلية لتطبيق آخر أو عبر Shizuku، الـIntents بين التطبيقات، الشبكة، وlogcat الكامل (READ_LOGS) بدون اتصال ADB. لا نوهم أننا نرى الخفي.",
            "• من كمبيوترك تقدر أعمق — أوامر جاهزة للنسخ تحت كل سطر.",
            "• المستقبل المسمى: Shizuku واقتران Wireless Debugging (SPAKE2/TLS) في إصدار لاحق إن طلبته — غير منفذين في v1.2.",
        };
        for (String ln : lines) {
            TextView t = Ui.tv(this, ln, 13, Ui.TEXT, false);
            t.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            info.addView(t);
        }
        String[][] pc = {
            {"adb shell dumpsys activity activities", "كل الأنشطة والصفحة في المقدمة"},
            {"adb shell dumpsys window windows", "النوافذ والتركيز الحالي"},
            {"adb logcat --pid=$(adb shell pidof -s com.example.app)", "سجل تطبيق واحد برقم عمليته — ضع حزمته"},
        };
        for (final String[] row : pc) {
            LinearLayout r = Ui.row(this);
            TextView t = Ui.tv(this, row[0] + "\n" + row[1], 12, Ui.ACCENT, false);
            t.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(t);
            r.addView(Ui.btn(this, "⧉ نسخ", v -> Ui.copy(this, "أمر كمبيوتر", row[0])));
            info.addView(r);
        }
        content.addView(info);
    }

    private void confirmDangerous(String command, Runnable run) {
        String reason = Adb.dangerousReason(command);
        if (reason.isEmpty()) { run.run(); return; }
        new AlertDialog.Builder(this)
                .setTitle("⚠ تأكيد تنفيذ أمر خطير")
                .setMessage(reason + "\n\nالأمر كاملًا:\n" + command)
                .setPositiveButton("نفّذ رغم ذلك", (d, w) -> run.run())
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void runConsoleCommand(String command, String tag) {
        Ui.toast(this, "جارٍ التنفيذ…");
        Recorder.execAndRecord(this, command, "وحدة أوامر ADB", tag, cmd ->
                runOnUiThread(() -> {
                    Ui.toast(this, cmd.ok ? "✓ نجح وسُجّل" : "✗ " + cmd.result);
                    render();
                }));
    }

    private void fillCmdLog(LinearLayout box) {
        String q = query.trim().toLowerCase();
        int shown = 0;
        for (final Adb.Cmd c : Store.commands(this)) {
            if (!q.isEmpty() && !c.command.toLowerCase().contains(q)
                    && !c.pkg.toLowerCase().contains(q)
                    && !c.source.toLowerCase().contains(q)) continue;
            if (++shown > 100) { box.addView(note("… يُعرض أول 100، ضيّق البحث.")); break; }
            LinearLayout card = Ui.card(this);
            card.addView(Ui.tv(this, Sessions.dateTimeStr(c.time) + "  "
                    + (c.ok ? "✓" : "✗") + "  " + c.source
                    + (c.device.isEmpty() ? "" : "  •  " + c.device), 13,
                    c.ok ? Ui.GREEN : Ui.RED, true));
            card.addView(Ui.tv(this, c.command, 13, Ui.TEXT, false));
            if (!c.pkg.isEmpty())
                card.addView(Ui.tv(this, "التطبيق المستهدف: " + c.pkg, 12, Ui.ACCENT, false));
            card.addView(Ui.tv(this, c.result, 12, Ui.MUTED, false));
            if (!c.output.isEmpty()) {
                TextView out = Ui.tv(this, Events.truncate(c.output, 2000), 11, Ui.MUTED, false);
                out.setTextIsSelectable(true);
                card.addView(out);
            }
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, "⧉ نسخ الأمر", v -> Ui.copy(this, "أمر", c.command)));
            if (!c.output.isEmpty())
                r.addView(Ui.btn(this, "نسخ المخرجات", v -> Ui.copy(this, "المخرجات", c.output)));
            if (!c.pkg.isEmpty())
                r.addView(Ui.btn(this, "سجل التطبيق", v -> {
                    tab = "log"; logPkg = c.pkg; logSection = 4; query = ""; render();
                }));
            card.addView(r);
            box.addView(card);
        }
        if (shown == 0) box.addView(note("لا أوامر منفذة بعد — نفّذ من الوحدة أو جرّب فتح صفحة أو مختبر Intent."));
    }


    // ---------- التطبيقات ----------
    private void renderApps() {
        if (selectedPkg != null) { renderAppPages(); return; }
        content.addView(h("صفحات أي تطبيق"));
        content.addView(note("نستخدم إذن رؤية كل التطبيقات (QUERY_ALL_PACKAGES) لأن هذه أداة مبرمج شخصية تعرض صفحات التطبيقات المثبتة — وبدون إنترنت أصلًا، فلا يخرج شيء من هاتفك."));
        content.addView(searchBox("ابحث باسم التطبيق أو حزمته…"));
        LinearLayout f = Ui.row(this);
        f.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        String[] names = {"الكل", "تطبيقاتي", "النظام"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            f.addView(Ui.btn(this, (appFilter == i ? "● " : "") + names[i],
                    v -> { appFilter = idx; render(); }));
        }
        content.addView(f);
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillApps(listBox);
    }
    private void fillApps(LinearLayout box) {
        PackageManager pm = getPackageManager();
        List<ApplicationInfo> apps = pm.getInstalledApplications(0);
        Collections.sort(apps, (a, b) -> String.valueOf(pm.getApplicationLabel(a))
                .compareToIgnoreCase(String.valueOf(pm.getApplicationLabel(b))));
        String q = query.trim().toLowerCase();
        int shown = 0;
        for (ApplicationInfo ai : apps) {
            boolean sys = (ai.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (appFilter == 1 && sys) continue;
            if (appFilter == 2 && !sys) continue;
            String label = String.valueOf(pm.getApplicationLabel(ai));
            if (!q.isEmpty() && !label.toLowerCase().contains(q)
                    && !ai.packageName.toLowerCase().contains(q)) continue;
            if (++shown > 200) { box.addView(note("… يُعرض أول 200، ضيّق البحث.")); break; }
            LinearLayout card = Ui.card(this);
            card.addView(Ui.tv(this, label + (sys ? "   •  نظام" : ""), 15, Ui.TEXT, true));
            card.addView(Ui.tv(this, ai.packageName, 12, Ui.MUTED, false));
            final String pkg = ai.packageName;
            card.setOnClickListener(v -> { selectedPkg = pkg; selectedFullDetail = false; query = ""; render(); });
            box.addView(card);
        }
        if (shown == 0) box.addView(note("لا تطبيقات مطابقة."));
    }

    private void renderAppPages() {
        final String pkg = selectedPkg;
        String label = Ui.appLabel(this, pkg);
        content.addView(h(label.isEmpty() ? pkg : label));
        content.addView(note(pkg));
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        top.addView(Ui.btn(this, "→ رجوع", v -> { selectedPkg = null; query = ""; render(); }));
        top.addView(Ui.btn(this, "نسخ الحزمة", v -> Ui.copy(this, "الحزمة", pkg)));
        top.addView(Ui.btn(this, "تفاصيل المطوّر الكاملة", v -> {
            tab = "dev"; selectedFullDetail = true; query = ""; render();
        }));
        content.addView(top);
        content.addView(searchBox("ابحث في صفحات هذا التطبيق…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillAppPages(listBox, pkg);
    }
    private void fillAppPages(LinearLayout box, String pkg) {
        try {
            PackageManager pm = getPackageManager();
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            String launcherCls = launch != null && launch.getComponent() != null
                    ? launch.getComponent().getClassName() : "";
            ActivityInfo[] acts = pi.activities == null ? new ActivityInfo[0] : pi.activities;
            box.addView(note("عدد الصفحات: " + acts.length
                    + " — «مصدّرة» تعني أن تطبيقًا آخر يستطيع طلب فتحها، و«غير مصدّرة» يرفضها النظام."));
            String q = query.trim().toLowerCase();
            for (ActivityInfo ai : acts) {
                if (!q.isEmpty() && !ai.name.toLowerCase().contains(q)) continue;
                final CodeGen.Page p = new CodeGen.Page(0, pkg, ai.name, "", true,
                        Ui.isSystemApp(this, pkg), ai.exported ? 1 : 0);
                LinearLayout card = Ui.card(this);
                card.addView(Ui.tv(this, CodeGen.simpleName(ai.name)
                        + (ai.name.equals(launcherCls) ? "   ★ صفحة البداية" : ""), 14, Ui.TEXT, true));
                card.addView(Ui.tv(this, ai.name + "\n"
                        + (ai.exported ? "مصدّرة (exported)" : "غير مصدّرة"), 12,
                        ai.exported ? Ui.GREEN : Ui.AMBER, false));
                final LinearLayout details = new LinearLayout(this);
                details.setOrientation(LinearLayout.VERTICAL);
                details.setVisibility(View.GONE);
                details.addView(pageActions(p));
                card.addView(details);
                card.setOnClickListener(v -> details.setVisibility(
                        details.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
                box.addView(card);
            }
        } catch (Exception e) {
            box.addView(note("تعذّرت قراءة صفحات هذا التطبيق: " + e.getClass().getSimpleName()));
        }
    }

    // ---------- النظام ----------
    private void renderSystem() {
        content.addView(h("صفحات النظام المعروفة"));
        content.addView(note("أهم صفحات الإعدادات بأسمائها البرمجية الرسمية (Settings.ACTION_*) — افتحها مباشرة أو انسخ كودها."));
        content.addView(searchBox("ابحث: واي فاي، بلوتوث، بطارية…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillSystem(listBox);
    }
    private void fillSystem(LinearLayout box) {
        String q = query.trim().toLowerCase();
        for (final Catalog.Item it : Catalog.ITEMS) {
            if (!q.isEmpty() && !it.nameAr.contains(q)
                    && !it.constName.toLowerCase().contains(q)
                    && !it.action.toLowerCase().contains(q)) continue;
            LinearLayout card = Ui.card(this);
            card.addView(Ui.tv(this, it.nameAr, 15, Ui.TEXT, true));
            card.addView(Ui.tv(this, "Settings." + it.constName + "\n" + it.action
                    + (it.note.isEmpty() ? "" : "\n" + it.note), 12, Ui.MUTED, false));
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, "افتح", v -> {
                String data = it.needsPackageUri ? "package:" + getPackageName() : "";
                String cmd = Adb.intentCommand("", "", it.action, data);
                try {
                    Intent i = new Intent(it.action);
                    if (it.needsPackageUri) i.setData(Uri.parse(data));
                    startActivity(i);
                    Ui.recordCmd(this, "com.android.settings", "", cmd, true,
                            "فُتحت صفحة النظام: " + it.nameAr, "صفحات النظام");
                } catch (Exception e) {
                    String msg = "تعذّر فتحها على هذا الجهاز: " + e.getClass().getSimpleName();
                    Ui.recordCmd(this, "com.android.settings", "", cmd, false, msg, "صفحات النظام");
                    Ui.toast(this, msg);
                }
            }));
            r.addView(Ui.btn(this, "نسخ كود Kotlin", v -> Ui.copy(this, "كود Kotlin", it.kotlin())));
            r.addView(Ui.btn(this, "نسخ الـAction", v -> Ui.copy(this, "Action", it.action)));
            card.addView(r);
            box.addView(card);
        }
    }

    // ---------- أدوات المطوّر ----------
    private EditText field(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setText(value); e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.MUTED); e.setSingleLine(true);
        e.setBackground(Ui.bg(Ui.CARD2, 10, this));
        e.setPadding(Ui.dp(this, 12), Ui.dp(this, 9), Ui.dp(this, 12), Ui.dp(this, 9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        e.setLayoutParams(lp);
        return e;
    }

    private void renderDev() {
        if (selectedPkg != null && selectedFullDetail) { renderAppDetail(); return; }
        content.addView(h("أدوات المطوّر"));

        LinearLayout lab = Ui.card(this);
        lab.addView(Ui.tv(this, "مختبر Intent", 16, Ui.TEXT, true));
        lab.addView(Ui.tv(this, "جرّب فتح صفحة بحزمتها واسمها، أو Action، أو رابط عميق (Deep Link). التنفيذ Intent عادي: إن كان المكوّن محميًا يرفضه النظام ونعرض الرفض كما هو.",
                12, Ui.MUTED, false));
        final EditText fPkg = field("الحزمة (package)", labPkg);
        final EditText fCls = field("الصفحة (Activity class)", labCls);
        final EditText fAction = field("أو Action مثل android.settings.WIFI_SETTINGS", labAction);
        final EditText fData = field("أو رابط / data URI مثل https://… أو myapp://…", labData);
        lab.addView(fPkg); lab.addView(fCls); lab.addView(fAction); lab.addView(fData);
        LinearLayout r = Ui.row(this);
        r.addView(Ui.btn(this, "عبّئ من آخر صفحة ملتقطة", v -> {
            CodeGen.Page p = Store.current;
            if (p == null) { Ui.toast(this, "لا صفحة ملتقطة بعد"); return; }
            labPkg = p.pkg; labCls = p.cls; render();
        }));
        r.addView(Ui.btn(this, "نفّذ", v -> {
            labPkg = fPkg.getText().toString().trim();
            labCls = fCls.getText().toString().trim();
            labAction = fAction.getText().toString().trim();
            labData = fData.getText().toString().trim();
            labResult = runLab();
            render();
        }));
        r.addView(Ui.btn(this, "نسخ كود Kotlin", v -> {
            labPkg = fPkg.getText().toString().trim();
            labCls = fCls.getText().toString().trim();
            labAction = fAction.getText().toString().trim();
            labData = fData.getText().toString().trim();
            Ui.copy(this, "كود Kotlin", labKotlin());
        }));
        lab.addView(r);
        if (!labResult.isEmpty()) lab.addView(Ui.tv(this, labResult, 13, Ui.AMBER, false));
        content.addView(lab);

        LinearLayout pick = Ui.card(this);
        pick.addView(Ui.tv(this, "تفاصيل أي تطبيق مثبت", 16, Ui.TEXT, true));
        pick.addView(Ui.tv(this, "الإصدار وSDK والحجم والأذونات وكل المكوّنات (صفحات/خدمات/مستقبلات/مزودات) مع شارة exported — اختر من تبويب «التطبيقات» ثم «تفاصيل المطوّر الكاملة»، أو ابحث هنا:",
                12, Ui.MUTED, false));
        content.addView(pick);
        content.addView(searchBox("ابحث عن تطبيق لعرض تفاصيله…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillDevApps(listBox);

        content.addView(h("معلومات الجهاز للمطوّر"));
        LinearLayout dev = Ui.card(this);
        String info = deviceInfo();
        dev.addView(Ui.tv(this, info, 13, Ui.TEXT, false));
        dev.addView(Ui.btn(this, "نسخ الكل", v -> Ui.copy(this, "معلومات الجهاز", info)));
        content.addView(dev);
    }

    private void fillDevApps(LinearLayout box) {
        PackageManager pm = getPackageManager();
        String q = query.trim().toLowerCase();
        if (q.isEmpty()) { box.addView(note("اكتب للبحث…")); return; }
        int shown = 0;
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            String label = String.valueOf(pm.getApplicationLabel(ai));
            if (!label.toLowerCase().contains(q) && !ai.packageName.toLowerCase().contains(q)) continue;
            if (++shown > 30) break;
            LinearLayout card = Ui.card(this);
            card.addView(Ui.tv(this, label, 14, Ui.TEXT, true));
            card.addView(Ui.tv(this, ai.packageName, 12, Ui.MUTED, false));
            final String pkg = ai.packageName;
            card.setOnClickListener(v -> { selectedPkg = pkg; selectedFullDetail = true; query = ""; render(); });
            box.addView(card);
        }
        if (shown == 0) box.addView(note("لا نتائج."));
    }

    private String labKotlin() {
        StringBuilder b = new StringBuilder();
        if (!labPkg.isEmpty() && !labCls.isEmpty())
            b.append("val intent = Intent().setClassName(\"").append(labPkg).append("\", \"").append(labCls).append("\")\n");
        else if (!labAction.isEmpty())
            b.append("val intent = Intent(\"").append(labAction).append("\")\n");
        else b.append("val intent = Intent(Intent.ACTION_VIEW)\n");
        if (!labData.isEmpty())
            b.append("intent.data = Uri.parse(\"").append(labData).append("\")\n");
        b.append("intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\nstartActivity(intent)");
        return b.toString();
    }
    private String runLab() {
        String clsFull = labCls.startsWith(".") && !labPkg.isEmpty() ? labPkg + labCls : labCls;
        String cmd = Adb.intentCommand(labPkg, clsFull, labAction, labData);
        String target = !labPkg.isEmpty() ? labPkg : Adb.targetPackage(cmd);
        try {
            Intent i;
            if (!labPkg.isEmpty() && !labCls.isEmpty()) {
                String cls = labCls.startsWith(".") ? labPkg + labCls : labCls;
                i = new Intent().setComponent(new ComponentName(labPkg, cls));
            } else if (!labAction.isEmpty()) i = new Intent(labAction);
            else if (!labData.isEmpty()) i = new Intent(Intent.ACTION_VIEW);
            else return "املأ الحزمة+الصفحة، أو Action، أو رابطًا أولًا.";
            if (!labData.isEmpty()) i.setData(Uri.parse(labData));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            String okMsg = "تم إرسال الـIntent — إن ظهرت الصفحة فقد نجح.";
            Ui.recordCmd(this, target, clsFull, cmd, true, okMsg, "مختبر Intent");
            return okMsg;
        } catch (SecurityException e) {
            String msg = "رفض النظام (SecurityException): المكوّن غير مصدّر أو محمي بإذن — لا تجاوز هنا، هذا حدّ أندرويد نفسه.";
            Ui.recordCmd(this, target, clsFull, cmd, false, msg, "مختبر Intent");
            return msg;
        } catch (Exception e) {
            String msg = "تعذّر التنفيذ: " + e.getClass().getSimpleName()
                 + (e.getMessage() != null ? " — " + e.getMessage() : "");
            Ui.recordCmd(this, target, clsFull, cmd, false, msg, "مختبر Intent");
            return msg;
        }
    }

    private String deviceInfo() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        StringBuilder b = new StringBuilder();
        b.append("الجهاز: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
         .append(" (").append(Build.DEVICE).append(")\n");
        b.append("أندرويد: ").append(Build.VERSION.RELEASE)
         .append("  •  SDK: ").append(Build.VERSION.SDK_INT).append('\n');
        b.append("المعمارية ABI: ").append(String.join(", ", Build.SUPPORTED_ABIS)).append('\n');
        b.append("الشاشة: ").append(dm.widthPixels).append('×').append(dm.heightPixels)
         .append("  •  الكثافة: ").append(dm.densityDpi).append("dpi (×").append(dm.density).append(")\n");
        b.append("البصمة: ").append(Build.FINGERPRINT);
        return b.toString();
    }

    private void renderAppDetail() {
        final String pkg = selectedPkg;
        String label = Ui.appLabel(this, pkg);
        content.addView(h(label.isEmpty() ? pkg : label));
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        top.addView(Ui.btn(this, "→ رجوع", v -> { selectedPkg = null; selectedFullDetail = false; query = ""; render(); }));
        top.addView(Ui.btn(this, "صفحاته فقط", v -> { tab = "apps"; selectedFullDetail = false; query = ""; render(); }));
        content.addView(top);
        try {
            PackageManager pm = getPackageManager();
            int flags = PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES
                    | PackageManager.GET_RECEIVERS | PackageManager.GET_PROVIDERS
                    | PackageManager.GET_PERMISSIONS;
            PackageInfo pi = pm.getPackageInfo(pkg, flags);
            ApplicationInfo ai = pi.applicationInfo;
            LinearLayout card = Ui.card(this);
            long size = 0;
            try { size = new File(ai.sourceDir).length(); } catch (Exception ignored) {}
            StringBuilder b = new StringBuilder();
            b.append("الحزمة: ").append(pkg).append('\n');
            b.append("الإصدار: ").append(pi.versionName == null ? "?" : pi.versionName)
             .append(" (").append(pi.getLongVersionCode()).append(")\n");
            b.append("minSdk: ").append(ai.minSdkVersion)
             .append("  •  targetSdk: ").append(ai.targetSdkVersion).append('\n');
            b.append("حجم APK الأساسي: ").append(String.format(Locale.US, "%.1f", size / 1048576.0))
             .append(" MB (").append(size).append(" بايت)\n");
            b.append("أول تثبيت: ").append(dateStr(pi.firstInstallTime)).append('\n');
            b.append("آخر تحديث: ").append(dateStr(pi.lastUpdateTime)).append('\n');
            b.append("تطبيق نظام: ").append(Ui.isSystemApp(this, pkg) ? "نعم" : "لا").append('\n');
            b.append("الصفحات: ").append(pi.activities == null ? 0 : pi.activities.length)
             .append("  •  الخدمات: ").append(pi.services == null ? 0 : pi.services.length)
             .append("  •  المستقبلات: ").append(pi.receivers == null ? 0 : pi.receivers.length)
             .append("  •  المزودات: ").append(pi.providers == null ? 0 : pi.providers.length);
            card.addView(Ui.tv(this, b.toString(), 13, Ui.TEXT, false));
            final String summary = b.toString();
            LinearLayout r = Ui.row(this);
            r.addView(Ui.btn(this, "نسخ الملخص", v -> Ui.copy(this, "ملخص التطبيق", summary)));
            r.addView(Ui.btn(this, "معلوماته في الإعدادات", v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + pkg)));
                } catch (Exception e) { Ui.toast(this, "تعذّر الفتح"); }
            }));
            card.addView(r);
            content.addView(card);

            // permissions
            content.addView(h("الأذونات المطلوبة"));
            LinearLayout permCard = Ui.card(this);
            String[] perms = pi.requestedPermissions;
            if (perms == null || perms.length == 0) permCard.addView(Ui.tv(this, "لا أذونات مطلوبة.", 13, Ui.MUTED, false));
            else for (String perm : perms) {
                boolean dangerous = false;
                try {
                    PermissionInfo inf = pm.getPermissionInfo(perm, 0);
                    dangerous = (inf.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE)
                            == PermissionInfo.PROTECTION_DANGEROUS;
                } catch (Exception ignored) {}
                permCard.addView(Ui.tv(this, (dangerous ? "⚠ خطير  " : "عادي  ") + perm,
                        12, dangerous ? Ui.AMBER : Ui.MUTED, false));
            }
            content.addView(permCard);
        } catch (Exception e) {
            content.addView(note("تعذّرت قراءة التفاصيل: " + e.getClass().getSimpleName()));
        }
        content.addView(h("المكوّنات"));
        content.addView(note("شارة «مصدّر» تعني أن تطبيقًا آخر يستطيع طلبه. لا نشغّل أي مكوّن غير مصدّر ولا نتجاوز حماية — «جرّب فتح» للصفحات فقط وبـIntent عادي."));
        content.addView(searchBox("ابحث في المكوّنات…"));
        listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        fillComponents(listBox);
    }

    private void fillComponents(LinearLayout box) {
        final String pkg = selectedPkg;
        if (pkg == null) return;
        try {
            PackageManager pm = getPackageManager();
            int flags = PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES
                    | PackageManager.GET_RECEIVERS | PackageManager.GET_PROVIDERS;
            PackageInfo pi = pm.getPackageInfo(pkg, flags);
            String q = query.trim().toLowerCase();
            addComponentGroup(box, "الصفحات Activities", pi.activities, pkg, q, true);
            addComponentGroup(box, "الخدمات Services", pi.services, pkg, q, false);
            addComponentGroup(box, "المستقبلات Receivers", pi.receivers, pkg, q, false);
            if (pi.providers != null) {
                List<String[]> rows = new ArrayList<>();
                for (android.content.pm.ProviderInfo pr : pi.providers)
                    rows.add(new String[]{pr.name, pr.exported ? "1" : "0",
                            pr.authority == null ? "" : pr.authority});
                addRows(box, "المزودات Providers", rows, pkg, q, false);
            }
        } catch (Exception e) {
            box.addView(note("تعذّرت قراءة المكوّنات."));
        }
    }
    private void addComponentGroup(LinearLayout box, String title, android.content.pm.ComponentInfo[] arr,
                                   String pkg, String q, boolean isActivity) {
        List<String[]> rows = new ArrayList<>();
        if (arr != null) for (android.content.pm.ComponentInfo ci : arr) {
            boolean exp = ci instanceof ActivityInfo ? ((ActivityInfo) ci).exported
                    : ci instanceof ServiceInfo ? ((ServiceInfo) ci).exported : false;
            // receivers arrive as ActivityInfo too
            rows.add(new String[]{ci.name, exp ? "1" : "0", ""});
        }
        addRows(box, title, rows, pkg, q, isActivity);
    }
    private void addRows(LinearLayout box, String title, List<String[]> rows,
                         final String pkg, String q, boolean isActivity) {
        List<String[]> filtered = new ArrayList<>();
        for (String[] r : rows) if (q.isEmpty() || r[0].toLowerCase().contains(q)) filtered.add(r);
        if (filtered.isEmpty()) return;
        box.addView(h(title + " (" + filtered.size() + ")"));
        int shown = 0;
        for (final String[] r : filtered) {
            if (++shown > 100) { box.addView(note("… يُعرض أول 100، ضيّق البحث.")); break; }
            LinearLayout card = Ui.card(this);
            card.addView(Ui.tv(this, CodeGen.simpleName(r[0])
                    + ("1".equals(r[1]) ? "   •  مصدّر" : "   •  غير مصدّر"), 13, Ui.TEXT, true));
            card.addView(Ui.tv(this, r[0] + (r[2].isEmpty() ? "" : "\nauthority: " + r[2]), 11, Ui.MUTED, false));
            LinearLayout btns = Ui.row(this);
            btns.addView(Ui.btn(this, "نسخ الاسم", v -> Ui.copy(this, "اسم المكوّن", r[0])));
            if (isActivity) {
                final CodeGen.Page p = new CodeGen.Page(0, pkg, r[0], "", true,
                        Ui.isSystemApp(this, pkg), "1".equals(r[1]) ? 1 : 0);
                btns.addView(Ui.btn(this, "كود Kotlin", v ->
                        Ui.copy(this, "كود Kotlin", CodeGen.kotlinCode(pkg, r[0]))));
                btns.addView(Ui.btn(this, "جرّب فتح", v -> Ui.toast(this, Ui.tryOpen(this, pkg, r[0]))));
            }
            card.addView(btns);
            box.addView(card);
        }
    }

    // ---------- فحص العناصر ----------
    private void renderInspect() {
        content.addView(h(Store.inspectTitle.isEmpty() ? "فحص عناصر الشاشة" : Store.inspectTitle));
        content.addView(note("لقطة عند الطلب فقط لشجرة عناصر النافذة الحالية: الاسم البرمجي (resource-id) منفصلًا، النص، الوصف، الكلاس، الحدود، الخصائص. نصوص كلمات المرور مخفية تمامًا."));
        LinearLayout actions = Ui.row(this);
        actions.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        actions.addView(Ui.btn(this, "نسخ الكل", v -> Ui.copy(this, "عناصر الشاشة", Store.inspectSnapshot)));
        actions.addView(Ui.btn(this, "مشاركة", v -> Ui.shareText(this, "عناصر الشاشة", Store.inspectSnapshot)));
        actions.addView(Ui.btn(this, "→ رجوع", v -> { tab = "now"; render(); }));
        content.addView(actions);
        LinearLayout card = Ui.card(this);
        TextView t = Ui.tv(this, Store.inspectSnapshot.isEmpty()
                ? "لا لقطة بعد — من الفقاعة فوق التطبيق المطلوب اضغط «فحص عناصر الشاشة»."
                : Store.inspectSnapshot, 12, Ui.TEXT, false);
        t.setTextIsSelectable(true);
        card.addView(t);
        content.addView(card);
    }

    // ---------- كيف يعمل ----------
    private void renderHelp() {
        content.addView(h("كيف يعمل؟"));
        LinearLayout card = Ui.card(this);
        String[] lines = {
            "• خدمة إمكانية الوصول تخبرنا عند انتقالك لصفحة جديدة: اسم الحزمة واسم الصفحة (Activity) وعنوان النافذة، وعند ضغطك زرًا أو تركيزك على عنصر.",
            "• العائمة زر دائري صغير (~44dp) شبه شفاف ملتصق بالحافة نصف مخفي. ضغطة تفتح لوحة مدمجة أول وأوضح زر فيها «✕ إخفاء» يخفيها فورًا وترجع للزر الصغير، وتخفي نفسها بعد ثواني خمول (قابلة للضبط، لا تخفي أثناء تأكيد الإنهاء). ضغطة مطولة على الزر الصغير تخفي العائمة تمامًا وتعود من الإشعار أو التطبيق. الحجم والشفافية والالتصاق بالحافة من إعدادات العائمة بالرئيسية.",
            "• اللوحة تعرض سطرين منفصلين: سطر التطبيق والحزمة، وسطر الصفحة — ضغطة على أي سطر تنسخه، و▾ يفتح تفاصيل الكود وأمر ADB وتجربة الفتح وفحص العناصر. أثناء التسجيل الزر الصغير نفسه يبين نقطة حمراء نابضة والزمن.",
            "• السجل موزع حسب التطبيقات: كل تطبيق تدخل سجله وحده (نظرة عامة/خط زمني/صفحات/أزرار/أوامر ADB/جلسات) بدل كل الأحداث مخلوطة. بيانات الإصدارات السابقة تظهر فيه تلقائيًا.",
            "• كل فعل مرصود له «أمر مكافئ» مولّد مما حدث فعليًا: انتقال صفحة ← adb shell am start -n، ضغطة ← input tap بمركز حدود العنصر مع أبعاد الشاشة والاتجاه وقتها، مطولة ← input swipe بنفس النقطة 600ms، تمرير بمقدار مبلغ عنه ← input swipe. ما لا أمر صادق له (تركيز/اختيار/علامة/تمرير بلا مقدار) يظهر كتعليق تفسيري بلا أمر مخترع. أي جلسة تُصدَّر سكريبت إعادة تشغيل .sh مع sleep بفواصل الزمن النسبي وتحذير الإحداثيات/الصفحة غير المصدّرة.",
            "• أحداث جهاز مرصودة أثناء التسجيل: تشغيل/إطفاء شاشة وفتح قفل وتثبيت/حذف/تحديث تطبيقات، وUsageEvents (استئناف/إيقاف نشاط وتفاعل واختصار وتغيّر إعدادات) إن مُنح الوصول للاستخدام، مدمجة بلا تكرار مع إمكانية الوصول.",
            "• أوامر ADB التي تنفذها البرامج الأخرى: تطبيق عادي لا يستطيع التنصّت على أوامر shell الداخلية لتطبيق آخر أو عبر Shizuku أو من جهاز آخر — صندوق أندرويد يمنع ذلك. الطريق الحقيقي هنا: تطبيقنا نفسه عميل ADB على جهازك (127.0.0.1:5555 افتراضيًا، العنوان قابل للتعديل لجهاز ثانٍ بنفس الشبكة)، ينفّذ أوامرك ويسجّل كل أمر حرفيًا بمخرجاته ونتيجته وتطبيقه المستهدف، وأثناء الجلسة يبث logcat النظام الحقيقي ويلتقط الأسطر ذات الصلة منسوبة لتطبيقها مع حجب الأنماط الحساسة. إذن INTERNET لاتصال Socket بـ adbd جهازك فقط — لا خادم ولا وجهة خارجية. اقتران Wireless Debugging (SPAKE2/TLS) وShizuku مستقبل مسمى غير منفذ في v1.3.",
            "• فتح 5555: من كمبيوتر بأمر adb tcpip 5555؛ إعادة التشغيل تغلقه وتصحيح USB/اللاسلكي لازم مفعّل، وأول اتصال قبول بصمة RSA على شاشة الجهاز هو موافقة المالك. مفتاح RSA خاص بهذا التطبيق محفوظ داخليًا ولا يُصدَّر.",
            "• اسم الزر البرمجي (resource-id مثل btn_login) يظهر إن سمّاه مطوّر التطبيق. تطبيقات Compose/WebView غالبًا لا تُظهره — يظهر في Compose فقط إن فعّل المطوّر testTagAsResourceId. عند غيابه نكتب «لا يوجد اسم برمجي ظاهر» ولا نخترع اسمًا.",
            "• تطبيقات الصفحة الواحدة (Compose/Fragment) قد تبقى على نفس Activity أثناء تنقّل شاشاتها الداخلية — وقتها يساعدك عنوان النافذة وفحص العناصر وسجل الأحداث.",
            "• الصفحة غير المصدّرة (exported=false) لا يستطيع تطبيق آخر فتحها مباشرة، النظام يرفض. الحلول: فتح التطبيق من بدايته، Deep Link إن وُجد، أو ADB/root.",
            "• بعض التطبيقات (مثل البنوك) قد تحجب الفحص أو تخفي محتواها — نعرض ما يسمح به النظام فقط.",
            "• نعرف ما يظهر على الشاشة والأزرار المضغوطة والتنقّل، لا العمليات الداخلية الخفية أو الشبكة داخل تطبيق آخر.",
            "• الخصوصية: النصوص المكتوبة لا تُحفظ (يظهر «كتابة في حقل» فقط)، وكلمات المرور مخفية دائمًا، وأسطر logcat الحساسة محجوبة. كل البيانات محلية على هاتفك؛ إذن الإنترنت لاتصال ADB المحلي فقط ولا يُرسل شيء لأي خادم.",
            "• الوصول للاستخدام (Usage) بديل اختياري يعطي الحزمة فقط بدون اسم الصفحة؛ إمكانية الوصول هي التي تعطي الصفحة والأحداث.",
            "• جلسات التسجيل: زر «● بدء التسجيل» بلوحة العائمة أو بالرئيسية يبدأ خطًا زمنيًا واحدًا (صفحات + ضغطات بأسمائها البرمجية + أحداث جهاز + logcat إن اتصل ADB + علامات ⚑) بزمن نسبي ومطلق. أثناء التسجيل يبقى الزر الصغير بنقطة نابضة وزمن، وضغطته تفتح اللوحة (إيقاف مؤقت/علامة/إنهاء بتأكيد)، مع اهتزاز قصير. انقطاع ADB أثناء الجلسة يُسجَّل حدثًا وبقية التسجيل تتابع.",
            "• نطاق التسجيل يُختار قبل البدء ويُحفظ: «كل التطبيقات» أو «التطبيق الحالي فقط» (قفل على حزمة لحظة البدء؛ الخروج منها يُسجَّل كحدث خروج/عودة، وأحداث التطبيقات الأخرى لا تدخل الجلسة). الإيقاف المؤقت يظهر كفاصل واضح ولا يُحسب من زمن التسجيل الفعلي — نعرض الزمنين الفعلي والكلي.",
            "• الجلسة تُحفظ على هاتفك أثناء التسجيل عنصرًا بعنصر، فلو أُغلق التطبيق أو أُعيد تشغيل الهاتف تظهر «جلسة غير مكتملة» بخيارات استرجاع واستكمال/إنهاء وحفظ/حذف، وفترة الانقطاع لا تُحسب. الحد الأقصى 5000 عنصر للجلسة مع تنبيه عند الاقتراب وعند البلوغ — لا حذف صامت أبدًا.",
            "• إشعار ثابت أثناء التسجيل فيه أزرار إيقاف مؤقت/علامة/إنهاء؛ إذن الإشعارات اختياري يُطلب عند أول تسجيل من داخل التطبيق، والتسجيل يعمل بدونه (قد لا يظهر الإشعار فقط). إذن الاهتزاز للتنبيه القصير عند تغيّر حالة التسجيل فقط.",
            "• تصدير الجلسة: نص منظم (ملخص + مسار تنقّل + صفحات فريدة بأكواد Kotlin + أكثر الأزرار ضغطًا + الخط الزمني) أو JSON ببنية schemaVersion 1: session (الاسم/البدء/الانتهاء/النطاق/المدتان/العدّادات)، summary (navigationPath وuniquePages وtopButtons)، items (time وrelTotalMs وrelEffectiveMs بدون الإيقافات وkind وtypeAr وpackage وpage وlabel وresourceId وresourceIdShort وelementClass وnote). كل الأزمنة epoch milliseconds.",
        };
        for (String s : lines) {
            TextView t = Ui.tv(this, s, 14, Ui.TEXT, false);
            t.setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
            card.addView(t);
        }
        content.addView(card);
        // Developer credits and contact, same order as My Phone,
        // in this app's dark developer-tool style.
        content.addView(h("معلوماتي"));
        LinearLayout devWrap = new LinearLayout(this);
        devWrap.setOrientation(LinearLayout.VERTICAL);
        devWrap.setPadding(Ui.dp(this, 10), Ui.dp(this, 6),
                Ui.dp(this, 10), Ui.dp(this, 6));
        devWrap.addView(DevInfo.card(this, Ui.CARD, Ui.CARD2,
                Ui.TEXT, Ui.MUTED, 14));
        content.addView(devWrap);
    }
}
