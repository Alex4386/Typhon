package me.alex4386.typhon.core.store;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The volcanoes of one world: {@code volcanoes/<name>/volcano.json}. A host may keep state of its
 * own in a child folder of the volcano ({@link #hostDirectory}); it moves and dies with the volcano.
 */
public final class VolcanoFiles {
    static final String FILE = "volcano.json";

    private final Path directory;
    private final StoreIo io;
    private final Map<String, VolcanoRecord> dirty = new LinkedHashMap<>();
    /** Names whose volcano.json could not be written; added by the writer's thread. */
    private final java.util.concurrent.ConcurrentLinkedQueue<String> failed = new java.util.concurrent.ConcurrentLinkedQueue<>();

    VolcanoFiles(Path directory, StoreIo io) {
        this.directory = directory;
        this.io = io;
    }

    private static final Set<String> RESERVED = Set.of("con", "prn", "aux", "nul", "com1", "com2", "com3", "com4",
            "com5", "com6", "com7", "com8", "com9", "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    /**
     * Why a volcano cannot have this name, or null if it can. The name is a folder name, and the
     * world may be copied to any operating system.
     */
    public static String checkName(String name) {
        if (name == null || name.isEmpty()) return "a volcano needs a name";
        if (name.length() > 64) return "a volcano name has at most 64 characters";
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f || "/\\:*?\"<>|".indexOf(c) >= 0) return "a volcano name cannot contain '" + c + "'";
        }
        if (name.startsWith(".") || name.endsWith(".") || name.startsWith(" ") || name.endsWith(" "))
            return "a volcano name cannot start or end with a dot or a space";
        int dot = name.indexOf('.');
        if (RESERVED.contains((dot < 0 ? name : name.substring(0, dot)).toLowerCase(Locale.ROOT)))
            return "\"" + name + "\" is a reserved file name on Windows";
        return null;
    }

    private static String checked(String name) {
        String problem = checkName(name);
        if (problem != null) throw new IllegalArgumentException(problem);
        return name;
    }

    public Path directory(String name) {
        return directory.resolve(checked(name));
    }

    /** Folder for state only one host understands ({@code "paper"}); the other host never touches it. */
    public Path hostDirectory(String name, String host) {
        return directory(name).resolve(host);
    }

    /** Names of the volcanoes on disk (folders holding a volcano.json), sorted. */
    public List<String> names() throws IOException {
        io.await(directory); // the volcanoes' own queued writes, not every world's
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(directory)) return names;
        try (Stream<Path> children = Files.list(directory)) {
            for (Path child : (Iterable<Path>) children::iterator)
                if (Files.isRegularFile(child.resolve(FILE))) names.add(child.getFileName().toString());
        }
        Collections.sort(names);
        return names;
    }

    /**
     * Reads one volcano. A file that is not exactly a volcano.json of this format (damaged, another
     * format, a missing or unknown key, a name that is not its folder's) is set aside and logged.
     *
     * @return the record, or null if there is no readable one
     */
    public VolcanoRecord read(String name) {
        Path file = directory(name).resolve(FILE);
        try {
            byte[] bytes = io.read(file);
            if (bytes == null) return null;
            VolcanoRecord record = VolcanoRecord.fromJson(Json.parse(bytes));
            if (!record.name.equals(name)) throw new IOException("it names the volcano \"" + record.name + "\"");
            return record;
        } catch (IOException | RuntimeException e) {
            io.setAside(file, e.getMessage() == null ? e.toString() : e.getMessage());
            return null;
        }
    }

    /** The envelope could be read but what is in it could not: the file is set aside like any unreadable one. */
    public void setAside(String name, String reason) {
        dirty.remove(name);
        io.setAside(directory(name).resolve(FILE), reason);
    }

    /** The volcano changed: its file is written by the next save, from the record as it is then. */
    public void write(VolcanoRecord record) {
        dirty.put(checked(record.name), record);
    }

    /** Deletes the volcano's folder, with the host's state in it. Region data of its uid is dropped by its layers. */
    public void delete(String name) {
        dirty.remove(name);
        io.delete(directory(name));
    }

    /** Moves the volcano's folder. The caller renames the record and calls {@link #write}. */
    public void rename(String from, String to) {
        if (from.equals(to)) return;
        Path target = directory(to);
        if (io.exists(target)) throw new IllegalArgumentException("a volcano named \"" + to + "\" exists in this world");
        VolcanoRecord pending = dirty.remove(from);
        if (pending != null) dirty.put(to, pending);
        if (io.exists(directory(from))) io.move(directory(from), target);
    }

    /**
     * The volcanoes whose file could not be written since the last call: the caller hands those that
     * still exist to {@link #write} again.
     */
    public List<String> takeFailed() {
        List<String> names = new ArrayList<>();
        for (String name = failed.poll(); name != null; name = failed.poll()) names.add(name);
        return names;
    }

    /** @return files queued */
    int save() {
        int n = 0;
        for (Map.Entry<String, VolcanoRecord> e : dirty.entrySet()) {
            VolcanoRecord record = e.getValue();
            if (!record.name.equals(e.getKey()))
                throw new IllegalStateException("volcano \"" + e.getKey() + "\" was renamed to \"" + record.name
                        + "\" without VolcanoFiles.rename");
            // the tree is taken here and written out as text on the writer: a volcano's file can be a megabyte
            JsonObject json = record.toJson();
            if (json.get("nodes") instanceof JsonObject nodes) json.add("nodes", nodes.deepCopy());
            if (json.get("engines") instanceof JsonObject engines) json.add("engines", engines.deepCopy());
            String name = record.name;
            io.write(directory(name).resolve(FILE), () -> Json.bytes(json), () -> failed.add(name));
            n++;
        }
        dirty.clear();
        return n;
    }

    boolean dirty() {
        return !dirty.isEmpty();
    }
}
