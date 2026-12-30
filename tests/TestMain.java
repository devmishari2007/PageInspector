import com.defha.pageinspector.CodeGen;
import com.defha.pageinspector.Events;
import com.defha.pageinspector.Sessions;
import com.defha.pageinspector.Adb;
import com.defha.pageinspector.AdbWire;
import com.defha.pageinspector.Library;
import java.util.ArrayList;
import java.util.List;

public class TestMain {
    static int passed = 0, failed = 0;
    static void eq(Object want, Object got, String name) {
        if (want == null ? got == null : want.equals(got)) passed++;
        else { failed++; System.out.println("FAIL " + name + ": want=[" + want + "] got=[" + got + "]"); }
    }
    static void ok(boolean cond, String name) { eq(Boolean.TRUE, cond, name); }

    public static void main(String[] args) {
        // shortening / component
        eq(".MainActivity", CodeGen.shortClass("com.example.app", "com.example.app.MainActivity"), "short under pkg");
        eq(".ui.HomeActivity", CodeGen.shortClass("com.example.app", "com.example.app.ui.HomeActivity"), "short subpkg");
        eq("com.other.MainActivity", CodeGen.shortClass("com.example.app", "com.other.MainActivity"), "short foreign stays full");
        eq("com.example.app/.MainActivity", CodeGen.component("com.example.app", "com.example.app.MainActivity"), "component short");
        eq("com.example.app/com.other.Main", CodeGen.component("com.example.app", "com.other.Main"), "component full");
        eq("MainActivity", CodeGen.simpleName("com.example.app.MainActivity"), "simpleName");
        eq("MainActivity", CodeGen.simpleName("MainActivity"), "simpleName no dot");

        // code generation
        String k = CodeGen.kotlinCode("com.example.app", "com.example.app.MainActivity");
        ok(k.contains("setClassName(\"com.example.app\", \"com.example.app.MainActivity\")"), "kotlin setClassName");
        ok(k.contains("FLAG_ACTIVITY_NEW_TASK") && k.contains("startActivity(intent)"), "kotlin flags+start");
        String j = CodeGen.javaCode("com.example.app", "com.example.app.MainActivity");
        ok(j.contains("new Intent().setClassName(") && j.endsWith("startActivity(intent);"), "java code");
        eq("adb shell am start -n com.example.app/.MainActivity",
           CodeGen.adbCommand("com.example.app", "com.example.app.MainActivity"), "adb short form");
        eq("adb shell am start -n com.example.app/com.other.Main",
           CodeGen.adbCommand("com.example.app", "com.other.Main"), "adb full form");

        // filtering
        ok(CodeGen.shouldIgnore("com.defha.pageinspector", "com.defha.pageinspector.MainActivity", ""), "ignore own");
        ok(CodeGen.shouldIgnore("com.google.android.inputmethod.latin", "x.Y", "com.google.android.inputmethod.latin"), "ignore keyboard");
        ok(CodeGen.shouldIgnore("com.android.systemui", "x.Y", ""), "ignore systemui");
        ok(CodeGen.shouldIgnore("", "x.Y", ""), "ignore empty pkg");
        ok(CodeGen.shouldIgnore("com.example", "", ""), "ignore empty class");
        ok(!CodeGen.shouldIgnore("com.example", "com.example.MainActivity", "com.kb"), "keep normal app");
        ok(CodeGen.looksLikeWindow("android.app.Dialog"), "dialog looks window");
        ok(!CodeGen.looksLikeWindow("com.example.MainActivity"), "activity not window");

        // history codec + dedupe + cap
        CodeGen.Page p = new CodeGen.Page(123L, "com.example", "com.example.Main", "عنوان\tمع\nسطر", true, false, 1);
        CodeGen.Page q = CodeGen.decode(CodeGen.encode(p));
        eq(123L, q.time, "codec time"); eq("com.example", q.pkg, "codec pkg");
        eq("عنوان\tمع\nسطر", q.title, "codec title escaped roundtrip");
        eq(1, q.exported, "codec exported"); ok(q.isActivity && !q.isSystem, "codec flags");
        eq(null, CodeGen.decode("garbage"), "codec rejects garbage");
        List<CodeGen.Page> hist = new ArrayList<>();
        CodeGen.addToHistory(hist, new CodeGen.Page(1, "a.b", "a.b.One", "", true, false, 0));
        CodeGen.addToHistory(hist, new CodeGen.Page(2, "a.b", "a.b.One", "جديد", true, false, 0));
        eq(1, hist.size(), "consecutive duplicate merged");
        eq(2L, hist.get(0).time, "duplicate updates time");
        CodeGen.addToHistory(hist, new CodeGen.Page(3, "a.b", "a.b.Two", "", true, false, 0));
        eq(2, hist.size(), "different page added");
        eq("a.b.Two", hist.get(0).cls, "newest first");
        List<CodeGen.Page> big = new ArrayList<>();
        for (int i = 0; i < 520; i++)
            CodeGen.addToHistory(big, new CodeGen.Page(i, "a.b", "a.b.P" + i, "", true, false, 0));
        eq(CodeGen.MAX_HISTORY, big.size(), "history capped at 500");
        eq(1, CodeGen.filterHistory(hist, "two", pkg -> "").size(), "history filter by class");
        eq(2, CodeGen.filterHistory(hist, "", pkg -> "").size(), "history filter empty = all");
        String txt = CodeGen.historyToText(hist, pkg -> "تطبيقي", t -> "T" + t);
        ok(txt.contains("تطبيقي") && txt.contains("a.b/.Two"), "history text format");

        // allText
        String all = CodeGen.allText(p, "مثالي");
        ok(all.contains("الحزمة: com.example") && all.contains("Kotlin:") && all.contains("ADB:"), "allText sections");

        // events: classification
        eq("ضغط زر", Events.typeNameAr(Events.T_CLICKED), "event name click");
        eq("ضغط مطوّل", Events.typeNameAr(Events.T_LONG_CLICKED), "event name long");
        eq("كتابة في حقل", Events.typeNameAr(Events.T_TEXT_CHANGED), "event name typing");
        eq("انتقال صفحة", Events.typeNameAr(Events.T_WINDOW_STATE), "event name page");
        ok(Events.isTracked(Events.T_CLICKED) && Events.isTracked(Events.T_WINDOW_CONTENT), "tracked types");
        ok(!Events.isTracked(0x400), "untracked type rejected");

        // privacy: password + typed text never kept
        eq("", Events.safeLabel(Events.T_CLICKED, true, "secret123", "كلمة المرور"), "password label hidden");
        eq("", Events.safeLabel(Events.T_TEXT_CHANGED, false, "نص مكتوب", ""), "typed text hidden");
        eq("تسجيل الدخول", Events.safeLabel(Events.T_CLICKED, false, "تسجيل الدخول", ""), "button text kept");
        eq("بحث", Events.safeLabel(Events.T_CLICKED, false, "", "بحث"), "contentDesc fallback");
        eq("", Events.safeLabel(Events.T_CLICKED, false, null, null), "null label safe");

        // resource-id names
        eq("btn_login", Events.shortResId("com.example:id/btn_login"), "short res id");
        eq("btn_login", Events.shortResId("btn_login"), "short res id bare");
        Events.Ev click = new Events.Ev(10, Events.T_CLICKED, "com.example", "com.example.Login",
                "دخول", "com.example:id/btn_login", "android.widget.Button");
        ok(Events.summary(click).contains("ضغط زر") && Events.summary(click).contains("دخول"), "event summary");
        Events.Ev noLabel = new Events.Ev(11, Events.T_CLICKED, "com.example", "com.example.Login",
                "", "com.example:id/btn_login", "android.widget.Button");
        ok(Events.summary(noLabel).contains("btn_login"), "summary falls back to programmatic name");

        // event codec + throttle + cap
        Events.Ev back = Events.decode(Events.encode(click));
        eq("btn_login", Events.shortResId(back.resId), "event codec resId");
        eq("دخول", back.label, "event codec label");
        List<Events.Ev> evs = new ArrayList<>();
        ok(Events.addThrottled(evs, new Events.Ev(1000, Events.T_WINDOW_CONTENT, "a.b", "a.b.M", "", "", ""), 1500), "content change first kept");
        ok(!Events.addThrottled(evs, new Events.Ev(1500, Events.T_WINDOW_CONTENT, "a.b", "a.b.M", "", "", ""), 1500), "content flood throttled");
        ok(Events.addThrottled(evs, new Events.Ev(3000, Events.T_WINDOW_CONTENT, "a.b", "a.b.M", "", "", ""), 1500), "content after window kept");
        ok(Events.addThrottled(evs, new Events.Ev(3100, Events.T_CLICKED, "a.b", "a.b.M", "زر", "", ""), 1500), "clicks never throttled");
        List<Events.Ev> many = new ArrayList<>();
        for (int i = 0; i < 900; i++)
            Events.addThrottled(many, new Events.Ev(i, Events.T_CLICKED, "a.b", "a.b.M", "x" + i, "", ""), 1500);
        eq(Events.MAX_EVENTS, many.size(), "events capped at 800");
        eq(1, Events.filter(evs, "ضغط").size(), "event filter by type name");
        String evTxt = Events.toText(evs, t -> "T" + t);
        ok(evTxt.contains("a.b/.M"), "event text has component");


        // ===== recording sessions (v1.1) =====
        // formatting
        eq("00:00", Sessions.clock(0), "clock zero");
        eq("00:12", Sessions.clock(12999), "clock mm:ss floors");
        eq("01:05", Sessions.clock(65000), "clock minutes");
        eq("1:02:03", Sessions.clock(3723000), "clock hours");
        eq("+00:12", Sessions.rel(12000), "relative format");
        ok(Sessions.autoName("واتساب", 0).startsWith("واتساب — "), "auto name with app");
        ok(Sessions.autoName("", 0).startsWith("جلسة تسجيل — "), "auto name fallback");

        // basic lifecycle + relative/effective time with pause
        Sessions.Session ses = Sessions.create("s1", 100000, Sessions.SCOPE_ALL, "", "");
        eq(Sessions.ST_RECORDING, ses.state, "session starts recording");
        ses.startItem(100000, "com.example", "com.example.Main");
        eq(1, ses.addPage(100000, "com.example", "com.example.Main", "").size(), "first page recorded");
        eq(0, ses.addPage(101000, "com.example", "com.example.Main", "").size(), "consecutive duplicate page merged");
        Sessions.Item clickIt = ses.addEvent(112000, Events.T_CLICKED, "com.example",
                "com.example.Main", "دخول", "com.example:id/btn_login", "android.widget.Button");
        ok(clickIt != null, "click recorded");
        eq(12000L, clickIt.relEffectiveMs, "click relative effective +00:12");
        eq(12000L, clickIt.relTotalMs, "click relative total");
        Sessions.Item mk = ses.marker(115000, "com.example", "com.example.Main");
        eq("علامة 1", mk.note, "marker numbered");
        ses.pause(120000);
        eq(Sessions.ST_PAUSED, ses.state, "paused state");
        eq(null, ses.addEvent(125000, Events.T_CLICKED, "com.example", "com.example.Main",
                "x", "", ""), "no events while paused");
        eq(0, ses.addPage(125000, "com.example", "com.example.Other", "").size(),
                "no pages while paused");
        eq(20000L, ses.effectiveAt(150000), "effective excludes live pause");
        eq(50000L, ses.totalAt(150000), "total includes pause");
        Sessions.Item resumed = ses.resume(150000);
        eq("30000", resumed.note, "resume carries pause duration");
        ok(Sessions.itemTitle(resumed).contains("00:30"), "resume title shows pause duration");
        Sessions.Item after = ses.addEvent(155000, Events.T_CLICKED, "com.example",
                "com.example.Main", "التالي", "com.example:id/btn_next", "android.widget.Button");
        eq(25000L, after.relEffectiveMs, "effective after resume excludes 30s pause");
        eq(55000L, after.relTotalMs, "total after resume includes pause");
        ses.end(160000);
        eq(Sessions.ST_FINISHED, ses.state, "finished state");
        eq(30000L, ses.effectiveAt(999999), "finished effective frozen");
        eq(60000L, ses.totalAt(999999), "finished total frozen");
        eq(null, ses.end(161000), "double end rejected");
        eq(null, ses.pause(161000), "pause after end rejected");
        eq(1, ses.pageCount(), "counter pages");
        eq(2, ses.clickCount(), "counter clicks");
        eq(1, ses.markerCount(), "counter markers");

        // end while paused: trailing pause excluded from effective
        Sessions.Session ses2 = Sessions.create("s2", 0, Sessions.SCOPE_ALL, "", "");
        ses2.startItem(0, "", "");
        ses2.pause(10000);
        ses2.end(40000);
        eq(10000L, ses2.effectiveAt(40000), "end while paused effective");
        eq(40000L, ses2.totalAt(40000), "end while paused total");

        // scope: current app only — exit/return, other apps excluded
        Sessions.Session scoped = Sessions.create("s3", 0, Sessions.SCOPE_CURRENT,
                "com.target", "المستهدف");
        scoped.startItem(0, "com.target", "com.target.Main");
        scoped.addPage(0, "com.target", "com.target.Main", "");
        ok(scoped.addEvent(1000, Events.T_CLICKED, "com.target", "com.target.Main",
                "زر", "com.target:id/b1", "android.widget.Button") != null, "scoped own click kept");
        eq(null, scoped.addEvent(2000, Events.T_CLICKED, "com.other", "com.other.Main",
                "زر", "", ""), "scoped other-app event excluded");
        List<Sessions.Item> exit = scoped.addPage(3000, "com.other", "com.other.Main", "");
        eq(1, exit.size(), "exit recorded once");
        eq(Sessions.K_EXIT, exit.get(0).kind, "exit kind");
        eq(0, scoped.addPage(4000, "com.other", "com.other.Two", "").size(),
                "other-app pages not recorded while out");
        eq(null, scoped.addEvent(4500, Events.T_CLICKED, "com.other", "com.other.Two",
                "x", "", ""), "other-app events not recorded while out");
        List<Sessions.Item> backItems = scoped.addPage(5000, "com.target", "com.target.Detail", "");
        eq(2, backItems.size(), "return + page recorded");
        eq(Sessions.K_RETURN, backItems.get(0).kind, "return kind");
        eq(Sessions.K_PAGE, backItems.get(1).kind, "return page kind");
        eq(2, scoped.pageCount(), "scoped page count excludes other app");
        scoped.end(6000);

        // content-change throttle inside session
        Sessions.Session thr = Sessions.create("s4", 0, Sessions.SCOPE_ALL, "", "");
        thr.startItem(0, "", "");
        ok(thr.addEvent(1000, Events.T_WINDOW_CONTENT, "a.b", "a.b.M", "", "", "") != null,
                "session content first kept");
        eq(null, thr.addEvent(1500, Events.T_WINDOW_CONTENT, "a.b", "a.b.M", "", "", ""),
                "session content flood throttled");
        ok(thr.addEvent(3000, Events.T_WINDOW_CONTENT, "a.b", "a.b.M", "", "", "") != null,
                "session content after window kept");
        ok(thr.addEvent(3100, Events.T_CLICKED, "a.b", "a.b.M", "زر", "", "") != null,
                "session clicks never throttled");
        thr.end(4000);

        // cap: no silent deletion, markers still fit, truncated flag
        Sessions.Session bigSes = Sessions.create("s5", 0, Sessions.SCOPE_ALL, "", "");
        bigSes.startItem(0, "", "");
        for (int i = 0; i < Sessions.MAX_ITEMS + 50; i++)
            bigSes.addEvent(i, Events.T_CLICKED, "a.b", "a.b.M", "x" + i, "", "");
        eq(Sessions.MAX_ITEMS, bigSes.items.size(), "session capped at MAX_ITEMS");
        ok(bigSes.truncated, "truncated flag set at cap");
        ok(bigSes.nearCap() && bigSes.atCap(), "near/at cap predicates");
        ok(bigSes.marker(999999, "a.b", "a.b.M") != null, "marker still fits past cap");
        ok(bigSes.end(1000000) != null, "end still fits past cap");

        // codec roundtrip incl. name/truncated/pause accounting
        Sessions.Session rt = Sessions.create("s6", 1000, Sessions.SCOPE_CURRENT,
                "com.target", "المستهدف");
        rt.name = "جلسة\tباسم\nخاص";
        rt.startItem(1000, "com.target", "com.target.Main");
        rt.addPage(1000, "com.target", "com.target.Main", "");
        rt.addEvent(2000, Events.T_CLICKED, "com.target", "com.target.Main",
                "دخول «خاص»", "com.target:id/btn_login", "android.widget.Button");
        rt.pause(3000); rt.resume(13000); rt.marker(14000, "com.target", "com.target.Main");
        rt.end(20000);
        Sessions.Session rtBack = Sessions.decode(Sessions.encodeAll(rt));
        eq("s6", rtBack.id, "codec session id");
        eq("جلسة\tباسم\nخاص", rtBack.name, "codec name escaped roundtrip");
        eq(Sessions.SCOPE_CURRENT, rtBack.scope, "codec scope");
        eq("com.target", rtBack.targetPkg, "codec target");
        eq(Sessions.ST_FINISHED, rtBack.state, "codec finished state");
        eq(rt.items.size(), rtBack.items.size(), "codec item count");
        eq(9000L, rtBack.effectiveAt(20000), "codec pause accounting effective");
        eq(19000L, rtBack.totalAt(20000), "codec total");
        eq("btn_login", Events.shortResId(rtBack.items.get(2).resId), "codec resId");
        eq(null, Sessions.decode("garbage\nmore"), "codec rejects missing header");
        eq(null, Sessions.decode(null), "codec rejects null");

        // incomplete session + recovery: dead gap becomes pause, not recording
        Sessions.Session inc = Sessions.create("s7", 0, Sessions.SCOPE_ALL, "", "");
        inc.startItem(0, "a.b", "a.b.Main");
        inc.addPage(0, "a.b", "a.b.Main", "");
        inc.addEvent(5000, Events.T_CLICKED, "a.b", "a.b.Main", "زر", "a.b:id/b", "android.widget.Button");
        Sessions.Session incBack = Sessions.decode(Sessions.encodeAll(inc));
        eq(Sessions.ST_RECORDING, incBack.state, "unfinished decodes as recording (incomplete)");
        Sessions.Item gap = incBack.recoverPause();
        ok(gap != null && gap.kind == Sessions.K_PAUSE, "recovery inserts pause separator");
        eq(5000L, gap.time, "recovery pause backdated to last activity");
        eq(Sessions.ST_PAUSED, incBack.state, "recovered session paused");
        eq(5000L, incBack.effectiveAt(3600000), "dead gap excluded from effective");
        incBack.resume(3600000);
        Sessions.Item post = incBack.addEvent(3605000, Events.T_CLICKED, "a.b", "a.b.Main",
                "بعد", "", "");
        eq(10000L, post.relEffectiveMs, "effective continues after recovery");
        incBack.end(3610000);
        eq(15000L, incBack.effectiveAt(3610000), "recovered session final effective");
        // paused-at-kill stays paused with original pause start
        Sessions.Session pk = Sessions.create("s8", 0, Sessions.SCOPE_ALL, "", "");
        pk.startItem(0, "", ""); pk.pause(10000);
        Sessions.Session pkBack = Sessions.decode(Sessions.encodeAll(pk));
        eq(Sessions.ST_PAUSED, pkBack.state, "paused-at-kill decodes paused");
        eq(null, pkBack.recoverPause(), "no extra separator when already paused");
        eq(10000L, pkBack.effectiveAt(999999), "paused-at-kill effective frozen");

        // summary: nav path, unique pages, top buttons, filter
        Sessions.Session sum = Sessions.create("s9", 0, Sessions.SCOPE_ALL, "", "");
        sum.startItem(0, "a.b", "a.b.Home");
        sum.addPage(0, "a.b", "a.b.Home", "");
        sum.addPage(1000, "a.b", "a.b.Detail", "");
        sum.addPage(2000, "a.b", "a.b.Home", "");
        sum.addEvent(3000, Events.T_CLICKED, "a.b", "a.b.Home", "دخول", "a.b:id/btn_login", "android.widget.Button");
        sum.addEvent(4000, Events.T_CLICKED, "a.b", "a.b.Home", "دخول", "a.b:id/btn_login", "android.widget.Button");
        sum.addEvent(5000, Events.T_CLICKED, "a.b", "a.b.Home", "بحث", "", "android.widget.ImageButton");
        sum.marker(6000, "a.b", "a.b.Home");
        sum.end(7000);
        eq("Home ← Detail ← Home", Sessions.navPathText(sum), "nav path order");
        eq(2, Sessions.uniquePages(sum).size(), "unique pages count");
        eq("2", Sessions.uniquePages(sum).get(0)[2], "unique page visits counted");
        List<String[]> top = Sessions.topButtons(sum, 10);
        eq(2, top.size(), "top buttons groups");
        eq("a.b:id/btn_login", top.get(0)[1], "top button is most pressed");
        eq("2", top.get(0)[2], "top button count");
        eq(3, Sessions.filter(sum, 1, "").size(), "filter pages");
        eq(3, Sessions.filter(sum, 2, "").size(), "filter clicks");
        eq(1, Sessions.filter(sum, 3, "").size(), "filter markers");
        eq(1, Sessions.filter(sum, 0, "btn_login").size() >= 1
                ? Sessions.filter(sum, 2, "btn_login").size() == 2 ? 1 : 0 : 0, "filter query by resId");
        eq(sum.items.size(), Sessions.filter(sum, 0, "").size(), "filter all");

        // export text + JSON (escaping, structure, honest no-name)
        String expTxt = Sessions.exportText(sum, 7000);
        ok(expTxt.contains("مسار التنقّل") && expTxt.contains("Home ← Detail ← Home"), "export text path");
        ok(expTxt.contains("a.b/.Home") && expTxt.contains("setClassName"), "export text unique+kotlin");
        ok(expTxt.contains("btn_login"), "export text programmatic name");
        ok(expTxt.contains("لا يوجد اسم برمجي ظاهر"), "export text honest no-name");
        ok(expTxt.contains("+00:03"), "export text relative time");
        String json = Sessions.exportJson(sum, 7000);
        ok(json.contains("\"schemaVersion\": 1"), "json schema version");
        ok(json.contains("\"scope\": \"all\""), "json scope");
        ok(json.contains("\"navigationPath\": [\"Home\", \"Detail\", \"Home\"]"), "json nav path");
        ok(json.contains("\"resourceIdShort\": \"btn_login\""), "json resId short");
        ok(json.contains("\"kind\": \"marker\""), "json marker kind");
        ok(json.contains("\"relEffectiveMs\": 3000"), "json relative effective");
        Sessions.Session esc = Sessions.create("s10", 0, Sessions.SCOPE_ALL, "", "");
        esc.name = "اسم \"باقتباس\" \\ وسطر\nجديد";
        esc.startItem(0, "", "");
        esc.addEvent(1000, Events.T_CLICKED, "a.b", "a.b.M", "نص \"خاص\"", "", "");
        esc.end(2000);
        String escJson = Sessions.exportJson(esc, 2000);
        ok(escJson.contains("\\\"باقتباس\\\""), "json escapes quotes");
        ok(escJson.contains("\\\\ وسطر\\nجديد"), "json escapes backslash+newline");
        ok(!escJson.contains("نص \"خاص\""), "json no raw quote in label");
        String itemTxt = Sessions.itemToText(sum.items.get(4));
        ok(itemTxt.contains("+00:03") && itemTxt.contains("btn_login"), "single item copy text");



        // ===== v1.2: ADB equivalents from bounds/events =====
        eq("adb shell input tap 540 1200",
           Adb.forEvent(Events.T_CLICKED, "a.b", "a.b.M", 440, 1100, 640, 1300, 0, 0),
           "tap center of bounds");
        eq("adb shell input swipe 540 1200 540 1200 600",
           Adb.forEvent(Events.T_LONG_CLICKED, "a.b", "a.b.M", 440, 1100, 640, 1300, 0, 0),
           "long press swipe same point");
        eq("", Adb.forEvent(Events.T_CLICKED, "a.b", "a.b.M", 0, 0, 0, 0, 0, 0),
           "click without bounds: no invented command");
        ok(Adb.commentForEvent(Events.T_CLICKED, 0, 0, 0, 0, 0, 0).contains("لا أمر"),
           "click without bounds explained");
        eq("adb shell am start -n a.b/.M",
           Adb.forEvent(Events.T_WINDOW_STATE, "a.b", "a.b.M", 0, 0, 0, 0, 0, 0),
           "page transition command");
        eq("adb shell input swipe 540 1000 540 600 300",
           Adb.forEvent(Events.T_SCROLLED, "a.b", "a.b.M", 0, 0, 1080, 2000, 0, 400),
           "scroll delta becomes opposite swipe");
        eq("", Adb.forEvent(Events.T_SCROLLED, "a.b", "a.b.M", 0, 0, 1080, 2000, 0, 0),
           "scroll without delta: no invented distance");
        ok(Adb.commentForEvent(Events.T_SCROLLED, 0, 0, 1080, 2000, 0, 0).contains("لا نخترع"),
           "scroll without delta explained");
        eq("", Adb.forEvent(Events.T_FOCUSED, "a.b", "a.b.M", 0, 0, 100, 100, 0, 0),
           "focus has no command");
        ok(Adb.commentForEvent(Events.T_FOCUSED, 0, 0, 0, 0, 0, 0).contains("تركيز"),
           "focus explained");
        eq("", Adb.forEvent(Events.T_TEXT_CHANGED, "a.b", "a.b.M", 0, 0, 100, 100, 0, 0),
           "typing never becomes input text");
        ok(Events.isTracked(Events.T_SCROLLED), "scroll tracked");
        eq("تمرير", Events.typeNameAr(Events.T_SCROLLED), "scroll name");
        eq("تشغيل الشاشة", Events.typeNameAr(Events.DEV_SCREEN_ON), "device event name");
        ok(Events.isDevice(Events.DEV_PKG_ADDED) && !Events.isDevice(Events.T_CLICKED),
           "device type classification");

        // event codec with bounds + old v1.1 line migration
        Events.Ev bounded = new Events.Ev(10, Events.T_CLICKED, "a.b", "a.b.M",
                "زر", "a.b:id/b1", "android.widget.Button");
        bounded.bl = 1; bounded.bt = 2; bounded.br = 101; bounded.bb = 202;
        bounded.sw = 1080; bounded.sh = 2400; bounded.orient = 1;
        Events.Ev boundedBack = Events.decode(Events.encode(bounded));
        eq(101, boundedBack.br, "event codec bounds roundtrip");
        eq(2400, boundedBack.sh, "event codec screen roundtrip");
        Events.Ev oldEv = Events.decode("10\t1\ta.b\ta.b.M\tزر\ta.b:id/b1\tandroid.widget.Button");
        ok(oldEv != null && oldEv.br == 0 && oldEv.sw == 0, "v1.1 event line migrates with unknown bounds");
        eq("", Adb.forEv(oldEv), "migrated click has no invented tap");

        // session item codec with bounds + old line migration + device/logcat/adbcmd
        Sessions.Session bs = Sessions.create("sb", 0, Sessions.SCOPE_ALL, "", "");
        bs.startItem(0, "a.b", "a.b.M");
        Sessions.Item bIt = bs.addEvent(1000, Events.T_CLICKED, "a.b", "a.b.M", "زر",
                "a.b:id/b1", "android.widget.Button", 0, 0, 200, 100, 1080, 2400, 1, 0, 0);
        eq("adb shell input tap 100 50", Adb.forItem(bIt), "session item tap command");
        ok(bs.addDevice(2000, Events.DEV_SCREEN_ON, "", "", "") != null, "device item recorded");
        ok(bs.addLogcat(3000, "a.b", "a.b.M", "ActivityTaskManager: START password=hunter2") != null,
           "logcat item recorded");
        ok(!bs.items.get(bs.items.size() - 1).note.contains("hunter2"), "logcat sensitive redacted in session");
        ok(bs.addAdbCommand(4000, "a.b", "pm list packages", "✓ نجح") != null, "adb cmd item recorded");
        eq("adb shell pm list packages", Adb.forItem(bs.items.get(bs.items.size() - 1)),
           "adb cmd item command");
        bs.end(5000);
        Sessions.Session bsBack = Sessions.decode(Sessions.encodeAll(bs));
        eq(bs.items.size(), bsBack.items.size(), "v1.2 session codec count");
        eq(200, bsBack.items.get(1).br, "v1.2 session bounds roundtrip");
        eq(Sessions.K_LOGCAT, bsBack.items.get(3).kind, "logcat kind roundtrip");
        String oldSession = "H\tsold\t0\t0\t\tجلسة قديمة\t\n"
                + "I\t0\t0\t0\t1\t0\ta.b\ta.b.M\t\t\t\tالنطاق: كل التطبيقات\n"
                + "I\t1000\t1000\t1000\t2\t0\ta.b\ta.b.M\t\t\t\t\n"
                + "I\t2000\t2000\t2000\t3\t1\ta.b\ta.b.M\tزر\ta.b:id/b1\tandroid.widget.Button\t\n"
                + "I\t3000\t3000\t3000\t9\t0\t\t\t\t\t\tانتهى التسجيل\n";
        Sessions.Session oldBack = Sessions.decode(oldSession);
        ok(oldBack != null && oldBack.items.size() == 4, "v1.1 session file migrates");
        eq("adb shell am start -n a.b/.M", Adb.forItem(oldBack.items.get(1)),
           "migrated page still has command");
        eq("", Adb.forItem(oldBack.items.get(2)), "migrated click no invented tap");
        ok(Sessions.exportJson(bs, 5000).contains("\"adbCommand\": \"adb shell input tap 100 50\""),
           "json carries adbCommand");
        ok(Sessions.itemToText(bIt).contains("input tap 100 50"), "item text carries command");

        // replay script: order, sleep cap, comments, warnings
        Sessions.Session rp = Sessions.create("sr", 0, Sessions.SCOPE_ALL, "", "");
        rp.startItem(0, "a.b", "a.b.Home");
        rp.addPage(0, "a.b", "a.b.Home", "");
        rp.addEvent(2000, Events.T_CLICKED, "a.b", "a.b.Home", "دخول", "a.b:id/btn_login",
                "android.widget.Button", 400, 1000, 680, 1100, 1080, 2400, 1, 0, 0);
        rp.marker(3000, "a.b", "a.b.Home");
        rp.addPage(60000, "a.b", "a.b.Detail", "");
        rp.end(61000);
        String script = Adb.replayScript(rp);
        ok(script.startsWith("#!/bin/sh"), "script shebang");
        ok(script.contains("تحذير: إحداثيات الضغط"), "script coordinate warning");
        ok(script.contains("غير مصدّرة"), "script exported warning");
        ok(script.contains("adb shell am start -n a.b/.Home"), "script page command");
        ok(script.contains("adb shell input tap 540 1050"), "script tap command");
        ok(script.contains("sleep 2.000"), "script sleep from relative gap");
        ok(script.contains("sleep 10.000"), "script sleep capped");
        ok(script.contains("قُصّ للسقف"), "script cap noted honestly");
        ok(script.contains("علامة"), "script marker comment");
        ok(script.indexOf("am start") < script.indexOf("input tap"), "script order preserved");

        // executed commands: target extraction, dangerous, codec, cap
        eq("com.example.app", Adb.targetPackage("am start -n com.example.app/.MainActivity"),
           "target from am start -n");
        eq("com.example.app", Adb.targetPackage("pm clear com.example.app"), "target from pm clear");
        eq("com.example.app", Adb.targetPackage("pm path com.example.app"), "target from pm path");
        eq("com.example.app", Adb.targetPackage("monkey -p com.example.app 1"), "target from monkey");
        eq("", Adb.targetPackage("dumpsys battery"), "no target invented");
        ok(!Adb.dangerousReason("rm -rf /sdcard/x").isEmpty(), "rm dangerous");
        ok(!Adb.dangerousReason("reboot").isEmpty(), "reboot dangerous");
        ok(!Adb.dangerousReason("pm uninstall com.example.app").isEmpty(), "uninstall dangerous");
        ok(!Adb.dangerousReason("settings put global x 1").isEmpty(), "settings put dangerous");
        ok(!Adb.dangerousReason("svc wifi disable").isEmpty(), "svc dangerous");
        ok(!Adb.dangerousReason("kill 1234").isEmpty(), "kill dangerous");
        eq("", Adb.dangerousReason("dumpsys activity activities"), "dumpsys safe");
        eq("", Adb.dangerousReason("pm list packages"), "pm list safe");
        eq("adb shell am start -a android.settings.WIFI_SETTINGS",
           Adb.intentCommand("", "", "android.settings.WIFI_SETTINGS", ""), "intent action command");
        eq("adb shell am start -a android.intent.action.VIEW -d 'https://x.y/a b'",
           Adb.intentCommand("", "", "android.intent.action.VIEW", "https://x.y/a b"),
           "intent data quoted");
        Adb.Cmd cmd = new Adb.Cmd(123, "a.b", "", "pm list packages", true, "نجح", "وحدة أوامر ADB");
        cmd.output = "package:a.b\npackage:c.d"; cmd.device = "127.0.0.1:5555"; cmd.tag = "وسم";
        Adb.Cmd cmdBack = Adb.decodeCmd(Adb.encodeCmd(cmd));
        eq("pm list packages", cmdBack.command, "cmd codec command");
        eq("127.0.0.1:5555", cmdBack.device, "cmd codec device");
        ok(cmdBack.output.contains("package:c.d"), "cmd codec output");
        ok(Adb.capOutput("0123456789", 4).contains("اقتُطعت"), "output cap honest marker");
        eq("abc", Adb.capOutput("abc", 10), "short output untouched");

        // logcat parsing, attribution, redaction
        Adb.LogLine ll = Adb.parseLogcat(
            "12-28 18:00:01.123  1000  1200 I ActivityTaskManager: START u0 {act=android.intent.action.MAIN cmp=com.example.app/.MainActivity} from uid 1000");
        ok(ll.relevant, "logcat activity line relevant");
        eq("com.example.app", ll.pkg, "logcat cmp package");
        eq("com.example.app.MainActivity", ll.cls, "logcat cmp class expanded");
        Adb.LogLine disp = Adb.parseLogcat(
            "12-28 18:00:02.000  1000  1200 I ActivityManager: Displayed com.example.app/.HomeActivity: +120ms");
        eq("com.example.app", disp.pkg, "logcat displayed package");
        ok(disp.relevant, "logcat displayed relevant");
        Adb.LogLine noise = Adb.parseLogcat(
            "12-28 18:00:03.000  2000  2000 D SomeTag: hello world");
        ok(!noise.relevant, "logcat noise not relevant");
        String red = Adb.redact("login password=hunter2 token: abc123 ok");
        ok(!red.contains("hunter2") && !red.contains("abc123"), "logcat redacts secrets");
        ok(red.contains("[محجوب]"), "redaction visible");
        ok(Adb.looksSensitive("api_key=xyz"), "sensitive detection");

        // usage dedup
        Adb.Deduper dd = new Adb.Deduper(3000);
        ok(dd.keep("resume|a.b", 1000), "dedup first kept");
        ok(!dd.keep("resume|a.b", 2000), "dedup inside window dropped");
        ok(dd.keep("resume|a.b", 5000), "dedup after window kept");
        ok(dd.keep("resume|c.d", 5100), "dedup other key kept");

        // overlay geometry / auto-hide
        ok(Adb.autoHideDue(0, 6000, 6, true, false), "auto-hide due at 6s");
        ok(!Adb.autoHideDue(0, 5999, 6, true, false), "auto-hide not yet");
        ok(!Adb.autoHideDue(0, 99999, 6, true, true), "auto-hide never while confirming");
        ok(!Adb.autoHideDue(0, 99999, 0, true, false), "auto-hide off setting");
        ok(!Adb.autoHideDue(0, 99999, 6, false, false), "auto-hide only panel");
        eq(-14, Adb.snapX(10, 44, 1080, 30, true), "snap left half-hidden");
        eq(1050, Adb.snapX(1000, 44, 1080, 30, true), "snap right half-hidden");
        eq(500, Adb.snapX(500, 44, 1080, 30, false), "snap off keeps clamped");
        eq(44, Adb.bubbleDp(0), "bubble small dp");
        eq(54, Adb.bubbleDp(1), "bubble medium dp");
        ok(Adb.bubbleAlpha(0) < Adb.bubbleAlpha(1) && Adb.bubbleAlpha(2) == 1.0f,
           "bubble alpha steps");

        // ADB wire protocol + keys 
        AdbWire.Proto.Packet pkt = new AdbWire.Proto.Packet(
                AdbWire.Proto.A_OPEN, 7, 0, AdbWire.Proto.openPayload("shell:pm list packages"));
        byte[] wire = AdbWire.Proto.encode(pkt);
        AdbWire.Proto.Header hdr = AdbWire.Proto.decodeHeader(wire);
        ok(hdr.magicOk(), "wire header magic");
        eq(AdbWire.Proto.A_OPEN, hdr.command, "wire command");
        eq(7, hdr.arg0, "wire arg0");
        eq(pkt.payload.length, hdr.dataLen, "wire data len");
        eq(AdbWire.Proto.checksum(pkt.payload), hdr.dataCheck, "wire checksum");
        eq("CNXN", AdbWire.Proto.commandName(AdbWire.Proto.A_CNXN), "wire command name");
        java.util.Map<String, String> banner = AdbWire.Proto.parseBanner(
                "device::ro.product.model=LT;features=shell_v2");
        eq("LT", banner.get("ro.product.model"), "banner parse");
        try {
            java.security.KeyPair kp = AdbWire.Keys.generate();
            byte[] token = new byte[20];
            for (int i = 0; i < 20; i++) token[i] = (byte) i;
            byte[] sig = AdbWire.Keys.signToken(kp.getPrivate(), token);
            eq(256, sig.length, "auth signature is RSA-2048 block");
            byte[] pub = AdbWire.Keys.androidPublicKeyPayload(kp.getPublic());
            String pubText = new String(pub, AdbWire.Proto.UTF8);
            ok(pubText.contains(" pageinspector@android"), "public key identity");
            eq(524, AdbWire.Keys.androidPublicKeyStruct(kp.getPublic()).length,
               "android public key struct size");
            java.io.File dir = java.nio.file.Files.createTempDirectory("adbkey-test").toFile();
            java.security.KeyPair a = AdbWire.Keys.loadOrCreate(dir);
            java.security.KeyPair b = AdbWire.Keys.loadOrCreate(dir);
            eq(a.getPublic(), b.getPublic(), "key persists across loads");
        } catch (Exception e) {
            ok(false, "adb keys exception: " + e);
        }

        // per-app library aggregation + migration + dedup across sources
        List<CodeGen.Page> hist2 = new ArrayList<>();
        hist2.add(new CodeGen.Page(1000, "a.b", "a.b.Home", "", true, false, 1));
        hist2.add(new CodeGen.Page(9000, "c.d", "c.d.Main", "", true, true, 1));
        List<Events.Ev> evs2 = new ArrayList<>();
        Events.Ev clickA = new Events.Ev(2000, Events.T_CLICKED, "a.b", "a.b.Home",
                "دخول", "a.b:id/btn_login", "android.widget.Button");
        clickA.bl = 0; clickA.bt = 0; clickA.br = 200; clickA.bb = 100;
        evs2.add(clickA);
        evs2.add(new Events.Ev(3000, Events.DEV_PKG_ADDED, "e.f", "", "تطبيق جديد", "", ""));
        Sessions.Session ls = Sessions.create("sl", 0, Sessions.SCOPE_CURRENT, "a.b", "تطبيقي");
        ls.startItem(0, "a.b", "a.b.Home");
        ls.addPage(1000, "a.b", "a.b.Home", "");           // dup of history page
        ls.addEvent(2000, Events.T_CLICKED, "a.b", "a.b.Home", "دخول",
                "a.b:id/btn_login", "android.widget.Button", 0, 0, 200, 100, 1080, 2400, 1, 0, 0); // dup click
        ls.addPage(5000, "a.b", "a.b.Detail", "");
        ls.end(6000);
        List<Sessions.Session> sessList = new ArrayList<>();
        sessList.add(ls);
        List<Adb.Cmd> cmds = new ArrayList<>();
        cmds.add(new Adb.Cmd(7000, "a.b", "", "pm path a.b", true, "نجح", "وحدة أوامر ADB"));
        java.util.Map<String, Library.AppAgg> lib = Library.build(hist2, evs2, sessList, cmds);
        Library.AppAgg aggA = lib.get("a.b");
        ok(aggA != null, "library has app a.b");
        eq(2, aggA.pages, "library pages deduped across history+session");
        eq(1, aggA.clicks, "library clicks deduped across general+session");
        eq(1, aggA.sessions, "library session attributed");
        eq(1, aggA.commands, "library executed command counted");
        eq(7000L, aggA.lastActivity, "library last activity");
        ok(lib.get("c.d") != null && lib.get("e.f") != null, "library other apps present");
        eq("a.b:id/btn_login", Library.topButtons(aggA).get(0)[1], "library top button");
        eq(2, aggA.pageCounts.size(), "library unique pages");
        List<Library.AppAgg> byRecent = Library.sorted(lib, 0);
        eq("c.d", byRecent.get(0).pkg, "library sort newest first");
        List<Library.AppAgg> filteredLib = Library.filter(byRecent, "a.b",
                pkg -> "", pkg -> "c.d".equals(pkg), 0);
        eq(1, filteredLib.size(), "library filter by package");
        eq(1, Library.filter(byRecent, "", pkg -> "", pkg -> "c.d".equals(pkg), 2).size(),
           "library filter system only");
        List<String[]> rows = Library.commandRows(aggA);
        boolean hasTap = false, hasPm = false;
        for (String[] r : rows) {
            if (r[1].contains("input tap 100 50")) hasTap = true;
            if (r[1].equals("pm path a.b")) hasPm = true;
        }
        ok(hasTap && hasPm, "library command rows carry tap + executed");
        String appScript = Adb.scriptFromCommands("أوامر a.b", rows);
        ok(appScript.contains("تحذير") && appScript.contains("input tap"), "per-app script export");

        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
