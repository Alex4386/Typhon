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
import java.util.concurrent.ConcurrentHashMap;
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
 *
 * <p>Reading does not wait for the writer: a file whose write or deletion is queued is answered from
 * the queue, and only a path that a folder's move or deletion still bears on is waited for. A save in
 * progress costs the world thread nothing when it reads.
 */
public final class StoreIo implements AutoCloseable {
    /**
     * What to write, built on the writer thread (compression and checksums are not the world thread's
     * work). A read of the file while it is queued builds it again on the reader's thread, so it must
     * give the same bytes each time.
     */
    public interface Content {
        byte[] bytes() throws IOException;
    }

    public interface Log {
        void log(Level level, String message);
    }

    private static final Log SYSTEM_LOG = (level, message) -> System.getLogger("Typhon").log(level, message);

    private final ExecutorService writer; // null: inline
    private final Log log;
    private final AtomicInteger queued = new AtomicInteger();
    /** The path of every operation that failed and was not taken yet. One writer serves several worlds. */
    private final java.util.concurrent.ConcurrentLinkedQueue<Path> failures = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** Paths with an operation queued or running, and how many. */
    private final ConcurrentHashMap<Path, Integer> pending = new ConcurrentHashMap<>();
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
        write(file, content, null);
    }

    /**
     * {@link #write(Path, Content)}, telling the caller when it did not happen.
     *
     * @param onFailure run on the writer's thread if the file could not be written (the old file is
     *     still there): the caller marks its data as unsaved again. May be null.
     */
    public void write(Path file, Content content, Runnable onFailure) {
        if (writer != null) ahead.put(file, content);
        run("write " + file, onFailure, file, null, () -> {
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
        delete(path, null);
    }

    /** {@link #delete(Path)}; {@code onFailure} as for {@link #write(Path, Content, Runnable)}. */
    public void delete(Path path, Runnable onFailure) {
        if (writer != null) ahead.put(path, GONE);
        run("delete " + path, onFailure, path, null, () -> deleteTree(path));
    }

    /** Renames a file or folder. Fails (logged, counted) if the target exists. */
    public void move(Path from, Path to) {
        run("move " + from, null, from, to, () -> {
            Files.createDirectories(to.getParent());
            Files.move(from, to);
        });
    }

    /** Whether an operation on this path, on a folder it is in or on something inside it is queued or running. */
    public boolean pending(Path path) {
        if (queued.get() == 0) return false;
        for (Path busy : pending.keySet()) if (path.startsWith(busy) || busy.startsWith(path)) return true;
        return false;
    }

    /**
     * {@link #pending} for a file: nothing is inside a file, so only an operation on it or on a folder it
     * is in bears on it, and those are looked up, not every queued path compared. A save asks this for
     * each file still in flight: compared with the whole queue, that took milliseconds.
     */
    public boolean pendingFile(Path file) {
        if (queued.get() == 0) return false;
        for (Path p = file; p != null; p = p.getParent()) if (pending.containsKey(p)) return true;
        return false;
    }

    /**
     * Waits for the operations queued for this path, a folder it is in or something inside it, and
     * only those: the writer runs them in order, so the last queued on each such path is enough.
     */
    private void settle(Path path) {
        if (writer == null || queued.get() == 0) return;
        for (java.util.Map.Entry<Path, java.util.concurrent.CompletableFuture<Void>> e : last.entrySet()) {
            Path busy = e.getKey();
            if (!(path.startsWith(busy) || busy.startsWith(path))) continue;
            try {
                e.getValue().get();
            } catch (InterruptedException x) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException x) {
                // failures are logged and counted by the operation itself
            }
        }
    }

    /** Waits for the operations queued on a path, a folder it is in or anything inside it, and only those. */
    public void await(Path path) {
        settle(path);
    }

    // ---- what is queued, for reads that do not wait for the writer ----

    /**
     * The newest content queued for each file whose write or deletion is not done ({@link #GONE} for a
     * deletion). A read of such a file is answered from here on the caller's thread, and the caller
     * does not wait for the writer to get to it: a world opened again on the folder another one is
     * still writing reads what that one queued, not what is on disk yet.
     */
    private final ConcurrentHashMap<Path, Object> ahead = new ConcurrentHashMap<>();
    private static final Object GONE = new Object();

    /** The queued content of exactly this file, if nothing else queued (a folder's move or deletion) bears on it; else null. */
    private Object ahead(Path path) {
        Object a = ahead.get(path);
        if (a == null) return null;
        for (Path busy : pending.keySet()) {
            if (busy.equals(path)) continue;
            if (path.startsWith(busy) || busy.startsWith(path) && !ahead.containsKey(busy)) return null;
        }
        return a;
    }

    /** Whether everything queued in a folder is a file's write or deletion this store knows the outcome of. */
    private boolean known(Path directory) {
        for (Path busy : pending.keySet()) {
            if (directory.startsWith(busy) && !busy.equals(directory)) return false;
            if (busy.startsWith(directory) && !ahead.containsKey(busy)) return false;
        }
        return true;
    }

    /** The last operation queued on each path that is still queued or running. */
    private final ConcurrentHashMap<Path, java.util.concurrent.CompletableFuture<Void>> last = new ConcurrentHashMap<>();

    // ---- synchronous operations: they first wait for what is queued for the same path, and only that ----

    /** The bytes of a file, or null if there is none. */
    public byte[] read(Path file) throws IOException {
        Object queued = ahead(file);
        if (queued != null) return queued == GONE ? null : ((Content) queued).bytes();
        settle(file);
        try {
            return Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    /** The names of the files in a folder; none if it does not exist. */
    public java.util.List<String> list(Path directory) {
        // what is queued in it is known: the folder as it will be, from the disk and the queue, without waiting
        boolean known = writer != null && queued.get() > 0 && known(directory);
        if (!known) settle(directory);
        java.util.List<String> names = new java.util.ArrayList<>();
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            files.forEach(file -> names.add(file.getFileName().toString()));
        } catch (NoSuchFileException e) {
            // nothing was ever saved here
        } catch (IOException e) {
            log.log(Level.ERROR, "Typhon store: could not list " + directory + ": " + e);
        }
        if (known) {
            // a file the writer is replacing shows as its .tmp meanwhile
            names.removeIf(name -> name.endsWith(".tmp"));
            for (java.util.Map.Entry<Path, Object> e : ahead.entrySet()) {
                Path path = e.getKey();
                if (!path.startsWith(directory) || path.equals(directory)) continue;
                String name = directory.relativize(path).getName(0).toString();
                boolean child = path.getParent().equals(directory);
                if (e.getValue() != GONE) {
                    if (!names.contains(name)) names.add(name);
                } else if (child) {
                    names.remove(name);
                }
            }
        }
        return names;
    }

    public boolean exists(Path path) {
        Object queued = ahead(path);
        if (queued != null) return queued != GONE;
        settle(path);
        return Files.exists(path);
    }

    /** Moves a file that cannot be read to {@code <name>.unreadable} and logs why. It is never read again. */
    public void setAside(Path file, String reason) {
        settle(file);
        Path aside = file.resolveSibling(file.getFileName() + ".unreadable");
        try {
            Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
            log.log(Level.ERROR, "Typhon cannot read " + file + " (" + reason + "); it was moved to " + aside.getFileName());
        } catch (IOException e) {
            log.log(Level.ERROR, "Typhon cannot read " + file + " (" + reason + ") and could not move it aside: " + e);
        }
    }

    /**
     * Runs tasks on the writer thread, after every operation queued before them (inline: at once):
     * the executor of {@link me.alex4386.typhon.core.job.IoJob}s, so that their reads and writes
     * keep the order of the store's own.
     */
    public java.util.concurrent.Executor executor() {
        if (writer == null) return Runnable::run;
        return task -> {
            queued.incrementAndGet();
            try {
                writer.execute(() -> {
                    try {
                        task.run();
                    } finally {
                        queued.decrementAndGet();
                    }
                });
            } catch (RuntimeException e) {
                queued.decrementAndGet();
                throw e;
            }
        };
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
        int count = 0;
        while (failures.poll() != null) count++;
        return count;
    }

    /** Operations on {@code directory} or something in it that failed and were not taken yet: the failures of one world. */
    public int takeFailures(Path directory) {
        int[] count = new int[1];
        failures.removeIf(path -> {
            if (!path.startsWith(directory)) return false;
            count[0]++;
            return true;
        });
        return count[0];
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

    private void run(String what, Runnable onFailure, Path path, Path other, Operation operation) {
        java.util.concurrent.CompletableFuture<Void> done = new java.util.concurrent.CompletableFuture<>();
        // what this operation put ahead of the disk: gone from there once the disk has it (unless a newer one replaced it)
        Object aheadOf = writer == null ? null : ahead.get(path);
        Runnable task = () -> {
            try {
                operation.run();
            } catch (IOException | RuntimeException e) {
                failures.add(path);
                log.log(Level.ERROR, "Typhon store: could not " + what + ": " + e);
                // before the path stops counting as pending: who sees it settled also sees that it failed
                if (onFailure != null) onFailure.run();
            } finally {
                pending.compute(path, (p, n) -> n == null || n <= 1 ? null : Integer.valueOf(n - 1));
                if (other != null) pending.compute(other, (p, n) -> n == null || n <= 1 ? null : Integer.valueOf(n - 1));
                queued.decrementAndGet();
                last.remove(path, done);
                if (other != null) last.remove(other, done);
                if (aheadOf != null) ahead.remove(path, aheadOf);
                done.complete(null);
            }
        };
        queued.incrementAndGet();
        pending.merge(path, 1, Integer::sum);
        if (other != null) pending.merge(other, 1, Integer::sum);
        last.put(path, done);
        if (other != null) last.put(other, done);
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
