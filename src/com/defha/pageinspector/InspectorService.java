package com.defha.pageinspector;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Captures current package + Activity and (optionally) user interaction events.
 * Privacy: typed text and password content are never stored or shown.
 */
public class InspectorService extends AccessibilityService {
    public static volatile InspectorService instance;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Recorder.init(this);
        DeviceEvents.ensureRegistered(this);
        Store.sessionEventCount = 0;
        Overlay.refresh(this);
        Store.notifyChanged();
    }
    @Override public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        // Capture just stopped: freeze a live recording as paused so the gap
        // is never counted as recording time.
        if (Recorder.isRecording()) Recorder.pause(this);
        Overlay.hide();
        Store.notifyChanged();
        return super.onUnbind(intent);
    }
    @Override public void onInterrupt() {}

    private String imePackage() {
        try {
            String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (s != null) { ComponentName cn = ComponentName.unflattenFromString(s); if (cn != null) return cn.getPackageName(); }
        } catch (Exception ignored) {}
        return "";
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) return;
        int type = event.getEventType();
        if (!Events.isTracked(type)) return;
        String pkg = String.valueOf(event.getPackageName());
        String cls = event.getClassName() != null ? String.valueOf(event.getClassName()) : "";
        boolean recording = Recorder.isRecording();

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (CodeGen.shouldIgnore(pkg, cls, imePackage())) return;
            if (!Store.tracking(this) && !recording) return;
            String title = "";
            if (event.getText() != null && !event.getText().isEmpty())
                title = Events.truncate(String.valueOf(event.getText().get(0)), 120);
            // Confirm Activity vs transient window honestly via PackageManager.
            boolean isActivity = false; int exported = -1;
            try {
                ActivityInfo ai = getPackageManager().getActivityInfo(new ComponentName(pkg, cls), 0);
                isActivity = true; exported = ai.exported ? 1 : 0;
            } catch (Exception ignored) { /* not a declared Activity: window/dialog */ }
            CodeGen.Page p = new CodeGen.Page(System.currentTimeMillis(), pkg, cls, title,
                    isActivity, Ui.isSystemApp(this, pkg), exported);
            Store.current = p;
            Events.Ev pageEv = buildEvent(type, pkg, cls, event, null);
            if (Store.tracking(this)) {
                if (isActivity) Store.addHistory(this, p);
                recordGeneral(pageEv);
            } else if (recording) {
                Store.lastEvent = pageEv;
            }
            // Session timeline gets the page transition itself (no duplicate event).
            DeviceEvents.notePage(pkg, p.time);
            if (recording) Recorder.onPage(p);
            Overlay.refresh(this);
            Store.notifyChanged();
            return;
        }

        // Interaction events. A live recording captures even if the general
        // toggles are off (explicit start = consent); general logs obey toggles.
        boolean general = Store.eventTracking(this) && Store.tracking(this);
        if (!general && !recording) return;
        if (CodeGen.OWN_PACKAGE.equals(pkg)) return;
        if (imePackage().equals(pkg)) return;
        String pageCls = (Store.current != null && pkg.equals(Store.current.pkg)) ? Store.current.cls : cls;
        Events.Ev e = buildEvent(type, pkg, pageCls, event, cls);
        if (general) recordGeneral(e);
        if (recording) {
            Store.lastEvent = e;
            if (type == Events.T_CLICKED || type == Events.T_LONG_CLICKED) Store.lastClick = e;
            Recorder.onEvent(e);
        }
        Overlay.refresh(this);
        Store.notifyChanged();
    }

    private void recordGeneral(Events.Ev e) {
        if (!Store.eventTracking(this)) return;
        if (Store.addEvent(this, e)) {
            Store.lastEvent = e;
            Store.sessionEventCount++;
            if (e.type == Events.T_CLICKED || e.type == Events.T_LONG_CLICKED) Store.lastClick = e;
        }
    }

    /** Build an event with the privacy gate applied (typed text/passwords never kept). */
    private Events.Ev buildEvent(int type, String pkg, String pageCls,
                                 AccessibilityEvent event, String elemClass) {
        AccessibilityNodeInfo src = null;
        String label = "", resId = "", ec = elemClass == null ? "" : elemClass;
        boolean password = false;
        int bl = 0, bt = 0, br = 0, bb = 0, scrollDx = 0, scrollDy = 0;
        try {
            src = event.getSource();
            if (src != null) {
                password = src.isPassword();
                if (src.getViewIdResourceName() != null) resId = src.getViewIdResourceName();
                if (ec.isEmpty() && src.getClassName() != null) ec = String.valueOf(src.getClassName());
                String text = src.getText() != null ? String.valueOf(src.getText()) : "";
                String desc = src.getContentDescription() != null ? String.valueOf(src.getContentDescription()) : "";
                label = Events.safeLabel(type, password, text, desc);
                Rect bounds = new Rect();
                src.getBoundsInScreen(bounds);
                bl = bounds.left; bt = bounds.top; br = bounds.right; bb = bounds.bottom;
            } else if (type != Events.T_TEXT_CHANGED && event.getText() != null && !event.getText().isEmpty()) {
                label = Events.safeLabel(type, false, String.valueOf(event.getText().get(0)), "");
            }
            if (password) { label = ""; }
        } catch (Exception ignored) {
        } finally { if (src != null) try { src.recycle(); } catch (Exception ignored) {} }
        if (type == Events.T_SCROLLED && android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                scrollDx = event.getScrollDeltaX();
                scrollDy = event.getScrollDeltaY();
            } catch (Exception ignored) {}
        }
        Events.Ev e = new Events.Ev(System.currentTimeMillis(), type, pkg, pageCls, label, resId, ec);
        e.bl = bl; e.bt = bt; e.br = br; e.bb = bb;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        e.sw = dm.widthPixels; e.sh = dm.heightPixels;
        e.orient = getResources().getConfiguration().orientation;
        e.scrollDx = scrollDx; e.scrollDy = scrollDy;
        return e;
    }

    /** Snapshot of current window element tree. Password text hidden. Bounded. */
    public String snapshot() {
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null) return "لا توجد نافذة نشطة يمكن فحصها الآن (قد يحجبها التطبيق الحالي).";
            StringBuilder b = new StringBuilder();
            int[] count = {0};
            walk(root, 0, b, count);
            if (count[0] >= 400) b.append("\n… توقّف عند 400 عنصر (حدّ أقصى حتى لا يعلّق الفحص).");
            return b.toString();
        } catch (Exception e) {
            return "تعذّر فحص العناصر: " + e.getClass().getSimpleName();
        } finally { if (root != null) try { root.recycle(); } catch (Exception ignored) {} }
    }

    private void walk(AccessibilityNodeInfo n, int depth, StringBuilder b, int[] count) {
        if (n == null || count[0] >= 400 || depth > 25) return;
        count[0]++;
        for (int i = 0; i < depth; i++) b.append("  ");
        b.append("• ").append(n.getClassName() != null ? CodeGen.simpleName(String.valueOf(n.getClassName())) : "?");
        String resId = n.getViewIdResourceName();
        if (resId != null && !resId.isEmpty())
            b.append("\n").append(indent(depth)).append("  الاسم البرمجي: ").append(Events.shortResId(resId))
             .append("  (").append(resId).append(')');
        else
            b.append("\n").append(indent(depth)).append("  الاسم البرمجي: لا يوجد اسم برمجي ظاهر لهذا العنصر");
        if (n.isPassword()) {
            b.append("\n").append(indent(depth)).append("  النص: [حقل كلمة مرور — مخفي]");
        } else {
            if (n.getText() != null && n.getText().length() > 0)
                b.append("\n").append(indent(depth)).append("  النص: «").append(Events.truncate(String.valueOf(n.getText()), 120)).append('»');
            if (n.getContentDescription() != null && n.getContentDescription().length() > 0)
                b.append("\n").append(indent(depth)).append("  الوصف: «").append(Events.truncate(String.valueOf(n.getContentDescription()), 120)).append('»');
        }
        Rect r = new Rect(); n.getBoundsInScreen(r);
        b.append("\n").append(indent(depth)).append("  الحدود: ").append(r.toShortString());
        StringBuilder flags = new StringBuilder();
        if (n.isClickable()) flags.append(" قابل-للضغط");
        if (n.isLongClickable()) flags.append(" ضغط-مطوّل");
        if (n.isScrollable()) flags.append(" قابل-للتمرير");
        if (n.isEditable()) flags.append(" قابل-للكتابة");
        if (n.isCheckable()) flags.append(n.isChecked() ? " محدّد" : " قابل-للتحديد");
        if (!n.isEnabled()) flags.append(" معطّل");
        if (flags.length() > 0) b.append("\n").append(indent(depth)).append("  الخصائص:").append(flags);
        b.append('\n');
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo child = n.getChild(i);
            walk(child, depth + 1, b, count);
            if (child != null) try { child.recycle(); } catch (Exception ignored) {}
            if (count[0] >= 400) return;
        }
    }
    private static String indent(int depth) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < depth; i++) b.append("  ");
        return b.toString();
    }
}
