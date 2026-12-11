package com.aman.filter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** The in-memory "what was just blocked" ring: bounded, newest first, never persisted. */
public class RecentBlocksTest {

    @Test public void newestFirst() {
        RecentBlocks.clear();
        RecentBlocks.add("a.example", 1L);
        RecentBlocks.add("b.example", 2L);
        List<RecentBlocks.Entry> list = RecentBlocks.snapshot();
        assertEquals(2, list.size());
        assertEquals("b.example", list.get(0).host);
        assertEquals("a.example", list.get(1).host);
    }

    @Test public void repeatsMoveToTheFrontInsteadOfFillingTheRing() {
        RecentBlocks.clear();
        RecentBlocks.add("a.example", 1L);
        RecentBlocks.add("b.example", 2L);
        RecentBlocks.add("a.example", 3L);
        List<RecentBlocks.Entry> list = RecentBlocks.snapshot();
        assertEquals(2, list.size());
        assertEquals("a.example", list.get(0).host);
        assertEquals(3L, list.get(0).atMs);
    }

    @Test public void boundedByCapacity() {
        RecentBlocks.clear();
        for (int i = 0; i < RecentBlocks.CAPACITY + 15; i++) RecentBlocks.add("h" + i + ".example", i);
        assertEquals(RecentBlocks.CAPACITY, RecentBlocks.size());
        assertEquals("h" + (RecentBlocks.CAPACITY + 14) + ".example", RecentBlocks.snapshot().get(0).host);
    }

    @Test public void clearEmptiesIt() {
        RecentBlocks.clear();
        RecentBlocks.add("a.example", 1L);
        RecentBlocks.clear();
        assertEquals(0, RecentBlocks.size());
        assertTrue(RecentBlocks.snapshot().isEmpty());
    }

    @Test public void ignoresEmptyNames() {
        RecentBlocks.clear();
        RecentBlocks.add(null, 1L);
        RecentBlocks.add("", 2L);
        assertEquals(0, RecentBlocks.size());
    }

    @Test public void snapshotIsACopy() {
        RecentBlocks.clear();
        RecentBlocks.add("a.example", 1L);
        List<RecentBlocks.Entry> first = RecentBlocks.snapshot();
        RecentBlocks.add("b.example", 2L);
        assertEquals(1, first.size());
    }
}
