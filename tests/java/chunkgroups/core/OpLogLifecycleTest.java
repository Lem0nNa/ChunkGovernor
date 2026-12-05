package chunkgroups.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpLogLifecycleTest {
    private static final String LOG = "chunkgroups-oplog.jsonl";
    @TempDir
    Path world;

    @AfterEach
    void unbind() {
        OpLog.unbind();
        Apply.unbind();
    }

    @Test
    void restartRecoversMaxFromEveryRetainedSegmentAndPagesWithoutGaps() throws Exception {
        for (int i = 0; i < 8; i++) {
            Path log = world.resolve(i == 0 ? LOG : LOG + "." + i);
            // A previous buggy restart may have written lower numbers into a newer segment.
            long seq = i == 7 ? 400 : 200 - i;
            Files.writeString(log, line(seq, "段-" + i) + "\n");
        }
        var current = world.resolve(LOG);
        Files.writeString(current, "{truncated", java.nio.file.StandardOpenOption.APPEND);
        OpLog.bind(world);
        assertTrue(write("new"));

        var first = OpLog.page(null, null, 1, 3, true);
        var second = OpLog.page(null, null, 2, 3, true);
        assertEquals(List.of(401L, 200L, 199L, 198L), sequences(first));
        assertEquals(List.of(198L, 197L, 196L, 195L), sequences(second));
        OpLog.unbind();
        OpLog.bind(world);
        assertEquals(List.of(401L, 200L, 199L, 198L, 197L, 196L, 195L, 194L, 400L),
                sequences(OpLog.newest(null, null, 0, 20)));
        assertEquals(9, OpLog.total());
        assertTrue(write("next"));
        assertEquals(402, OpLog.recent(1).getFirst().seq());
    }

    @Test
    void moreThanEightRotationsRetainOnlyRecentSegmentsAndContinueAfterRestart() throws Exception {
        var current = world.resolve(LOG);
        OpLog.bind(world);
        assertTrue(write("start"));
        // Trigger the production size check with blank padding and retain only actual log entries.
        String padding = (" ".repeat(64 * 1024 - 1) + "\n").repeat(128);
        for (int i = 0; i < 9; i++) {
            Files.writeString(current, padding, java.nio.file.StandardOpenOption.APPEND);
            assertTrue(write("rotation-" + i));
        }
        OpLog.unbind();
        OpLog.bind(world);
        assertEquals(8, OpLog.total());
        assertTrue(write("after restart"));
        assertEquals(List.of(11L, 10L, 9L, 8L, 7L, 6L, 5L, 4L, 3L),
                sequences(OpLog.newest(null, null, 0, 20)));
    }

    @Test
    void maximumSequenceRemainsVisibleAndFurtherWritesAreRefused() throws Exception {
        Files.writeString(world.resolve(LOG), line(Long.MAX_VALUE - 1, "edge") + "\n");
        OpLog.bind(world);
        assertTrue(write("last"));
        assertFalse(write("overflow"));
        OpLog.record(OpLog.Cat.ADMIN, "tester", null, "ordinary overflow", "", null, null, null);
        OpLog.unbind();
        OpLog.bind(world);
        assertEquals(List.of(Long.MAX_VALUE, Long.MAX_VALUE - 1),
                sequences(OpLog.newest(null, null, 0, 5)));
        assertFalse(write("still exhausted"));
    }

    @Test
    void newWorldClearsRequestsAndLogsAndSameWorldBindIsIdempotent() throws Exception {
        Path a = Files.createDirectory(world.resolve("a"));
        Path b = Files.createDirectory(world.resolve("b"));
        Apply.bind(a);
        OpLog.bind(a);
        var aRequest = Apply.add("A", "uuid-a", "quota", 1, null, "overworld", 0, 0, "");
        Apply.record(aRequest, "ok", "tester");
        assertTrue(write("A"));
        Apply.bind(a.resolve("."));
        OpLog.bind(a.resolve("."));
        assertEquals(1, Apply.history(10).size());
        assertEquals(List.of(1L), sequences(OpLog.recent(10)));

        Apply.bind(b);
        OpLog.bind(b);
        assertTrue(Apply.all().isEmpty());
        assertTrue(Apply.history(10).isEmpty());
        assertTrue(OpLog.newest(null, null, 0, 10).isEmpty());
        var bRequest = Apply.add("B", "uuid-b", "quota", 1, null, "overworld", 0, 0, "");
        assertEquals(1, bRequest.id());
        assertTrue(write("B"));
        assertEquals(1, OpLog.recent(1).getFirst().seq());

        Apply.unbind();
        OpLog.unbind();
        Apply.bind(a);
        OpLog.bind(a);
        assertEquals("A", Apply.get(1).player());
        assertEquals(1, Apply.history(10).size());
        assertEquals("A", OpLog.newest(null, null, 0, 1).getFirst().action());
        Apply.bind(b);
        OpLog.bind(b);
        assertEquals("B", Apply.get(1).player());
        assertTrue(Apply.history(10).isEmpty());
        assertEquals("B", OpLog.newest(null, null, 0, 1).getFirst().action());
    }

    private static List<Long> sequences(List<OpLog.Entry> entries) {
        return entries.stream().map(OpLog.Entry::seq).toList();
    }

    private static boolean write(String action) {
        return OpLog.recordChecked(OpLog.Cat.ADMIN, "tester", null, action, "", null, null, null);
    }

    private static String line(long seq, String action) {
        return "{\"t\":1,\"n\":" + seq + ",\"act\":\"" + action + "\"}";
    }
}
