package chunkgroups.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroupStoreSaveTest {
    @TempDir
    Path directory;

    @AfterEach
    void resetTeams() {
        Teams.prepareLoad(null, null).apply();
    }

    @Test
    void writesAndAdvancesEpoch() throws IOException {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = new GroupStore();
        store.init(file);
        assertTrue(store.load());
        store.create("alpha", "minecraft:overworld");

        assertEquals(0, store.saveEpoch());
        assertEquals(SaveResult.OK, store.saveWithResult());
        assertEquals(1, store.saveEpoch());
        assertTrue(Files.readString(file).contains("\"alpha\""));

        store.save();
        assertEquals(2, store.saveEpoch());
    }

    @Test
    void periodicSaveSkipsCleanStateAndPersistsRuntimeDebt() throws IOException {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = new GroupStore();
        store.init(file);
        assertTrue(store.load());
        var group = store.create("alpha", "minecraft:overworld");

        store.saveIfChanged();
        store.saveIfChanged();
        assertEquals(1, store.saveEpoch());

        group.runtime.pendingShift = 7;
        store.saveIfChanged();
        store.saveIfChanged();
        assertEquals(2, store.saveEpoch());
        assertTrue(Files.readString(file).contains("\"pendingShift\": 7"));
    }

    @Test
    void disabledDoesNotWriteOrAdvanceEpoch() throws IOException {
        GroupStore uninitialised = new GroupStore();
        assertEquals(SaveResult.DISABLED, uninitialised.saveWithResult());
        assertDoesNotThrow(uninitialised::save);
        assertEquals(0, uninitialised.saveEpoch());

        Path file = directory.resolve("chunkgroups.json");
        Files.writeString(file, """
                {"version":999,"groups":[{"name":"keep"}]}
                """);
        GroupStore store = new GroupStore();
        store.init(file);
        assertFalse(store.load());
        String before = Files.readString(file);

        assertEquals(SaveResult.DISABLED, store.saveWithResult());
        assertDoesNotThrow(store::save);
        assertEquals(before, Files.readString(file));
        assertEquals(0, store.saveEpoch());
    }

    @Test
    void ioErrorsAreReturnedBySaveWithResultAndSwallowedBySave() throws IOException {
        Path file = directory.resolve("chunkgroups.json");
        GroupStore store = new GroupStore();
        store.init(file);
        assertTrue(store.load());
        Files.createDirectory(file);

        long epoch = store.saveEpoch();
        assertEquals(SaveResult.IO_ERROR, store.saveWithResult());
        assertEquals(epoch, store.saveEpoch());
        assertDoesNotThrow(store::save);
        assertEquals(epoch, store.saveEpoch());
    }

    @Test
    void runtimeErrorsAreReturnedBySaveWithResultAndPropagatedBySave() throws IOException {
        Path zip = directory.resolve("store.zip");
        URI uri = URI.create("jar:" + zip.toUri());
        FileSystem fs = FileSystems.newFileSystem(uri, Map.of("create", "true"));
        GroupStore store = new GroupStore();
        try {
            Path file = fs.getPath("/chunkgroups.json");
            store.init(file);
            assertTrue(store.load());
        } finally {
            fs.close();
        }

        long epoch = store.saveEpoch();
        assertEquals(SaveResult.RUNTIME_ERROR, store.saveWithResult());
        assertEquals(epoch, store.saveEpoch());
        assertThrows(RuntimeException.class, store::save);
    }
}
