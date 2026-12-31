package de.jadenk.nexonet.node.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class DownloadsTest {

    @Test
    void parsesSingleRanges() {
        long size = 2_791_728_742L;
        assertEquals(new Downloads.Range(1_073_741_824L, size - 1), Downloads.parse("bytes=1073741824-", size));
        assertEquals(new Downloads.Range(0, 99), Downloads.parse("bytes=0-99", size));
        assertEquals(new Downloads.Range(size - 500, size - 1), Downloads.parse("bytes=-500", size));
        assertEquals(new Downloads.Range(10, size - 1), Downloads.parse("bytes=10-99999999999", size));
        assertEquals(new Downloads.Range(0, 9), Downloads.parse("bytes=-50", 10));
    }

    @Test
    void rejectsWhatCannotBeServed() {
        assertNull(Downloads.parse(null, 100));
        assertNull(Downloads.parse("bytes=100-", 100));
        assertNull(Downloads.parse("bytes=50-10", 100));
        assertNull(Downloads.parse("bytes=-0", 100));
        assertNull(Downloads.parse("bytes=-", 100));
        assertNull(Downloads.parse("bytes=0-1,5-9", 100));
        assertNull(Downloads.parse("items=0-1", 100));
        assertNull(Downloads.parse("bytes=0-", 0));
    }
}
