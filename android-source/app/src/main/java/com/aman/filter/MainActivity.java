package com.aman.filter;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import java.time.LocalDate;

/**
 * Home screen. Everything here is honest: the state line is derived from the
 * live tunnel (persisted flag + in-process marker + fresh heartbeat), the
 * blocked number is today's, and when the filter stopped on its own the screen
 * says why instead of showing a stale "on".
 */
public class MainActivity extends Activity {
    private TextView statusText, todayText, statsText, streakNumber, introText, reasonText;
    private TextView recentTitle, recentList, recentNote;
    private Button toggleButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        statusText = findViewById(R.id.statusText);
        todayText = findViewById(R.id.todayText);
        statsText = findViewById(R.id.statsText);
        streakNumber = findViewById(R.id.streakNumber);
        introText = findViewById(R.id.introText);
        reasonText = findViewById(R.id.reasonText);
        recentTitle = findViewById(R.id.recentTitle);
        recentList = findViewById(R.id.recentList);
        recentNote = findViewById(R.id.recentNote);
        toggleButton = findViewById(R.id.toggleButton);
        toggleButton.setOnClickListener(v -> toggle());
        findViewById(R.id.manageSites).setOnClickListener(v ->
                startActivity(new Intent(this, ListsActivity.class)));
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void toggle() {
        SharedPreferences stats = getSharedPreferences(Stats.PREFS, MODE_PRIVATE);
        boolean running = stats.getBoolean("running", false) && FilterVpnService.IS_RUNNING;
        if (running) {
            startService(new Intent(this, FilterVpnService.class).setAction(FilterVpnService.ACTION_STOP));
        } else {
            Intent prepare = VpnService.prepare(this);
            if (prepare != null) {
                startActivityForResult(prepare, 1);
            } else {
                startService(new Intent(this, FilterVpnService.class).setAction(FilterVpnService.ACTION_START));
            }
        }
        statusText.postDelayed(this::refresh, 900);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == 1 && resultCode == RESULT_OK) {
            startService(new Intent(this, FilterVpnService.class).setAction(FilterVpnService.ACTION_START));
        } else if (requestCode == 1) {
            reasonText.setText("أندرويد محتاج إذن الاتصال (VPN) عشان الفلتر يشتغل. من غير الإذن مش بيشتغل.");
        }
        statusText.postDelayed(this::refresh, 900);
    }

    private void refresh() {
        SharedPreferences stats = getSharedPreferences(Stats.PREFS, MODE_PRIVATE);
        boolean runningPref = stats.getBoolean("running", false);
        // A persisted flag alone is not trusted: process kill or reboot skips
        // onDestroy, so the live marker and the heartbeat must agree with it.
        Streak.State st = Streak.compute(runningPref, FilterVpnService.IS_RUNNING,
                stats.getLong("heartbeat", 0), android.os.SystemClock.elapsedRealtime(),
                stats.getString("vpn_since", null), LocalDate.now());
        boolean on = runningPref && st.alive;
        if (runningPref && !st.alive) {
            stats.edit().putBoolean("running", false).apply(); // clean up a stale flag
        }

        statusText.setText(on ? "الحماية شغالة ✓" : "الحماية واقفة");
        statusText.setTextColor(on ? 0xFF1A7F4B : 0xFF8A8A8A);
        toggleButton.setText(on ? "إيقاف مؤقت" : "تشغيل");

        String reason = stats.getString("stop_reason", null);
        if (!on && reason != null) {
            reasonText.setText(reasonAr(reason));
            reasonText.setVisibility(View.VISIBLE);
        } else if (!on && stats.getBoolean("want_on", false)) {
            reasonText.setText("انت شغّلتها قبل كده، وهي واقفة دلوقتي. دوس «تشغيل».");
            reasonText.setVisibility(View.VISIBLE);
        } else {
            reasonText.setVisibility(View.GONE);
        }

        boolean seenIntro = stats.getBoolean("seen_intro", false);
        introText.setVisibility(seenIntro ? View.GONE : View.VISIBLE);
        if (on && !seenIntro) stats.edit().putBoolean("seen_intro", true).apply();

        streakNumber.setText(ar((int) st.days));
        todayText.setText("اتحجب النهارده: " + ar((int) Stats.blockedToday(this)) + " موقع");
        final String total = "من إجمالي " + ar((int) Stats.queriesToday(this)) + " طلب DNS النهارده\n"
                + "الإجمالي من الأول: " + ar((int) Stats.blockedTotal(this)) + " محجوب من "
                + ar((int) Stats.queriesTotal(this)) + " طلب";
        statsText.setText(total);
        showRecent();
        loadBuiltinCount();
    }

    /** The last few blocked names, straight from the service's in-memory ring. */
    private void showRecent() {
        java.util.List<RecentBlocks.Entry> recent = RecentBlocks.snapshot();
        boolean show = FilterVpnService.IS_RUNNING && !recent.isEmpty();
        recentTitle.setVisibility(show ? View.VISIBLE : View.GONE);
        recentList.setVisibility(show ? View.VISIBLE : View.GONE);
        recentNote.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        StringBuilder sb = new StringBuilder();
        for (RecentBlocks.Entry e : recent) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.host);
        }
        recentList.setText(sb.toString());
    }

    /** The built-in list size is counted from the asset, never hardcoded. */
    private void loadBuiltinCount() {
        final TextView listInfo = findViewById(R.id.listInfo);
        new Thread(() -> {
            String text;
            try {
                Blocklist b = new Blocklist(this);
                b.load();
                text = "قائمة الحجب المدمجة: " + ar(b.builtinCount()) + " موقع";
            } catch (Exception e) {
                text = "قائمة الحجب المدمجة مش موجودة في النسخة دي";
            }
            final String out = text;
            runOnUiThread(() -> listInfo.setText(out));
        }).start();
    }

    private static String reasonAr(String code) {
        if ("revoked".equals(code)) return "اتقفلت لأن تطبيق VPN تاني اتفتح. شغّلها تاني لو محتاجها.";
        if ("boot_blocked".equals(code)) return "أندرويد منع التشغيل التلقائي بعد إعادة التشغيل. افتح التطبيق ودوس «تشغيل».";
        if ("establish_failed".equals(code)) return "مقدرتش أفتح الاتصال — يمكن تطبيق VPN تاني شغال. اقفله وجرب تاني.";
        if ("list_load_failed".equals(code)) return "ملف قائمة الحجب مش موجود في النسخة دي.";
        return code;
    }

    /** Arabic-Indic digits so the screen reads in Arabic. */
    static String ar(int n) {
        String s = String.valueOf(n);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= '0' && c <= '9' ? (char) ('\u0660' + (c - '0')) : c);
        }
        return sb.toString();
    }
}
