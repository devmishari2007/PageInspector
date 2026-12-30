package com.defha.pageinspector;

import android.content.Context;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.KeyPair;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ADB client to the user's OWN device adbd over TCP (default 127.0.0.1:5555;
 * host/port editable for a second device on the same network).
 *
 * This is the honest route to "record ADB commands": an ordinary app
 * cannot eavesdrop on another app's internal shell / Shizuku / another
 * host's adbd — Android's sandbox forbids it. So this app becomes the
 * ADB client itself: every command IT executes is recorded with its
 * output, and during a recording session it streams the real system
 * logcat over this connection.
 *
 * INTERNET permission exists only for this socket (even loopback needs
 * it). No server, no external destination is programmed anywhere; the
 * only address ever dialed is the one the user typed/confirmed.
 * Wireless Debugging pairing (SPAKE2/TLS) is NOT implemented in v1.2.
 */
public final class AdbClient {
    private AdbClient() {}

    public interface Listener {
        void onState(String stateAr);
        void onLogcatLine(String line);
        void onDisconnected(String reasonAr);
    }

    public static final class Result {
        public boolean ok;
        public String output = "", error = "";
        public long durationMs;
    }

    private static volatile Socket socket;
    private static volatile OutputStream out;
    private static volatile boolean connected;
    private static volatile String host = "127.0.0.1";
    private static volatile int port = 5555;
    private static volatile String bannerText = "";
    private static volatile Listener listener;
    private static Thread readerThread;
    private static final AtomicInteger nextLocalId = new AtomicInteger(1);
    private static final Map<Integer, LinkedBlockingQueue<AdbWire.Proto.Packet>> streams =
            new ConcurrentHashMap<>();
    private static final Object writeLock = new Object();
    private static final Object execLock = new Object();
    private static volatile int logcatStreamId = -1;
    private static volatile boolean logcatWanted;
    private static Context appCtx;

    public static boolean isConnected() { return connected; }
    public static String endpoint() { return host + ":" + port; }
    public static String banner() { return bannerText; }
    public static boolean logcatRunning() { return logcatStreamId > 0; }
    public static void setListener(Listener l) { listener = l; }

    private static void state(String s) {
        Listener l = listener;
        if (l != null) l.onState(s);
        Store.notifyChanged();
    }

    /** Blocking connect + CNXN/AUTH. Call from a background thread. */
    public static synchronized String connect(Context ctx, String h, int p) {
        appCtx = ctx.getApplicationContext();
        if (connected) return null;
        host = h == null || h.trim().isEmpty() ? "127.0.0.1" : h.trim();
        port = p <= 0 ? 5555 : p;
        try {
            KeyPair keys = AdbWire.Keys.loadOrCreate(
                    new File(appCtx.getFilesDir(), "adbkey"));
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setTcpNoDelay(true);
            socket = s;
            out = s.getOutputStream();
            DataInputStream in = new DataInputStream(s.getInputStream());
            send(new AdbWire.Proto.Packet(AdbWire.Proto.A_CNXN,
                    AdbWire.Proto.ADB_VERSION, AdbWire.Proto.MAX_DATA,
                    AdbWire.Proto.hostBanner()));
            state("جارٍ المصافحة مع adbd على " + endpoint() + "…");
            boolean sentSig = false, sentPub = false;
            long deadline = System.currentTimeMillis() + 20000;
            s.setSoTimeout(5000);
            while (true) {
                if (System.currentTimeMillis() > deadline)
                    throw new IOException(sentPub
                            ? "انتهت المهلة بانتظار قبول بصمة RSA على شاشة الجهاز — اقبل «السماح بتصحيح USB» ثم أعد الاتصال"
                            : "لا رد من adbd — هل المنفذ 5555 مفتوح؟ افتحه من كمبيوتر: adb tcpip 5555");
                AdbWire.Proto.Packet pkt;
                try { pkt = readPacket(in); }
                catch (java.net.SocketTimeoutException e) { continue; }
                if (pkt.command == AdbWire.Proto.A_CNXN) {
                    bannerText = pkt.payloadText().replace("\0", "").trim();
                    connected = true;
                    s.setSoTimeout(0);
                    startReader(in);
                    state("متصل بـ adbd على " + endpoint());
                    if (logcatWanted) startLogcat();
                    return null;
                } else if (pkt.command == AdbWire.Proto.A_AUTH
                        && pkt.arg0 == AdbWire.Proto.AUTH_TOKEN) {
                    if (!sentSig) {
                        send(new AdbWire.Proto.Packet(AdbWire.Proto.A_AUTH,
                                AdbWire.Proto.AUTH_SIGNATURE, 0,
                                AdbWire.Keys.signToken(keys.getPrivate(), pkt.payload)));
                        sentSig = true;
                        deadline = System.currentTimeMillis() + 20000;
                    } else if (!sentPub) {
                        send(new AdbWire.Proto.Packet(AdbWire.Proto.A_AUTH,
                                AdbWire.Proto.AUTH_RSAPUBLICKEY, 0,
                                AdbWire.Keys.androidPublicKeyPayload(keys.getPublic())));
                        sentPub = true;
                        state("اقبل بصمة RSA على شاشة الجهاز (موافقة المالك)…");
                        deadline = System.currentTimeMillis() + 60000;
                    } else {
                        send(new AdbWire.Proto.Packet(AdbWire.Proto.A_AUTH,
                                AdbWire.Proto.AUTH_SIGNATURE, 0,
                                AdbWire.Keys.signToken(keys.getPrivate(), pkt.payload)));
                    }
                } else if (pkt.command == AdbWire.Proto.A_CLSE) {
                    throw new IOException("أغلق adbd الاتصال أثناء المصادقة — قد تكون البصمة رُفضت");
                }
            }
        } catch (Exception e) {
            disconnectQuiet();
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            if (e instanceof java.net.ConnectException)
                msg = "رفض الاتصال على " + endpoint() + " — المنفذ مغلق. افتح 5555 من كمبيوتر: adb tcpip 5555 (إعادة تشغيل الهاتف تغلقه، وتصحيح USB/اللاسلكي لازم مفعّل)";
            state("غير متصل: " + msg);
            return msg;
        }
    }

    public static synchronized void disconnect() {
        boolean was = connected;
        disconnectQuiet();
        if (was) state("قُطع اتصال ADB");
    }

    private static void disconnectQuiet() {
        connected = false;
        logcatStreamId = -1;
        streams.clear();
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null; out = null;
    }

    private static void startReader(final DataInputStream in) {
        readerThread = new Thread(() -> {
            String reason = "انقطع اتصال ADB";
            try {
                while (connected) {
                    AdbWire.Proto.Packet p = readPacket(in);
                    if (p.command == AdbWire.Proto.A_WRTE) {
                        // flow-control ack
                        send(new AdbWire.Proto.Packet(AdbWire.Proto.A_OKAY,
                                p.arg1, p.arg0, null));
                    }
                    LinkedBlockingQueue<AdbWire.Proto.Packet> q = streams.get(p.arg1);
                    if (q != null) q.offer(p);
                }
            } catch (Exception e) {
                reason = "انقطع اتصال ADB (" + e.getClass().getSimpleName() + ")";
            }
            boolean was = connected;
            disconnectQuiet();
            if (was) {
                state(reason);
                Listener l = listener;
                if (l != null) l.onDisconnected(reason);
                Recorder.onAdbDisconnected(reason);
            }
        }, "adb-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private static AdbWire.Proto.Packet readPacket(DataInputStream in) throws IOException {
        byte[] header = new byte[24];
        in.readFully(header);
        AdbWire.Proto.Header h = AdbWire.Proto.decodeHeader(header);
        if (!h.magicOk()) throw new IOException("ترويسة ADB غير صالحة");
        if (h.dataLen < 0 || h.dataLen > AdbWire.Proto.MAX_PAYLOAD)
            throw new IOException("حجم حزمة ADB غير معقول: " + h.dataLen);
        byte[] payload = new byte[h.dataLen];
        if (h.dataLen > 0) in.readFully(payload);
        return new AdbWire.Proto.Packet(h.command, h.arg0, h.arg1, payload);
    }

    private static void send(AdbWire.Proto.Packet p) throws IOException {
        synchronized (writeLock) {
            OutputStream o = out;
            if (o == null) throw new IOException("لا اتصال ADB");
            o.write(AdbWire.Proto.encode(p));
            o.flush();
        }
    }

    private static int openStream(String destination) throws IOException {
        int localId = nextLocalId.getAndIncrement();
        streams.put(localId, new LinkedBlockingQueue<>());
        send(new AdbWire.Proto.Packet(AdbWire.Proto.A_OPEN, localId, 0,
                AdbWire.Proto.openPayload(destination)));
        return localId;
    }
    private static void closeStream(int localId, int remoteId) {
        try {
            send(new AdbWire.Proto.Packet(AdbWire.Proto.A_CLSE, localId, remoteId, null));
        } catch (Exception ignored) {}
        streams.remove(localId);
    }

    /**
     * Execute one shell command over the connection and collect output.
     * Blocking; call from a background thread. Output capped honestly.
     */
    public static Result exec(String command, int timeoutMs, int maxChars) {
        Result r = new Result();
        long t0 = System.currentTimeMillis();
        synchronized (execLock) {
            if (!connected) { r.error = "لا اتصال ADB — اتصل أولًا"; return r; }
            int localId = -1, remoteId = 0;
            try {
                localId = openStream("shell:" + command);
                LinkedBlockingQueue<AdbWire.Proto.Packet> q = streams.get(localId);
                StringBuilder text = new StringBuilder();
                boolean okay = false;
                long deadline = t0 + timeoutMs;
                while (true) {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        r.error = okay ? "انتهت مهلة الأمر (المخرجات جزئية)"
                                : "لا رد على فتح قناة shell";
                        break;
                    }
                    AdbWire.Proto.Packet p = q.poll(Math.min(remain, 1000),
                            TimeUnit.MILLISECONDS);
                    if (p == null) {
                        if (!connected) { r.error = "انقطع الاتصال أثناء التنفيذ"; break; }
                        continue;
                    }
                    if (p.command == AdbWire.Proto.A_OKAY) { okay = true; remoteId = p.arg0; }
                    else if (p.command == AdbWire.Proto.A_WRTE) {
                        remoteId = p.arg0;
                        if (text.length() < maxChars + 4096)
                            text.append(p.payloadText());
                    } else if (p.command == AdbWire.Proto.A_CLSE) {
                        remoteId = p.arg0;
                        r.ok = okay;
                        break;
                    }
                }
                r.output = Adb.capOutput(text.toString(), maxChars);
                if (r.ok && r.error.isEmpty()) { /* clean finish */ }
                else if (okay && !r.output.isEmpty()) r.ok = true;
            } catch (Exception e) {
                r.error = e.getMessage() != null ? e.getMessage()
                        : e.getClass().getSimpleName();
            } finally {
                if (localId > 0) closeStream(localId, remoteId);
            }
        }
        r.durationMs = System.currentTimeMillis() - t0;
        return r;
    }

    // ---------- logcat stream ----------
    /**
     * Stream system logcat over shell with useful tag filters. Lines go to
     * the listener; Recorder decides relevance/redaction/throttling.
     */
    public static synchronized void startLogcat() {
        logcatWanted = true;
        if (!connected || logcatStreamId > 0) return;
        new Thread(() -> {
            int localId = -1, remoteId = 0;
            try {
                String cmd = "shell:logcat -v threadtime "
                        + "ActivityTaskManager:I ActivityManager:I InputDispatcher:I "
                        + "PackageManager:I WindowManager:I *:S";
                localId = openStream(cmd);
                synchronized (AdbClient.class) { logcatStreamId = localId; }
                LinkedBlockingQueue<AdbWire.Proto.Packet> q = streams.get(localId);
                StringBuilder buf = new StringBuilder();
                while (connected && logcatWanted) {
                    AdbWire.Proto.Packet p = q.poll(1000, TimeUnit.MILLISECONDS);
                    if (p == null) continue;
                    if (p.command == AdbWire.Proto.A_OKAY) remoteId = p.arg0;
                    else if (p.command == AdbWire.Proto.A_WRTE) {
                        remoteId = p.arg0;
                        buf.append(p.payloadText());
                        int idx;
                        while ((idx = buf.indexOf("\n")) >= 0) {
                            String line = buf.substring(0, idx).trim();
                            buf.delete(0, idx + 1);
                            if (!line.isEmpty()) {
                                Listener l = listener;
                                if (l != null) l.onLogcatLine(line);
                                Recorder.onLogcatLine(line);
                            }
                        }
                        if (buf.length() > 65536) buf.setLength(0); // never grow unbounded
                    } else if (p.command == AdbWire.Proto.A_CLSE) break;
                }
            } catch (Exception ignored) {
            } finally {
                synchronized (AdbClient.class) {
                    if (logcatStreamId == localId) logcatStreamId = -1;
                }
                if (localId > 0) closeStream(localId, remoteId);
            }
        }, "adb-logcat").start();
    }

    public static synchronized void stopLogcat() {
        logcatWanted = false;
        int id = logcatStreamId;
        logcatStreamId = -1;
        if (id > 0) closeStream(id, 0);
    }
}
