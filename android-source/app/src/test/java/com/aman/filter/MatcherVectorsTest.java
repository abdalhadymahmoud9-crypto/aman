package com.aman.filter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Runs the same conformance vectors as tests/matcher.test.js, so the Java and JS
 * matchers cannot drift apart without a red build on one side.
 */
public class MatcherVectorsTest {

    private static Map<String, Object> vectors() throws Exception {
        File f = findVectors();
        String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        return Json.asObject(Json.parse(text));
    }

    /** Walks up from the module directory until shared/vectors.json shows up. */
    private static File findVectors() {
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        for (int depth = 0; depth < 6 && dir != null; depth++) {
            File candidate = new File(dir, "shared/vectors.json");
            if (candidate.isFile()) return candidate;
            dir = dir.getParentFile();
        }
        fail("shared/vectors.json not found from " + System.getProperty("user.dir"));
        return null;
    }

    private static Set<String> setOf(Object list) {
        Set<String> out = new HashSet<>();
        if (list == null) return out;
        for (Object o : Json.asArray(list)) out.add((String) o);
        return out;
    }

    @Test public void normalizeVectors() throws Exception {
        List<Object> cases = Json.asArray(vectors().get("normalize"));
        assertTrue("vectors file has normalize cases", cases.size() > 20);
        List<String> failures = new ArrayList<>();
        for (Object o : cases) {
            Map<String, Object> c = Json.asObject(o);
            Object input = c.get("input");
            Object expect = c.get("expect");
            String got = Matcher.normalizeHost(input instanceof String ? (String) input : null);
            String want = (String) expect;
            if (want == null ? got != null : !want.equals(got)) {
                failures.add(c.get("name") + ": got " + got + " want " + want);
            }
        }
        assertEquals("normalize failures: " + failures, 0, failures.size());
    }

    @Test public void suffixVectors() throws Exception {
        List<Object> cases = Json.asArray(vectors().get("suffixes"));
        for (Object o : cases) {
            Map<String, Object> c = Json.asObject(o);
            String host = (String) c.get("host");
            List<Object> want = Json.asArray(c.get("expect"));
            List<String> got = Matcher.candidateSuffixes(host);
            assertEquals("suffixes for " + host, want, new ArrayList<Object>(got));
        }
    }

    @Test public void decideVectors() throws Exception {
        List<Object> cases = Json.asArray(vectors().get("decide"));
        assertTrue("vectors file has decide cases", cases.size() > 20);
        List<String> failures = new ArrayList<>();
        for (Object o : cases) {
            Map<String, Object> c = Json.asObject(o);
            Map<String, Object> expect = Json.asObject(c.get("expect"));
            Matcher.Decision d = Matcher.decide(
                    (String) c.get("host"),
                    setOf(c.get("builtin")),
                    setOf(c.get("blocked")),
                    setOf(c.get("allowed")));
            boolean wantBlocked = Boolean.TRUE.equals(expect.get("blocked"));
            String wantReason = (String) expect.get("reason");
            String wantMatched = (String) expect.get("matched");
            if (d.blocked != wantBlocked || !wantReason.equals(d.reason)
                    || (wantMatched == null ? d.matched != null : !wantMatched.equals(d.matched))) {
                failures.add(c.get("name") + ": got " + d + " want " + wantBlocked + "/" + wantReason
                        + "/" + wantMatched);
            }
        }
        assertEquals("decide failures: " + failures, 0, failures.size());
    }

    @Test public void decideToleratesMissingLists() {
        assertEquals(Matcher.REASON_NONE, Matcher.decide("example.com", null).reason);
        assertEquals(Matcher.REASON_NONE, Matcher.decide("example.com", null, null, null).reason);
        assertNull(Matcher.decide("example.com", null).matched);
    }

    @Test public void decideIsFastEnoughForEveryDnsQuery() {
        Set<String> big = new HashSet<>();
        for (int i = 0; i < 100000; i++) big.add("d" + i + ".example");
        long started = System.nanoTime();
        for (int i = 0; i < 5000; i++) {
            Matcher.decide("sub.d" + (i % 100000) + ".example", big);
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        assertTrue("5000 lookups took " + ms + "ms", ms < 2000);
    }
}
