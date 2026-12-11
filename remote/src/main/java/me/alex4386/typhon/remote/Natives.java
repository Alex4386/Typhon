package me.alex4386.typhon.remote;

import tel.schich.libdatachannel.LibDataChannel;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The native libdatachannel, which the jars do not ship: fetched from Maven Central when web access
 * is enabled, checked against the SHA-256 sums pinned at build time (natives.properties, written by
 * the remote module's build), kept in the host's folder, and loaded from there.
 */
final class Natives {
    /** Where a native jar comes from. */
    interface Source {
        InputStream open(String fileName) throws IOException, InterruptedException;
    }

    /** The largest native jar we take (the Windows one is 4.2 MB). */
    static final long MAX_BYTES = 64L << 20;
    static final String PATH_PROPERTY = "libdatachannel.native.datachannel-java.path";

    /** The real library is loaded: once per process. */
    private static volatile boolean loaded;
    private static final Runnable INIT = LibDataChannel::initialize;

    private final Path dir;
    private final Source source;
    final String version;
    private final Properties sums;
    /** Loads the extracted library: {@link LibDataChannel#initialize}, or a stand-in in tests. */
    private final Runnable init;
    /** Why the library cannot load, once that is final: a failed link is not tried again. */
    private String error;

    /** From Maven Central into {@code dir}. */
    static Natives central(Path dir) {
        Properties p = pinned();
        String v = p.getProperty("version");
        return new Natives(dir, p, name -> http("https://repo1.maven.org/maven2/tel/schich/libdatachannel-java/" + v + "/" + name));
    }

    Natives(Path dir, Properties sums, Source source) {
        this(dir, sums, source, INIT);
    }

    Natives(Path dir, Properties sums, Source source, Runnable init) {
        this.init = init;
        this.dir = dir;
        this.sums = sums;
        this.version = sums.getProperty("version");
        this.source = source;
    }

    static Properties pinned() {
        Properties p = new Properties();
        try (InputStream in = Natives.class.getResourceAsStream("natives.properties")) {
            if (in == null) throw new IllegalStateException("natives.properties is missing from the jar");
            p.load(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return p;
    }

    private static InputStream http(String url) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpResponse<InputStream> r = client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(2)).GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        if (r.statusCode() != 200) {
            r.body().close();
            throw new IOException(url + " answered " + r.statusCode());
        }
        return r.body();
    }

    /**
     * Loads the library, fetching it first if it is not in the folder yet. Once per process: the
     * native code stays loaded.
     *
     * @return null when it is loaded, else why not
     */
    synchronized String load() {
        if (init == INIT && loaded) return null;
        if (error != null) return error;
        Path lib;
        try {
            String classifier = classifier(System.getProperty("os.name"), System.getProperty("os.arch"));
            String sum = classifier == null ? null : sums.getProperty(classifier);
            if (sum == null) return error = "there is no WebRTC library (libdatachannel) for " + System.getProperty("os.name") + " " + System.getProperty("os.arch");
            lib = extract(jar(classifier, sum), classifier);
        } catch (IOException | RuntimeException e) {
            // not kept: the next try fetches again (the network may be back)
            return "the WebRTC library could not be set up: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
        System.setProperty(PATH_PROPERTY, lib.toAbsolutePath().toString());
        try {
            init.run();
        } catch (LinkageError e) {
            // kept: a class whose initialisation failed stays failed until the JVM restarts (on Linux,
            // often a missing libssl.so.3 / libcrypto.so.3: the Linux build uses the system's OpenSSL 3)
            return error = "the WebRTC library does not load here: " + e + " (fix it and restart the server)";
        } catch (RuntimeException e) {
            return "the WebRTC library could not be set up: " + e.getMessage();
        }
        if (init == INIT) loaded = true;
        return null;
    }

    /**
     * The classifier of the native jar for a platform, as libdatachannel-java names them: {@code x86_64}
     * and {@code aarch64} for Linux, {@code windows-x86_64}, {@code macos-x86_64}, {@code macos-arm64};
     * null for any other.
     */
    static String classifier(String osName, String osArch) {
        String os = osName.toLowerCase(java.util.Locale.ROOT), arch = osArch.toLowerCase(java.util.Locale.ROOT);
        boolean mac = os.contains("mac");
        String prefix = os.contains("linux") ? "" : os.contains("win") ? "windows-" : mac ? "macos-" : null;
        String cpu = arch.equals("amd64") || arch.equals("x86_64") ? "x86_64"
                : arch.equals("aarch64") || arch.equals("arm64") ? (mac ? "arm64" : "aarch64") : null;
        return prefix == null || cpu == null ? null : prefix + cpu;
    }

    /** The checked jar in the folder: kept when its sum matches, else fetched again. */
    Path jar(String classifier, String sum) throws IOException, InterruptedException {
        String name = "libdatachannel-java-" + version + "-" + classifier + ".jar";
        Path folder = dir.resolve(version);
        Files.createDirectories(folder);
        Path jar = folder.resolve(name);
        if (Files.isRegularFile(jar) && sum.equals(sha256(jar))) return jar;
        Path part = Files.createTempFile(folder, name, ".part");
        try {
            MessageDigest md = sha256();
            try (InputStream in = new DigestInputStream(source.open(name), md); OutputStream out = Files.newOutputStream(part)) {
                byte[] buf = new byte[1 << 16];
                long total = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    total += n;
                    if (total > MAX_BYTES) throw new IOException(name + " is larger than " + (MAX_BYTES >> 20) + " MB");
                    out.write(buf, 0, n);
                }
            }
            String got = HexFormat.of().formatHex(md.digest());
            if (!got.equals(sum)) throw new IOException(name + " does not have the SHA-256 this build pinned (got " + got + "); it was deleted");
            Files.move(part, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return jar;
        } finally {
            Files.deleteIfExists(part);
        }
    }

    /** The library file out of the checked jar, next to it; written again only when it differs. */
    private Path extract(Path jar, String classifier) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(jar))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                String name = e.getName();
                if (e.isDirectory() || !name.startsWith("native/") || name.indexOf('/', 7) >= 0) continue;
                byte[] data = zip.readAllBytes();
                Path out = dir.resolve(version).resolve(classifier).resolve(name.substring(7));
                Files.createDirectories(out.getParent());
                if (Files.isRegularFile(out) && HexFormat.of().formatHex(sha256().digest(data)).equals(sha256(out))) return out;
                Path part = Files.createTempFile(out.getParent(), "lib", ".part");
                try {
                    Files.write(part, data);
                    Files.move(part, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } finally {
                    Files.deleteIfExists(part);
                }
                return out;
            }
        }
        throw new IOException(jar.getFileName() + " holds no native library");
    }

    static String sha256(Path file) throws IOException {
        MessageDigest md = sha256();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), md)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
