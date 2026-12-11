package com.aman.filter;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * On-device blocklist: the shipped asset plus the user's own two lists.
 * The matching rules live in Matcher so the extension and the docs checker use
 * the same ones. Nothing here touches the network.
 */
public class Blocklist {
    private final Set<String> builtin = new HashSet<>();
    private volatile Set<String> customBlocked = Collections.emptySet();
    private volatile Set<String> customAllowed = Collections.emptySet();
    private final Context ctx;

    public Blocklist(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public int builtinCount() {
        return builtin.size();
    }

    /** Loads the shipped list from assets and the user's lists from preferences. */
    public void load() throws Exception {
        builtin.clear();
        try (InputStream raw = ctx.getAssets().open("blocklist.txt.gz");
             BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(raw), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) builtin.add(line.toLowerCase(java.util.Locale.ROOT));
            }
        }
        reloadCustom();
    }

    /** Picks up edits from the lists screen without reloading the big asset. */
    public void reloadCustom() {
        SharedPreferences p = ctx.getSharedPreferences("lists", Context.MODE_PRIVATE);
        customBlocked = new HashSet<>(p.getStringSet("blocked", new HashSet<String>()));
        customAllowed = new HashSet<>(p.getStringSet("allowed", new HashSet<String>()));
    }

    public Matcher.Decision decide(String host) {
        return Matcher.decide(host, builtin, customBlocked, customAllowed);
    }

    /** True if this hostname should be blocked. Allow list always wins. */
    public boolean isBlocked(String host) {
        return decide(host).blocked;
    }
}
