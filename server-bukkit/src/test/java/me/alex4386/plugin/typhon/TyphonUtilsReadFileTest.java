package me.alex4386.plugin.typhon;

import static org.junit.jupiter.api.Assertions.assertEquals;

import me.alex4386.typhon.core.store.StoreIo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A file the plugin has read can be replaced by the store. On Windows a reader left open keeps the
 * file's handle, and the rename over it is refused (AccessDeniedException).
 */
class TyphonUtilsReadFileTest {
    @TempDir
    Path dir;

    @Test
    void aFileThatWasReadCanBeReplacedByTheStore() throws Exception {
        Path file = dir.resolve("core.json");
        Files.writeString(file, "{\"a\":1}");
        assertEquals(1L, TyphonUtils.parseJSON(file.toFile()).get("a"));

        StoreIo io = StoreIo.inline((level, message) -> { });
        io.write(file, () -> "{\"a\":2}".getBytes(StandardCharsets.UTF_8));
        assertEquals(0, io.takeFailures(), "the write over a file that was read");
        assertEquals("{\"a\":2}", Files.readString(file));
    }
}
