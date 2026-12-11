package com.aman.filter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Local DNS filter.
 *
 * The tunnel carries only DNS: one /32 (IPv4) and one /128 (IPv6) route to fake
 * resolver addresses we own, and the phone is told to use those as its DNS
 * servers. Every other packet keeps its normal route, so a bug here can lose a
 * DNS answer but can never blackhole the phone.
 *
 * Blocked names are answered with NXDOMAIN on the reader thread, so a blocked
 * page fails instantly. Everything else is forwarded to a public resolver on a
 * small worker pool: the old version forwarded one query at a time on a single
 * socket, so a page with twenty hosts waited on twenty lookups in series.
 *
 * Counters are batched in memory and flushed every few seconds instead of one
 * preferences write per query, and the liveness heartbeat is written by a timer
 * rather than by traffic, so an idle phone is not mistaken for a dead filter.
 */
public class FilterVpnService extends VpnService {
    /** True only while this process actually holds the tunnel. Dies with the process. */
    public static volatile boolean IS_RUNNING = false;

    public static final String ACTION_START = "com.aman.filter.START";
    public static final String ACTION_STOP = "com.aman.filter.STOP";
    public static final String ACTION_RELOAD = "com.aman.filter.RELOAD";

    private static final String TUN_ADDR4 = "10.0.0.1";
    private static final String FAKE_DNS4 = "10.0.0.2";
    private static final String TUN_ADDR6 = "fd00:0:0:0:0:0:0:1";
    private static final String FAKE_DNS6 = "fd00:0:0:0:0:0:0:2";

    /** Resolvers are tried in order; the second is there for networks that block the first. */
    private static final String[] UPSTREAM = {"1.1.1.1", "9.9.9.9"};
    private static final String[] UPSTREAM6 = {"2606:4700:4700::1111", "2620:fe::fe"};
    private static final int UPSTREAM_TIMEOUT_MS = 1500;

    private static final long FLUSH_MS = 5_000L;
    private static final int WORKERS = 4;
    private static final int QUEUE = 256;

    private ParcelFileDescriptor tun;
    private Thread reader;
    private volatile boolean running = false;
    private Blocklist blocklist;
    private ThreadPoolExecutor pool;
    private final Object writeLock = new Object();
    private FileOutputStream tunOut;

    private final AtomicLong blockedPending = new AtomicLong();
    private final AtomicLong queriesPending = new AtomicLong();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicInteger inFlight = new AtomicInteger();

    private final Runnable flushTask = new Runnable() {
        @Override public void run() {
            if (!running) return;
            flushCounters();
            writeHeartbeat();
            handler.postDelayed(this, FLUSH_MS);
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            prefs().edit().putBoolean("want_on", false).apply(); // user paused: stay off after reboot
            stopFilter();
            return START_NOT_STICKY;
        }
        if (ACTION_RELOAD.equals(action)) {
            if (blocklist != null) blocklist.reloadCustom();
            return START_STICKY;
        }
        prefs().edit().putBoolean("want_on", true).remove("stop_reason").apply();
        startFilter();
        return START_STICKY;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(Stats.PREFS, MODE_PRIVATE);
    }

    private synchronized void startFilter() {
        if (running) return;
        startForegroundNotification();          // Android wants this within seconds of the start
        try {
            blocklist = new Blocklist(this);
            blocklist.load();
        } catch (Exception e) {
            fail("list_load_failed");
            return;
        }
        Builder b = new Builder()
                .setSession("Aman")
                .addAddress(TUN_ADDR4, 32)
                .addAddress(TUN_ADDR6, 128)
                .addRoute(FAKE_DNS4, 32)        // only DNS enters the tunnel
                .addRoute(FAKE_DNS6, 128)
                .addDnsServer(FAKE_DNS4)
                .addDnsServer(FAKE_DNS6);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.setConfigureIntent(pi);
        try {
            tun = b.establish();
        } catch (Exception e) {
            tun = null;
        }
        if (tun == null) {                       // permission revoked or another VPN owns the slot
            fail("establish_failed");
            return;
        }
        pool = new ThreadPoolExecutor(WORKERS, WORKERS, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(QUEUE),
                r -> {
                    Thread t = new Thread(r, "aman-forward");
                    t.setDaemon(true);
                    return t;
                },
                (r, executor) -> { /* queue full: drop this query rather than queue forever */ });
        running = true;
        IS_RUNNING = true;
        RecentBlocks.clear();
        Stats.rollDay(this);
        prefs().edit()
                .putBoolean("running", true)
                .putString("vpn_since", Stats.today())
                .remove("stop_reason")
                .apply();
        writeHeartbeat();
        handler.postDelayed(flushTask, FLUSH_MS);
        reader = new Thread(this::readLoop, "aman-dns");
        reader.start();
    }

    private void fail(String reason) {
        prefs().edit().putBoolean("running", false).putString("stop_reason", reason).apply();
        stopSelf();
    }

    private void startForegroundNotification() {
        String chId = "filter";
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                chId, "حالة الحماية", NotificationManager.IMPORTANCE_MIN));
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, FilterVpnService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, chId)
                .setContentTitle("أمان شغال")
                .setContentText("بيحجب المواقع المختارة · تقدر توقف من هنا في أي وقت")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(null, "إيقاف مؤقت", stopPi).build())
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);   // specialUse exists only from API 34
        }
    }

    /** Reads tunnel packets and answers the cheap cases inline. */
    private void readLoop() {
        try (FileInputStream in = new FileInputStream(tun.getFileDescriptor())) {
            tunOut = new FileOutputStream(tun.getFileDescriptor());
            byte[] buf = new byte[4096];
            while (running) {
                int len;
                try {
                    len = in.read(buf);
                } catch (Exception e) {
                    break;                        // tunnel closed
                }
                if (len <= 0) continue;
                byte[] pkt = new byte[len];
                System.arraycopy(buf, 0, pkt, 0, len);
                if (DnsFilter.isTcpDns(pkt, len)) {
                    byte[] rst = DnsFilter.tcpReset(pkt, len);
                    if (rst != null) writeTunnel(rst);
                    continue;
                }
                DnsFilter.Query q = DnsFilter.parse(pkt, len);
                if (q == null) continue;          // not a plain DNS query: ignore
                queriesPending.incrementAndGet();
                if (blocklist.decide(q.qname).blocked) {
                    blockedPending.incrementAndGet();
                    RecentBlocks.add(q.qname, SystemClock.elapsedRealtime());
                    writeTunnel(DnsFilter.nxdomain(pkt, len, q));
                } else {
                    submit(pkt, len, q);
                }
            }
        } catch (Exception ignored) {
        }
        stopFilter();
    }

    private void submit(byte[] pkt, int len, DnsFilter.Query q) {
        if (inFlight.get() >= QUEUE) return;      // shed load instead of piling up
        inFlight.incrementAndGet();
        try {
            pool.execute(() -> {
                try {
                    byte[] dns = forwardToUpstream(q, pkt, len);
                    if (dns == null) {
                        writeTunnel(DnsFilter.error(pkt, len, q, DnsFilter.RCODE_SERVFAIL));
                    } else {
                        writeTunnel(DnsFilter.wrapResponse(pkt, q, dns));
                    }
                } finally {
                    inFlight.decrementAndGet();
                }
            });
        } catch (Exception e) {
            inFlight.decrementAndGet();
        }
    }

    /** One protected socket per worker thread, reused across queries. */
    private final ThreadLocal<DatagramSocket> sockets = new ThreadLocal<DatagramSocket>() {
        @Override protected DatagramSocket initialValue() {
            try {
                DatagramSocket s = new DatagramSocket();
                if (!protect(s)) {
                    s.close();
                    return null;
                }
                return s;
            } catch (Exception e) {
                return null;
            }
        }
    };

    private byte[] forwardToUpstream(DnsFilter.Query q, byte[] pkt, int len) {
        DatagramSocket socket = sockets.get();
        if (socket == null) {
            // Without a protected socket our query would come straight back into
            // the tunnel and loop, so refuse instead of guessing.
            prefs().edit().putString("stop_reason", "protect_failed").apply();
            return null;
        }
        int dnsOff = q.dnsOffset;
        byte[] payload = new byte[len - dnsOff];
        System.arraycopy(pkt, dnsOff, payload, 0, payload.length);
        for (String host : UPSTREAM) {
            byte[] reply = tryUpstream(socket, payload, host, q);
            if (reply != null) return reply;
        }
        for (String host : UPSTREAM6) {
            byte[] reply = tryUpstream(socket, payload, host, q);
            if (reply != null) return reply;
        }
        return null;
    }

    private byte[] tryUpstream(DatagramSocket socket, byte[] payload, String host, DnsFilter.Query q) {
        try {
            InetAddress addr = InetAddress.getByName(host);
            byte[] reply = DnsFilter.forward(socket, payload, addr, DnsFilter.DNS_PORT, UPSTREAM_TIMEOUT_MS);
            // A late answer to an earlier query would otherwise be handed to this one.
            return DnsFilter.matchesId(reply, q) ? reply : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void writeTunnel(byte[] packet) {
        FileOutputStream out = tunOut;
        if (out == null) return;
        try {
            synchronized (writeLock) {
                out.write(packet);
                out.flush();
            }
        } catch (Exception ignored) {
        }
    }

    private void flushCounters() {
        long b = blockedPending.getAndSet(0);
        long q = queriesPending.getAndSet(0);
        if (b != 0 || q != 0) Stats.add(this, b, q);
    }

    private void writeHeartbeat() {
        prefs().edit().putLong("heartbeat", SystemClock.elapsedRealtime()).apply();
    }

    /** Another VPN app took the slot: say so instead of dying silently. */
    @Override
    public void onRevoke() {
        prefs().edit().putString("stop_reason", "revoked").apply();
        stopFilter();
        super.onRevoke();
    }

    private synchronized void stopFilter() {
        running = false;
        IS_RUNNING = false;
        handler.removeCallbacks(flushTask);
        flushCounters();
        RecentBlocks.clear();                 // what someone looked for does not outlive the session
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
        if (reader != null) {
            reader.interrupt();
            reader = null;
        }
        tunOut = null;
        if (tun != null) {
            try { tun.close(); } catch (Exception ignored) {}
            tun = null;
        }
        prefs().edit().putBoolean("running", false).apply(); // keep want_on: only the user clears it
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopFilter();
        super.onDestroy();
    }
}
