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
import java.util.concurrent.atomic.AtomicLong;

/**
 * Local DNS filter. The tunnel carries ONLY DNS queries (a single /32 route
 * to the fake resolver address); all other traffic keeps its normal route, so
 * the filter cannot blackhole connectivity. Allowed queries are forwarded to
 * the upstream resolver through a protected (non-VPN) socket; blocked names
 * get an NXDOMAIN. Nothing is logged or sent anywhere else.
 *
 * Counters are kept in memory and flushed every few seconds instead of one
 * preferences write per DNS query, and the liveness heartbeat is written by a
 * timer rather than by traffic, so an idle phone is not mistaken for a dead
 * filter and a busy one is not writing to disk on every packet.
 */
public class FilterVpnService extends VpnService {
    /** True only while this process actually holds the tunnel. Dies with the process. */
    public static volatile boolean IS_RUNNING = false;

    public static final String ACTION_START = "com.aman.filter.START";
    public static final String ACTION_STOP = "com.aman.filter.STOP";
    public static final String ACTION_RELOAD = "com.aman.filter.RELOAD";

    private static final String TUN_ADDR = "10.0.0.1";
    private static final String FAKE_DNS = "10.0.0.2";
    private static final String UPSTREAM = "1.1.1.1";
    private static final long FLUSH_MS = 5_000L;

    private ParcelFileDescriptor tun;
    private Thread worker;
    private volatile boolean running = false;
    private Blocklist blocklist;

    private final AtomicLong blockedPending = new AtomicLong();
    private final AtomicLong queriesPending = new AtomicLong();
    private final Handler handler = new Handler(Looper.getMainLooper());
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
        try {
            blocklist = new Blocklist(this);
            blocklist.load();
        } catch (Exception e) {
            fail("list_load_failed");
            return;
        }
        Builder b = new Builder()
                .setSession("Aman")
                .addAddress(TUN_ADDR, 32)
                .addRoute(FAKE_DNS, 32)       // only DNS queries enter the tunnel
                .addDnsServer(FAKE_DNS);
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.setConfigureIntent(pi);
        try {
            tun = b.establish();
        } catch (Exception e) {
            tun = null;
        }
        if (tun == null) {           // permission revoked or another VPN owns the slot
            fail("establish_failed");
            return;
        }
        running = true;
        IS_RUNNING = true;
        Stats.rollDay(this);
        prefs().edit()
                .putBoolean("running", true)
                .putString("vpn_since", Stats.today())
                .remove("stop_reason")
                .apply();
        startForegroundNotification();
        writeHeartbeat();
        handler.postDelayed(flushTask, FLUSH_MS);
        worker = new Thread(this::loop, "aman-dns");
        worker.start();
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
        Notification n = new Notification.Builder(this, chId)
                .setContentTitle("أمان شغال")
                .setContentText("بيحجب المواقع المختارة · دوس توقف أو تعدّل القوائم")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);   // specialUse exists only from API 34
        }
    }

    private void loop() {
        try (FileInputStream in = new FileInputStream(tun.getFileDescriptor());
             FileOutputStream out = new FileOutputStream(tun.getFileDescriptor())) {
            InetAddress upstream = InetAddress.getByName(UPSTREAM);
            DatagramSocket socket = new DatagramSocket();
            protect(socket);                       // upstream queries bypass the tunnel
            socket.setSoTimeout(2000);
            byte[] buf = new byte[4096];
            while (running) {
                int len;
                try {
                    len = in.read(buf);
                } catch (Exception e) {
                    break;                           // tunnel closed
                }
                if (len <= 0) continue;
                byte[] pkt = new byte[len];
                System.arraycopy(buf, 0, pkt, 0, len);
                DnsFilter.Query q = DnsFilter.parse(pkt, len);
                if (q == null) continue;             // not a plain DNS query: ignore
                queriesPending.incrementAndGet();
                try {
                    if (blocklist.isBlocked(q.qname)) {
                        blockedPending.incrementAndGet();
                        out.write(DnsFilter.nxdomain(pkt, len, q));
                        out.flush();
                    } else {
                        int dnsOff = ((pkt[0] & 0xF) * 4) + 8;
                        byte[] payload = new byte[len - dnsOff];
                        System.arraycopy(pkt, dnsOff, payload, 0, payload.length);
                        byte[] resp = DnsFilter.forward(socket, payload, upstream, 53);
                        out.write(DnsFilter.wrapResponse(pkt, resp));
                        out.flush();
                    }
                } catch (Exception e) {
                    // one query failed (timeout, malformed): skip it, keep filtering
                }
            }
            socket.close();
        } catch (Exception ignored) {
        }
        stopFilter();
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
        if (worker != null) { worker.interrupt(); worker = null; }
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
