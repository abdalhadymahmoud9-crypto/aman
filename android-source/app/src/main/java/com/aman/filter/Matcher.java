package com.aman.filter;

import java.net.IDN;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * The blocklist matcher: suffix matching with allow-wins, exactly as described in
 * shared/matcher-spec.md. Pure Java, no Android imports, so it is unit tested on
 * the JVM and shares its conformance vectors with the JS implementation used by
 * the Chrome extension and the docs checker.
 */
public final class Matcher {

    public static final String REASON_ALLOWED = "allowed";
    public static final String REASON_CUSTOM = "custom";
    public static final String REASON_BUILTIN = "builtin";
    public static final String REASON_NONE = "none";
    public static final String REASON_INVALID = "invalid";

    private static final int MAX_HOST = 253;
    private static final int MAX_LABEL = 63;

    private Matcher() {}

    /** The outcome for one hostname. */
    public static final class Decision {
        public final boolean blocked;
        public final String reason;
        public final String matched;
        public final String host;

        Decision(boolean blocked, String reason, String matched, String host) {
            this.blocked = blocked;
            this.reason = reason;
            this.matched = matched;
            this.host = host;
        }

        @Override public String toString() {
            return "Decision{" + reason + " matched=" + matched + " blocked=" + blocked + "}";
        }
    }

    /**
     * Lowercase, punycode, strip scheme/port/path/trailing dots.
     * Returns null when the input is not a hostname.
     */
    public static String normalizeHost(String raw) {
        if (raw == null) return null;
        String h = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (h.isEmpty()) return null;
        int scheme = h.indexOf("://");
        if (scheme > 0 && isSchemePrefix(h.substring(0, scheme))) {
            h = h.substring(scheme + 3);
        }
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (c == '/' || c == '?' || c == '#') { h = h.substring(0, i); break; }
        }
        int colon = h.lastIndexOf(':');
        if (colon > 0 && colon < h.length() - 1 && allDigits(h, colon + 1)) {
            h = h.substring(0, colon);
        }
        int end = h.length();
        while (end > 0 && h.charAt(end - 1) == '.') end--;
        h = h.substring(0, end);
        if (h.isEmpty()) return null;
        if (!isAscii(h)) {
            try {
                h = IDN.toASCII(h, IDN.ALLOW_UNASSIGNED);
            } catch (RuntimeException e) {
                return null;
            }
            if (h == null || h.isEmpty() || !isAscii(h)) return null;
            int e2 = h.length();
            while (e2 > 0 && h.charAt(e2 - 1) == '.') e2--;
            h = h.substring(0, e2).toLowerCase(java.util.Locale.ROOT);
        }
        if (h.length() > MAX_HOST) return null;
        int labelStart = 0;
        for (int i = 0; i <= h.length(); i++) {
            if (i == h.length() || h.charAt(i) == '.') {
                if (!validLabel(h, labelStart, i)) return null;
                labelStart = i + 1;
            }
        }
        return h;
    }

    private static boolean isSchemePrefix(String s) {
        if (s.isEmpty()) return false;
        char first = s.charAt(0);
        if (first < 'a' || first > 'z') return false;
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '+' || c == '.' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** True when every character from `from` to the end is an ASCII digit. */
    private static boolean allDigits(String h, int from) {
        for (int i = from; i < h.length(); i++) {
            char c = h.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 127) return false;
        return true;
    }

    private static boolean validLabel(String h, int from, int to) {
        int len = to - from;
        if (len < 1 || len > MAX_LABEL) return false;
        if (h.charAt(from) == '-' || h.charAt(to - 1) == '-') return false;
        for (int i = from; i < to; i++) {
            char c = h.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    /** Every suffix of host with at least two labels, longest first. */
    public static List<String> candidateSuffixes(String host) {
        if (host == null || host.isEmpty()) return Collections.emptyList();
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        int i = 0;
        while (true) {
            int dot = host.indexOf('.', i);
            if (dot < 0) break;
            out.add(host.substring(i));
            i = dot + 1;
        }
        return out;
    }

    /** Suffix starting at offset i, or null when fewer than two labels remain. */
    private static String suffixAt(String host, int i) {
        int dot = host.indexOf('.', i);
        if (dot < 0) return null;
        return host.substring(i);
    }

    public static Decision decide(String raw, Set<String> builtin) {
        return decide(raw, builtin, null, null);
    }

    /**
     * Allow wins over the user's block list, which wins over the built-in list.
     * Single-label entries are ignored: see shared/matcher-spec.md.
     */
    public static Decision decide(String raw, Set<String> builtin, Set<String> blocked, Set<String> allowed) {
        String host = normalizeHost(raw);
        if (host == null) return new Decision(false, REASON_INVALID, null, null);
        int i = 0;
        while (true) {
            String s = suffixAt(host, i);
            if (s == null) break;
            if (allowed != null && allowed.contains(s)) return new Decision(false, REASON_ALLOWED, s, host);
            i += s.indexOf('.') + 1;
        }
        i = 0;
        while (true) {
            String s = suffixAt(host, i);
            if (s == null) break;
            if (blocked != null && blocked.contains(s)) return new Decision(true, REASON_CUSTOM, s, host);
            i += s.indexOf('.') + 1;
        }
        i = 0;
        while (true) {
            String s = suffixAt(host, i);
            if (s == null) break;
            if (builtin != null && builtin.contains(s)) return new Decision(true, REASON_BUILTIN, s, host);
            i += s.indexOf('.') + 1;
        }
        return new Decision(false, REASON_NONE, null, host);
    }
}
