package me.alex4386.typhon.core.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.lang.System.Logger.Level;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The file operations of a store, done in the order they were asked for: on one writer thread
 * ({@link #threaded}), or on the caller ({@link #inline}, for tests). A file is written as
 * {@code <name>.tmp}, forced to disk and renamed over the old one, so a crash leaves either the
 * old file or the new one, never half of one.
 */
public final class StoreIo implements AutoCloseable {
    /** What to write, built on the writer thread (compression and checksums are not the world thread's work). */
    public interface Content {
        byte[] bytes() throws IOException;
    }

    public interface Log {
        void log(Level level, String message);
    }

    private static final Log SYSTEM_LOG = (level, message) -> System.getLogger("Typhon").log(level, message);

    private final ExecutorService writer; // null: inline
    private final Log log;
    private final AtomicInteger queued = new AtomicInteger(), failures = new AtomicInteger();
    private final AtomicBoolean warnedNotAtomic = new AtomicBoolean();

    private StoreIo(ExecutorService writer, Log log) {
        this.writer = writer;
        this.log = log == null ? SYSTEM_LOG : log;
    }

    /** Does everything on the calling thread. */
    public static StoreIo inline() {
        return new StoreIo(null, null);
    }

    public static StoreIo inline(Log log) {
        return new StoreIo(null, log);
    }

    /** Writes on one daemon thread of that name; {@link #close} waits for it. */
    public static StoreIo threaded(String threadName, Log log) {
        return new StoreIo(Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, threadName);
            thread.setDaemon(true);
            return thread;
        }), log);
    }

    public void log(Level level, String message) {
        log.log(level, message);
    }

    // ---- queued operations ----

    /** Replaces {@code file} with the content, atomically. Creates the folders it needs. */
    public void write(Path file, Content content) {
        run("write " + file, () -> {
            byte[] bytes = content.bytes();
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            replace(tmp, file);
        });
    }

    /** Deletes a file, or a folder with everything in it. Nothing happens if it does not exist. */
    public void delete(Path path) {
        run("delete " + path, () -> deleteTree(path));
    }

    /** Renames a file or folder. Fails (logged, counted) if the target exists. */
    public void move(Path from, Path to) {
        run("move " + from, () -> {
            Files.createDirectories(to.getParent());
            Files.move(from, to);
        });
    }

    // ---- synchronous operations: they first wait for everything queued ----

    /** The bytes of a file, or null if there is none. */
    public byte[] read(Path file) throws IOException {
        drain();
        try {
            return Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    /** The names of the files in a folder; none if it does not exist. */
    public java.util.List<String> list(Path directory) {
        drain();
        java.util.List<String> names = new java.util.ArrayList<>();
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            files.forEach(file -> names.add(file.getFileName().toString()));
        } catch (NoSuchFileException e) {
            // nothing was ever saved here
        } catch (IOException e) {
            log.log(Level.ERROR, "Typhon store: could not list " + directory + ": " + e);
        }
        return names;
    }

    public boolean exists(Path path) {
        drain();
        return Files.exists(path);
    }

    /** Moves a file that cannot be read to {@code <name>.unreadable} and logs why. It is never read again. */
    public void setAside(Path file, String reason) {
        drain();
        Path aside = file.resolveSibling(file.getFileName() + ".unreadable");
        try {
            Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
            log.log(Level.ERROR, "Typhon cannot read " + file + " (" + reason + "); it was moved to " + aside.getFileName());
        } catch (IOException e) {
            log.log(Level.ERROR, "Typhon cannot read " + file + " (" + reason + ") and could not move it aside: " + e);
        }
    }

    /** Returns when everything queued so far is on disk (or has failed). */
    public void drain() {
        if (writer == null || queued.get() == 0) return;
        try {
            writer.submit(() -> { }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    /** Operations that failed since the last call. */
    public int takeFailures() {
        return failures.getAndSet(0);
    }

    /** Waits for the queue and stops the writer. */
    @Override
    public void close() {
        if (writer == null) return;
        drain();
        writer.shutdown();
    }

    // ---- implementation ----

    private interface Operation {
        void run() throws IOException;
    }

    private void run(String what, Operation operation) {
        Runnable task = () -> {
            try {
                operation.run();
            } catch (IOException | RuntimeException e) {
                failures.incrementAndGet();
                log.log(Level.ERROR, "Typhon store: could not " + what + ": " + e);
            } finally {
                queued.decrementAndGet();
            }
        };
        queued.incrementAndGet();
        if (writer == null) task.run();
        else writer.execute(task);
    }

    private void replace(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            if (!warnedNotAtomic.getAndSet(true))
                log.log(Level.WARNING, "Typhon store: this file system has no atomic rename (" + file.getParent()
                        + "); files are replaced without it, and a crash during a save can lose one");
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException e) throws IOException {
                if (e != null) throw e;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
