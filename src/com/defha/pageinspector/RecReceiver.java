package com.defha.pageinspector;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Notification actions for the live recording session (not exported). */
public class RecReceiver extends BroadcastReceiver {
    public static final String PAUSE = "com.defha.pageinspector.REC_PAUSE";
    public static final String RESUME = "com.defha.pageinspector.REC_RESUME";
    public static final String MARKER = "com.defha.pageinspector.REC_MARKER";
    public static final String STOP = "com.defha.pageinspector.REC_STOP";
    public static final String SHOW_OVERLAY = "com.defha.pageinspector.SHOW_OVERLAY";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        Recorder.init(context);
        switch (intent.getAction()) {
            case PAUSE: {
                String err = Recorder.pause(context);
                if (err != null) Ui.toast(context, err);
                break;
            }
            case RESUME: {
                String err = Recorder.resume(context);
                if (err != null) Ui.toast(context, err);
                break;
            }
            case MARKER: {
                String msg = Recorder.marker(context);
                if (msg != null) Ui.toast(context, msg);
                break;
            }
            case STOP: {
                Sessions.Session s = Recorder.stop(context);
                if (s != null) Ui.toast(context, "حُفظت الجلسة: " + s.name
                        + " (" + Sessions.clock(s.effectiveAt(s.endedAt)) + ")");
                break;
            }
            case SHOW_OVERLAY:
                Overlay.show(context);
                break;
            default: break;
        }
    }
}
