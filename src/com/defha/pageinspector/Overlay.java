package com.defha.pageinspector;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Floating inspector, redesigned after the user's v1.1 verdict
 * («لسة بعيد عن المطلوب… بنافذة عائمة زر أول ما أضغطه تختفي ما تصير مزعجة»).
 *
 * Default state is ONE small round button (~44dp, semi-transparent)
 * snapped half-hidden to the nearest edge. A tap opens a compact panel
 * whose FIRST and clearest button is ✕ hide — one tap and the panel is
 * gone instantly, back to the small button. The panel also auto-hides
 * after idle seconds (configurable, never during stop confirmation).
 * Long-press on the small button hides the overlay completely; it
 * returns from the notification or the app.
 *
 * Panel: the two separate copyable lines (package / page), record
 * start/stop, pause and marker while recording, hide — nothing else
 * unless expanded with ▾. While recording the small button itself shows
 * a pulsing red ring/dot and a tiny timer.
 */
public final class Overlay {
    private Overlay() {}

    private static WindowManager wm;
    private static LinearLayout root;
    private static WindowManager.LayoutParams params;
    private static Context appCtx;
    private static boolean panelOpen;
    private static boolean expanded;
    private static boolean confirmEnd;
    private static String signature = "";
    private static TextView line1Tv, line2Tv, eventTv, timerTv, dotTv, countersTv, bubbleTimerTv;
    private static View bubbleDot;
    private static long lastTouchAt;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static boolean ticking, pulseOn;
    private static final int NOTIF_ID = 7105;
    private static final String CHANNEL = "overlay_hidden";

    /** Panel layout that reports every touch so auto-hide resets on use. */
    private static final class PanelLayout extends LinearLayout {
        PanelLayout(Context c) { super(c); }
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            lastTouchAt = System.currentTimeMillis();
            return super.dispatchTouchEvent(e);
        }
    }

    public static synchronized void refresh(Context ctx) {
        appCtx = ctx.getApplicationContext();
        Recorder.init(appCtx);
        DeviceEvents.ensureRegistered(appCtx);
        if (!Store.bubbleOn(appCtx) || Store.overlayHidden(appCtx)
                || !Settings.canDrawOverlays(appCtx)) { hideView(); return; }
        if (root == null) create();
        else if (!signature().equals(signature)) rebuild();
        else updateTexts();
        clampToScreen();
        ensureTicker();
    }

    /** Collapse panel to the small button (recording start, auto-hide, ✕). */
    public static synchronized void collapse(Context ctx) {
        appCtx = ctx.getApplicationContext();
        panelOpen = false; expanded = false; confirmEnd = false;
        refresh(appCtx);
    }

    /** Show again after a full hide (notification action / app button). */
    public static synchronized void show(Context ctx) {
        appCtx = ctx.getApplicationContext();
        Store.set(appCtx, "ovHidden", false);
        cancelHiddenNotification(appCtx);
        panelOpen = false;
        refresh(appCtx);
    }

    public static synchronized void hide() { hideView(); }
    public static boolean showing() { return root != null; }

    private static void hideView() {
        stopTicker();
        if (root != null && wm != null) {
            try { wm.removeView(root); } catch (Exception ignored) {}
        }
        root = null; panelOpen = false; expanded = false; confirmEnd = false;
        signature = "";
        line1Tv = line2Tv = eventTv = timerTv = dotTv = countersTv = bubbleTimerTv = null;
        bubbleDot = null;
    }

    private static String signature() {
        Sessions.Session s = Recorder.active;
        return (s == null ? "idle" : "rec" + s.state)
                + "|" + panelOpen + "|" + expanded + "|" + confirmEnd
                + "|" + Store.scope(appCtx)
                + "|" + Store.overlaySize(appCtx) + "|" + Store.overlayAlpha(appCtx)
                + "|" + (Store.current == null ? "nopage" : "page")
                + "|" + (Store.showEventLine(appCtx) && Store.lastEvent != null)
                + "|" + (s != null && s.nearCap()) + "|" + (s != null && s.truncated);
    }

    private static DisplayMetrics metrics() {
        return appCtx.getResources().getDisplayMetrics();
    }

    private static void create() {
        wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
        root = new PanelLayout(appCtx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        int x = Store.overlayX(appCtx), y = Store.overlayY(appCtx);
        DisplayMetrics dm = metrics();
        params.x = x >= 0 || x < 0 && Store.overlayY(appCtx) >= 0 ? x : dm.widthPixels;
        params.y = y >= 0 ? y : Ui.dp(appCtx, 140);
        rebuild();
        try { wm.addView(root, params); } catch (Exception e) { root = null; return; }
        snapToEdge(false);
    }

    private static int keepVisiblePx() { return Ui.dp(appCtx, 30); }

    private static void clampToScreen() {
        if (root == null || params == null) return;
        DisplayMetrics dm = metrics();
        int w = root.getWidth() > 0 ? root.getWidth() : Ui.dp(appCtx, 44);
        int h = root.getHeight() > 0 ? root.getHeight() : Ui.dp(appCtx, 44);
        int nx = Adb.clampPos(params.x, w, dm.widthPixels, keepVisiblePx());
        int ny = Adb.clampPos(params.y, h, dm.heightPixels, keepVisiblePx());
        if (nx != params.x || ny != params.y) {
            params.x = nx; params.y = ny;
            try { wm.updateViewLayout(root, params); } catch (Exception ignored) {}
        }
    }

    private static void snapToEdge(boolean save) {
        if (root == null || params == null || panelOpen) return;
        DisplayMetrics dm = metrics();
        int w = Ui.dp(appCtx, Adb.bubbleDp(Store.overlaySize(appCtx)));
        params.x = Adb.snapX(params.x, w, dm.widthPixels, keepVisiblePx(),
                Store.overlaySnap(appCtx));
        params.y = Adb.clampPos(params.y, w, dm.heightPixels, keepVisiblePx());
        try { wm.updateViewLayout(root, params); } catch (Exception ignored) {}
        if (save) Store.setOverlayPos(appCtx, params.x, params.y);
    }

    // ---------- ticker: pulse, timers, auto-hide ----------
    private static void ensureTicker() {
        if (ticking || root == null) return;
        if (!Recorder.isActive() && !panelOpen) return;
        ticking = true;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (root == null) { ticking = false; return; }
                pulseOn = !pulseOn;
                updateTexts();
                if (Adb.autoHideDue(lastTouchAt, System.currentTimeMillis(),
                        Store.overlayAutoHideSec(appCtx), panelOpen, confirmEnd)) {
                    panelOpen = false; expanded = false;
                    rebuild();
                    snapToEdge(true);
                }
                if (Recorder.isActive() || panelOpen) handler.postDelayed(this, 500);
                else ticking = false;
            }
        }, 500);
    }
    private static void stopTicker() {
        ticking = false;
        handler.removeCallbacksAndMessages(null);
    }

    private static String countersText(Sessions.Session s) {
        return "صفحات " + s.pageCount() + " • أحداث " + s.eventCount()
                + " • ضغطات " + s.clickCount() + " • علامات " + s.markerCount();
    }

    private static void updateTexts() {
        if (root == null) return;
        CodeGen.Page p = Store.current;
        if (line1Tv != null && p != null) {
            String label = Ui.appLabel(appCtx, p.pkg);
            line1Tv.setText("١) " + (label.isEmpty() ? p.pkg : label) + "\n" + p.pkg);
        }
        if (line2Tv != null && p != null)
            line2Tv.setText("٢) " + (p.isActivity ? "الصفحة: " : "النافذة: ")
                    + CodeGen.simpleName(p.cls) + "\n" + p.cls);
        if (eventTv != null && Store.lastEvent != null)
            eventTv.setText(eventLineText(Store.lastEvent));
        Sessions.Session s = Recorder.active;
        if (s != null) {
            String clock = Sessions.clock(s.effectiveAt(System.currentTimeMillis()));
            if (timerTv != null) timerTv.setText(clock);
            if (bubbleTimerTv != null) bubbleTimerTv.setText(clock);
            int dotColor = s.isPaused() ? Ui.AMBER
                    : (pulseOn ? 0xFFFF3B30 : 0xFF8E1F1A);
            if (dotTv != null) {
                dotTv.setText(s.isPaused() ? "❚❚" : "●");
                dotTv.setTextColor(dotColor);
            }
            if (bubbleDot != null) {
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(dotColor);
                bubbleDot.setBackground(g);
            }
            if (countersTv != null) countersTv.setText(countersText(s));
        }
    }

    private static String eventLineText(Events.Ev e) {
        StringBuilder s = new StringBuilder("آخر حدث: ").append(Events.summary(e));
        if (!e.resId.isEmpty()) s.append("\nالاسم البرمجي: ").append(Events.shortResId(e.resId));
        else if (e.type == Events.T_CLICKED || e.type == Events.T_LONG_CLICKED)
            s.append("\nلا يوجد اسم برمجي ظاهر لهذا العنصر");
        return s.toString();
    }

    // ---------- build ----------
    private static void rebuild() {
        if (root == null) return;
        signature = signature();
        root.removeAllViews();
        line1Tv = line2Tv = eventTv = timerTv = dotTv = countersTv = bubbleTimerTv = null;
        bubbleDot = null;
        if (confirmEnd && Recorder.isActive()) {
            root.setBackground(Ui.bg(0xF01A2130, 14, appCtx));
            root.setPadding(Ui.dp(appCtx, 8), Ui.dp(appCtx, 6), Ui.dp(appCtx, 8), Ui.dp(appCtx, 6));
            root.addView(confirmView());
        } else if (!panelOpen) {
            root.setBackground(null);
            root.setPadding(0, 0, 0, 0);
            root.addView(bubbleView());
        } else {
            root.setBackground(Ui.bg(0xF01A2130, 14, appCtx));
            root.setPadding(Ui.dp(appCtx, 8), Ui.dp(appCtx, 6), Ui.dp(appCtx, 8), Ui.dp(appCtx, 6));
            root.addView(panelView());
        }
        updateTexts();
        ensureTicker();
    }

    /** The one small round button — the whole overlay when idle. */
    private static View bubbleView() {
        int size = Ui.dp(appCtx, Adb.bubbleDp(Store.overlaySize(appCtx)));
        LinearLayout box = new LinearLayout(appCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        boolean rec = Recorder.isActive();
        g.setColor(rec ? 0xFF5A1A17 : 0xFF232D42);
        g.setStroke(Ui.dp(appCtx, rec ? 3 : 2), rec ? 0xFFFF3B30 : Ui.ACCENT);
        box.setBackground(g);
        box.setAlpha(Adb.bubbleAlpha(Store.overlayAlpha(appCtx)));
        box.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        if (rec) {
            bubbleDot = new View(appCtx);
            int d = Ui.dp(appCtx, 10);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(d, d);
            bubbleDot.setLayoutParams(dlp);
            box.addView(bubbleDot);
            bubbleTimerTv = Ui.tv(appCtx, "00:00", 9, Ui.TEXT, true);
            bubbleTimerTv.setGravity(Gravity.CENTER);
            box.addView(bubbleTimerTv);
        } else {
            TextView icon = Ui.tv(appCtx, "◎", 22, Ui.ACCENT, true);
            icon.setGravity(Gravity.CENTER);
            box.addView(icon);
        }
        attachBubbleTouch(box);
        return box;
    }

    private static void attachBubbleTouch(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY; int startX, startY; long downAt; boolean moved;
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = params.x; startY = params.y;
                        downAt = System.currentTimeMillis(); moved = false;
                        view.setAlpha(1f);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - downX);
                        int dy = (int) (e.getRawY() - downY);
                        if (Math.abs(dx) + Math.abs(dy) > Ui.dp(appCtx, 8)) moved = true;
                        if (moved) {
                            params.x = startX + dx; params.y = startY + dy;
                            clampToScreen();
                            try { wm.updateViewLayout(root, params); }
                            catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        view.setAlpha(Adb.bubbleAlpha(Store.overlayAlpha(appCtx)));
                        long held = System.currentTimeMillis() - downAt;
                        if (!moved && held > 600) {
                            hideCompletely();
                        } else if (!moved) {
                            panelOpen = true;
                            lastTouchAt = System.currentTimeMillis();
                            // pull fully on-screen for the panel
                            DisplayMetrics dm = metrics();
                            params.x = Adb.clampPos(params.x, Ui.dp(appCtx, 300),
                                    dm.widthPixels, Ui.dp(appCtx, 300));
                            if (params.x < 0) params.x = Ui.dp(appCtx, 6);
                            rebuild();
                            clampToScreen();
                            try { wm.updateViewLayout(root, params); }
                            catch (Exception ignored) {}
                        } else {
                            snapToEdge(true);
                        }
                        return true;
                }
                return false;
            }
        });
    }

    /** Long-press: gone completely; returns from notification or the app. */
    private static void hideCompletely() {
        boolean rec = Recorder.isActive();
        Store.set(appCtx, "ovHidden", true);
        hideView();
        showHiddenNotification(appCtx, rec);
        Ui.toast(appCtx, rec
                ? "أُخفيت العائمة تمامًا — التسجيل مستمر، أعدها من الإشعار أو التطبيق"
                : "أُخفيت العائمة تمامًا — أعدها من الإشعار أو التطبيق");
    }

    private static void showHiddenNotification(Context c, boolean recording) {
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL,
                        "العائمة المخفية", NotificationManager.IMPORTANCE_LOW);
                nm.createNotificationChannel(ch);
            }
            Intent show = new Intent(c, RecReceiver.class).setAction(RecReceiver.SHOW_OVERLAY);
            PendingIntent showPi = PendingIntent.getBroadcast(c, 7106, show,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent open = new Intent(c, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openPi = PendingIntent.getActivity(c, 7107, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_menu_view)
             .setContentTitle(recording ? "● التسجيل مستمر — العائمة مخفية"
                     : "كاشف الصفحة — العائمة مخفية")
             .setContentText("اضغط «إظهار العائمة» لإرجاع الزر الصغير")
             .setOngoing(true).setOnlyAlertOnce(true)
             .setContentIntent(openPi)
             .addAction(new Notification.Action.Builder(null, "إظهار العائمة", showPi).build());
            nm.notify(NOTIF_ID, b.build());
        } catch (Exception ignored) {
            // No notification permission: return route is the app itself.
        }
    }
    private static void cancelHiddenNotification(Context c) {
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {}
    }

    /** Compact panel: ✕ hide first, two lines, recording controls. */
    private static View panelView() {
        LinearLayout box = new LinearLayout(appCtx);
        box.setOrientation(LinearLayout.VERTICAL);

        // Header: drag grip + expand + FIRST/clearest ✕ hide
        LinearLayout head = Ui.row(appCtx);
        TextView grip = Ui.tv(appCtx, "⠿ كاشف الصفحة", 11, Ui.MUTED, true);
        head.addView(grip);
        TextView spacer = Ui.tv(appCtx, "", 11, Ui.MUTED, false);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        head.addView(spacer);
        TextView exp = Ui.tv(appCtx, expanded ? "▴" : "▾", 16, Ui.ACCENT, true);
        exp.setPadding(Ui.dp(appCtx, 10), Ui.dp(appCtx, 4), Ui.dp(appCtx, 10), Ui.dp(appCtx, 4));
        exp.setOnClickListener(v -> { expanded = !expanded; rebuild(); });
        head.addView(exp);
        Button hideBtn = Ui.btnColor(appCtx, "✕ إخفاء", Ui.REC_RED, v -> {
            panelOpen = false; expanded = false;
            rebuild();
            snapToEdge(true);
        });
        hideBtn.setTextSize(14);
        hideBtn.setMinHeight(Ui.dp(appCtx, 42));
        head.addView(hideBtn);
        attachDrag(head);
        box.addView(head);

        final CodeGen.Page p = Store.current;
        if (p == null) {
            box.addView(Ui.tv(appCtx, "بانتظار أول صفحة… تنقّل لأي تطبيق", 12, Ui.TEXT, false));
        } else {
            box.addView(lineRow(true));
            box.addView(lineRow(false));
            if (Store.showEventLine(appCtx) && Store.lastEvent != null) {
                eventTv = Ui.tv(appCtx, eventLineText(Store.lastEvent), 11, Ui.AMBER, false);
                eventTv.setPadding(0, Ui.dp(appCtx, 3), 0, 0);
                eventTv.setMaxWidth(Ui.dp(appCtx, 280));
                eventTv.setOnClickListener(v -> {
                    Events.Ev cur = Store.lastEvent;
                    if (cur != null && !cur.resId.isEmpty())
                        Ui.copy(appCtx, "الاسم البرمجي", Events.shortResId(cur.resId));
                });
                box.addView(eventTv);
            }
        }

        box.addView(Recorder.isActive() ? recordingPanel() : startPanel());
        if (expanded && p != null) box.addView(expandedCard(p));
        return box;
    }

    private static View lineRow(boolean first) {
        LinearLayout r = Ui.row(appCtx);
        r.setBackground(Ui.bg(Ui.CARD2, 10, appCtx));
        r.setPadding(Ui.dp(appCtx, 7), Ui.dp(appCtx, 4), Ui.dp(appCtx, 7), Ui.dp(appCtx, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(appCtx, 2), 0, Ui.dp(appCtx, 2));
        r.setLayoutParams(lp);
        TextView t = Ui.tv(appCtx, "", 11, Ui.TEXT, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        t.setMaxWidth(Ui.dp(appCtx, 240));
        r.addView(t);
        if (first) line1Tv = t; else line2Tv = t;
        TextView cp = Ui.tv(appCtx, "⧉", 16, Ui.ACCENT, true);
        cp.setPadding(Ui.dp(appCtx, 8), Ui.dp(appCtx, 5), Ui.dp(appCtx, 2), Ui.dp(appCtx, 5));
        r.addView(cp);
        View.OnClickListener l = v -> {
            CodeGen.Page cur = Store.current;
            if (cur == null) return;
            Ui.copy(appCtx, first ? "الحزمة" : "الصفحة", first ? cur.pkg : cur.cls);
        };
        r.setOnClickListener(l); t.setOnClickListener(l); cp.setOnClickListener(l);
        return r;
    }

    private static View startPanel() {
        LinearLayout box = new LinearLayout(appCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Ui.dp(appCtx, 4), 0, 0);
        LinearLayout scopeRow = Ui.row(appCtx);
        int scope = Store.scope(appCtx);
        scopeRow.addView(smallBtn((scope == Sessions.SCOPE_ALL ? "● " : "○ ") + "كل التطبيقات",
                Ui.CARD2, v -> { Store.setScope(appCtx, Sessions.SCOPE_ALL); rebuild(); }));
        scopeRow.addView(smallBtn((scope == Sessions.SCOPE_CURRENT ? "● " : "○ ") + "الحالي فقط",
                Ui.CARD2, v -> { Store.setScope(appCtx, Sessions.SCOPE_CURRENT); rebuild(); }));
        box.addView(scopeRow);
        Button start = Ui.btnColor(appCtx, "● بدء التسجيل", Ui.REC_RED, v -> {
            String err = Recorder.start(appCtx, Store.scope(appCtx));
            if (err != null) Ui.toast(appCtx, err);
            else Ui.toast(appCtx, "● بدأ التسجيل — الزر الصغير يبين الزمن، اضغطه للتحكم");
        });
        start.setTextSize(14);
        start.setMinHeight(Ui.dp(appCtx, 44));
        start.setLayoutParams(new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(start);
        return box;
    }

    private static View recordingPanel() {
        final Sessions.Session s = Recorder.active;
        LinearLayout box = new LinearLayout(appCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Ui.dp(appCtx, 4), 0, 0);
        box.setBackground(Ui.bg(Ui.REC_DARK, 12, appCtx));
        LinearLayout top = Ui.row(appCtx);
        top.setPadding(Ui.dp(appCtx, 8), Ui.dp(appCtx, 4), Ui.dp(appCtx, 8), 0);
        dotTv = Ui.tv(appCtx, "●", 16, 0xFFFF3B30, true);
        top.addView(dotTv);
        timerTv = Ui.tv(appCtx, "00:00", 18, Ui.TEXT, true);
        timerTv.setPadding(Ui.dp(appCtx, 6), 0, Ui.dp(appCtx, 6), 0);
        top.addView(timerTv);
        top.addView(Ui.tv(appCtx, s.isPaused() ? "متوقف مؤقتًا"
                : (s.scope == Sessions.SCOPE_CURRENT ? "الحالي فقط" : "كل التطبيقات"),
                11, Ui.MUTED, false));
        box.addView(top);
        countersTv = Ui.tv(appCtx, countersText(s), 11, Ui.TEXT, false);
        countersTv.setPadding(Ui.dp(appCtx, 8), Ui.dp(appCtx, 1), Ui.dp(appCtx, 8), 0);
        box.addView(countersTv);
        if (s.truncated)
            box.addView(warnText("⚠ بلغت الحد الأقصى (" + Sessions.MAX_ITEMS
                    + ") — عناصر جديدة لا تُسجَّل، ولم يُحذف شيء"));
        else if (s.nearCap())
            box.addView(warnText("⚠ اقتربت من الحد الأقصى (" + Sessions.MAX_ITEMS + " عنصر)"));
        LinearLayout btns = Ui.row(appCtx);
        btns.setPadding(Ui.dp(appCtx, 4), Ui.dp(appCtx, 3), Ui.dp(appCtx, 4), Ui.dp(appCtx, 4));
        btns.addView(smallBtn(s.isPaused() ? "▶ استئناف" : "❚❚ مؤقت", Ui.CARD2, v -> {
            String err = s.isPaused() ? Recorder.resume(appCtx) : Recorder.pause(appCtx);
            if (err != null) Ui.toast(appCtx, err);
        }));
        btns.addView(smallBtn("⚑ علامة", Ui.CARD2,
                v -> Ui.toast(appCtx, Recorder.marker(appCtx))));
        btns.addView(smallBtn("■ إنهاء", Ui.REC_RED, v -> { confirmEnd = true; rebuild(); }));
        box.addView(btns);
        return box;
    }

    private static TextView warnText(String s) {
        TextView t = Ui.tv(appCtx, s, 11, Ui.AMBER, true);
        t.setPadding(Ui.dp(appCtx, 8), Ui.dp(appCtx, 1), Ui.dp(appCtx, 8), 0);
        t.setMaxWidth(Ui.dp(appCtx, 280));
        return t;
    }

    private static Button smallBtn(String text, int color, View.OnClickListener l) {
        Button b = Ui.btnColor(appCtx, text, color, l);
        b.setTextSize(12);
        b.setMinHeight(Ui.dp(appCtx, 42));
        return b;
    }

    private static View confirmView() {
        final Sessions.Session s = Recorder.active;
        LinearLayout box = new LinearLayout(appCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = Ui.row(appCtx);
        dotTv = Ui.tv(appCtx, "●", 15, 0xFFFF3B30, true);
        top.addView(dotTv);
        timerTv = Ui.tv(appCtx, "00:00", 15, Ui.TEXT, true);
        timerTv.setPadding(Ui.dp(appCtx, 5), 0, Ui.dp(appCtx, 5), 0);
        top.addView(timerTv);
        top.addView(Ui.tv(appCtx, "إنهاء التسجيل وحفظ الجلسة؟", 13, Ui.TEXT, true));
        box.addView(top);
        countersTv = Ui.tv(appCtx, countersText(s), 11, Ui.MUTED, false);
        box.addView(countersTv);
        LinearLayout btns = Ui.row(appCtx);
        btns.addView(smallBtn("■ إنهاء وحفظ", Ui.REC_RED, v -> {
            confirmEnd = false; panelOpen = false;
            Sessions.Session done = Recorder.stop(appCtx);
            if (done != null) Ui.toast(appCtx, "حُفظت الجلسة: " + done.name
                    + " (" + Sessions.clock(done.effectiveAt(done.endedAt))
                    + "، صفحات " + done.pageCount() + "، ضغطات " + done.clickCount() + ")");
            rebuild();
            snapToEdge(true);
        }));
        btns.addView(smallBtn("إلغاء — أكمل", Ui.CARD2, v -> {
            confirmEnd = false; panelOpen = true;
            lastTouchAt = System.currentTimeMillis();
            rebuild();
        }));
        box.addView(btns);
        attachDrag(top);
        return box;
    }

    private static View expandedCard(final CodeGen.Page p) {
        LinearLayout box = new LinearLayout(appCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Ui.dp(appCtx, 4), 0, 0);
        StringBuilder info = new StringBuilder();
        info.append("ComponentName: ").append(CodeGen.component(p.pkg, p.cls)).append('\n');
        if (!p.title.isEmpty()) info.append("عنوان النافذة: ").append(p.title).append('\n');
        info.append("نظام: ").append(p.isSystem ? "نعم" : "لا")
            .append("  •  مصدّرة: ").append(p.exported == 1 ? "نعم" : p.exported == 0 ? "لا" : "؟");
        if (Store.lastClick != null) {
            info.append("\nآخر ضغطة: ").append(Events.summary(Store.lastClick));
            if (!Store.lastClick.resId.isEmpty())
                info.append("\nاسمها البرمجي: ").append(Events.shortResId(Store.lastClick.resId));
            String cmd = Adb.forEv(Store.lastClick);
            if (!cmd.isEmpty()) info.append('\n').append(cmd);
        }
        if (p.exported == 0) info.append("\nتنبيه: غير مصدّرة — لا يفتحها تطبيق آخر مباشرة.");
        TextView infoTv = Ui.tv(appCtx, info.toString(), 11, Ui.MUTED, false);
        infoTv.setMaxWidth(Ui.dp(appCtx, 280));
        box.addView(infoTv);
        LinearLayout r1 = Ui.row(appCtx);
        r1.addView(smallBtn("نسخ الكل", Ui.CARD2, v -> {
            CodeGen.Page cur = Store.current;
            if (cur != null) Ui.copy(appCtx, "كل التفاصيل",
                    CodeGen.allText(cur, Ui.appLabel(appCtx, cur.pkg)));
        }));
        r1.addView(smallBtn("Kotlin", Ui.CARD2, v -> {
            CodeGen.Page cur = Store.current;
            if (cur != null) Ui.copy(appCtx, "كود Kotlin", CodeGen.kotlinCode(cur.pkg, cur.cls));
        }));
        r1.addView(smallBtn("ADB", Ui.CARD2, v -> {
            CodeGen.Page cur = Store.current;
            if (cur != null) Ui.copy(appCtx, "أمر ADB", CodeGen.adbCommand(cur.pkg, cur.cls));
        }));
        box.addView(r1);
        LinearLayout r2 = Ui.row(appCtx);
        r2.addView(smallBtn("جرّب فتح", Ui.CARD2, v -> {
            CodeGen.Page cur = Store.current;
            if (cur != null) Ui.toast(appCtx, Ui.tryOpen(appCtx, cur.pkg, cur.cls));
        }));
        r2.addView(smallBtn("فحص العناصر", Ui.CARD2, v -> inspect()));
        box.addView(r2);
        TextView hint = Ui.tv(appCtx,
                "✕ يخفي اللوحة فورًا • اللوحة تخفي نفسها بعد خمول • ضغطة مطولة على الزر الصغير تخفي العائمة تمامًا وتعود من الإشعار/التطبيق",
                10, Ui.MUTED, false);
        hint.setMaxWidth(Ui.dp(appCtx, 280));
        box.addView(hint);
        ScrollView sv = new ScrollView(appCtx);
        sv.addView(box);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(appCtx, 300)));
        return sv;
    }

    static void inspect() {
        InspectorService s = InspectorService.instance;
        if (s == null) { Ui.toast(appCtx, "فعّل خدمة إمكانية الوصول أولًا"); return; }
        CodeGen.Page p = Store.current;
        Store.inspectTitle = p == null ? "فحص عناصر الشاشة"
                : "عناصر: " + Ui.appLabel(appCtx, p.pkg) + " — " + CodeGen.simpleName(p.cls);
        Store.inspectSnapshot = s.snapshot();
        panelOpen = false;
        Intent i = new Intent(appCtx, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra("tab", "inspect");
        appCtx.startActivity(i);
        refresh(appCtx);
    }

    private static void attachDrag(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY; int startX, startY; boolean moved;
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = params.x; startY = params.y; moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - downX);
                        int dy = (int) (e.getRawY() - downY);
                        if (Math.abs(dx) + Math.abs(dy) > Ui.dp(appCtx, 8)) moved = true;
                        if (moved) {
                            params.x = startX + dx; params.y = startY + dy;
                            clampToScreen();
                            try { wm.updateViewLayout(root, params); }
                            catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved) Store.setOverlayPos(appCtx, params.x, params.y);
                        return true;
                }
                return false;
            }
        });
    }
}
