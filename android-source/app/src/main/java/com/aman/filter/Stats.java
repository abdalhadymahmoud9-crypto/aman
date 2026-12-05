package com.aman.filter;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Counters with an honest "today" bucket. The day is the device's local
 * calendar date; a stored day that is not today reads as zero, so nothing has
 * to run at midnight. Totals are kept for the lifetime of the install.
 */
public class Stats {
    public static final String PREFS = "stats";
    private static final String KEY_DAY = "counter_day";

    public static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void rollDay(Context c) {
        SharedPreferences sp = p(c);
        if (!today().equals(sp.getString(KEY_DAY, ""))) {
            sp.edit().putString(KEY_DAY, today())
                    .putLong("blocked_today", 0)
                    .putLong("queries_today", 0)
                    .apply();
        }
    }

    public static long blockedToday(Context c) { rollDay(c); return p(c).getLong("blocked_today", 0); }
    public static long queriesToday(Context c) { rollDay(c); return p(c).getLong("queries_today", 0); }
    public static long blockedTotal(Context c) { return p(c).getLong("blocked", 0); }
    public static long queriesTotal(Context c) { return p(c).getLong("queries", 0); }

    public static void add(Context c, long blockedDelta, long queriesDelta) {
        rollDay(c);
        SharedPreferences sp = p(c);
        sp.edit()
                .putLong("blocked_today", sp.getLong("blocked_today", 0) + blockedDelta)
                .putLong("queries_today", sp.getLong("queries_today", 0) + queriesDelta)
                .putLong("blocked", sp.getLong("blocked", 0) + blockedDelta)
                .putLong("queries", sp.getLong("queries", 0) + queriesDelta)
                .apply();
    }
}
