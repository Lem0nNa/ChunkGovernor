package chunkgroups.core;

import chunkgroups.logic.ChunkGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CG-05：启动去重只删除真正重复的条目，保留首条及原有顺序。 */
class GroupStoreDedupeTest {
    @TempDir
    Path directory;

    @AfterEach
    void resetTeams() {
        Teams.prepareLoad(null, null).apply();
    }

    @Test
    void t1KeepsOneOfTwoIdenticalChunksInSameGroup() {
        GroupStore store = newStore();
        ChunkGroup group = store.create("A", "minecraft:overworld");
        group.addChunk(10, 20);
        group.addChunk(10, 20);

        assertEquals(1, store.dedupe());
        assertEquals(List.of("10,20"), coords(group));
    }

    @Test
    void t2KeepsOneOfThreeIdenticalChunksAndReportsTwoRemoved() {
        GroupStore store = newStore();
        ChunkGroup group = store.create("A", "minecraft:overworld");
        group.addChunk(10, 20);
        group.addChunk(10, 20);
        group.addChunk(10, 20);

        assertEquals(2, store.dedupe());
        assertEquals(List.of("10,20"), coords(group));
    }

    @Test
    void t3CrossGroupDuplicateStaysWithFirstGroupInTraversalOrder() {
        GroupStore store = newStore();
        ChunkGroup first = store.create("A", "minecraft:overworld");
        first.addChunk(1, 1);
        first.addChunk(2, 2);
        ChunkGroup second = store.create("B", "minecraft:overworld");
        second.addChunk(1, 1);

        assertEquals(1, store.dedupe());
        assertEquals(List.of("1,1", "2,2"), coords(first));
        assertEquals(List.of(), coords(second));
    }

    @Test
    void t4SameCoordinatesInDifferentDimensionsAreBothKept() {
        GroupStore store = newStore();
        ChunkGroup overworld = store.create("A", "minecraft:overworld");
        overworld.addChunk(5, 5);
        ChunkGroup nether = store.create("B", "minecraft:the_nether");
        nether.addChunk(5, 5);

        assertEquals(0, store.dedupe());
        assertEquals(List.of("5,5"), coords(overworld));
        assertEquals(List.of("5,5"), coords(nether));
    }

    @Test
    void t5MixedDuplicatesKeepFirstOccurrenceOrder() {
        GroupStore store = newStore();
        ChunkGroup group = store.create("A", "minecraft:overworld");
        group.addChunk(0, 0);
        group.addChunk(1, 0);
        group.addChunk(0, 0);
        group.addChunk(2, 0);
        group.addChunk(1, 0);
        group.addChunk(3, 0);

        assertEquals(2, store.dedupe());
        assertEquals(List.of("0,0", "1,0", "2,0", "3,0"), coords(group));
    }

    @Test
    void t6NoDuplicatesLeavesDataAndFileUntouched() throws IOException {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = newStore(file);
        ChunkGroup group = store.create("A", "minecraft:overworld");
        group.addChunk(0, 0);
        group.addChunk(1, 0);
        group.addChunk(2, 0);
        store.save();
        String before = Files.readString(file);

        assertEquals(0, store.dedupe());
        assertEquals(List.of("0,0", "1,0", "2,0"), coords(group));
        assertEquals(before, Files.readString(file));
    }

    @Test
    void t7DedupeIsIdempotent() {
        GroupStore store = newStore();
        ChunkGroup group = store.create("A", "minecraft:overworld");
        group.addChunk(0, 0);
        group.addChunk(0, 0);
        group.addChunk(1, 0);
        group.addChunk(0, 0);

        assertEquals(2, store.dedupe());
        List<String> afterFirst = coords(group);
        assertEquals(0, store.dedupe());
        assertEquals(afterFirst, coords(group));
    }

    @Test
    void t8KeptChunksPreserveOriginalRelativeOrder() {
        GroupStore store = newStore();
        ChunkGroup group = store.create("A", "minecraft:overworld");
        group.addChunk(4, 4);
        group.addChunk(1, 1);
        group.addChunk(4, 4);
        group.addChunk(2, 2);
        group.addChunk(1, 1);
        group.addChunk(3, 3);

        assertEquals(2, store.dedupe());
        assertEquals(List.of("4,4", "1,1", "2,2", "3,3"), coords(group));
    }

    @Test
    void t9DedupedDataSurvivesSaveAndReload() {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = newStore(file);
        ChunkGroup first = store.create("A", "minecraft:overworld");
        first.addChunk(10, 20);
        first.addChunk(10, 20);
        first.addChunk(11, 20);
        ChunkGroup second = store.create("B", "minecraft:overworld");
        second.addChunk(10, 20);
        second.addChunk(12, 20);
        ChunkGroup nether = store.create("C", "minecraft:the_nether");
        nether.addChunk(10, 20);

        assertEquals(2, store.dedupe());
        assertTrue(Files.exists(file));

        GroupStore reloaded = new GroupStore();
        reloaded.init(file);
        assertTrue(reloaded.load());
        assertEquals(List.of("10,20", "11,20"), coords(reloaded.get("A")));
        assertEquals(List.of("12,20"), coords(reloaded.get("B")));
        assertEquals(List.of("10,20"), coords(reloaded.get("C")));
        assertTrue(reloaded.duplicates(10).isEmpty());
        assertEquals(0, reloaded.dedupe());
    }

    private GroupStore newStore() {
        return newStore(directory.resolve("chunkgroups.json"));
    }

    private static GroupStore newStore(Path file) {
        GroupStore store = new GroupStore();
        store.init(file);
        assertTrue(store.load());
        return store;
    }

    private static List<String> coords(ChunkGroup group) {
        return group.chunks().stream().map(c -> c.x() + "," + c.z()).toList();
    }
}
