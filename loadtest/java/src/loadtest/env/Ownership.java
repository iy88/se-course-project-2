package loadtest.env;

import static loadtest.env.RunConfiguration.require;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

final class Ownership {
    private final Path run;
    private final Properties data;

    private Ownership(Path run, Properties data) {
        this.run = run;
        this.data = data;
    }

    static Ownership start(Path run, String id, Properties runtime) throws IOException {
        Path environment = run.resolve(RunConfiguration.RUNTIME_FILE);
        Path manifest = run.resolve(RunConfiguration.MANIFEST_FILE);
        require(Files.notExists(environment, LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(manifest, LinkOption.NOFOLLOW_LINKS),
                "Run already has an environment or ownership manifest");
        write(environment, runtime);
        Properties metadata = new Properties();
        metadata.setProperty("run.id", id);
        metadata.setProperty("run.path", run.toString());
        metadata.setProperty("runtime.sha256", digest(environment));
        var ownership = new Ownership(run, metadata);
        ownership.state("initializing");
        return ownership;
    }

    static Ownership open(Path run, String id) throws IOException {
        Properties data = RunConfiguration.read(run.resolve(RunConfiguration.MANIFEST_FILE), true);
        require(id.equals(data.getProperty("run.id")) && run.toString().equals(data.getProperty("run.path")),
                "Ownership manifest is for a different run directory");
        return new Ownership(run, data);
    }

    Properties runtime() throws IOException {
        Path path = run.resolve(RunConfiguration.RUNTIME_FILE);
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                && Files.getPosixFilePermissions(path).equals(RunConfiguration.PRIVATE_FILE),
                "Runtime environment must be a private regular file");
        require(digest(path).equals(data.getProperty("runtime.sha256")), "Runtime environment changed since initialization");
        return RunConfiguration.read(path, true);
    }

    String state() {
        return data.getProperty("run.state");
    }

    void state(String value) throws IOException {
        data.setProperty("run.state", value);
        save();
    }

    void record(String component, String identity) throws IOException {
        data.setProperty(component + ".identity", identity);
        save();
    }

    String identity(String component) {
        return data.getProperty(component + ".identity");
    }

    void completed(String component) throws IOException {
        data.setProperty(component + ".cleaned", "true");
        save();
    }

    boolean needsCleanup(String component) {
        return identity(component) != null && !"true".equals(data.getProperty(component + ".cleaned"));
    }

    private void save() throws IOException {
        write(run.resolve(RunConfiguration.MANIFEST_FILE), data);
    }

    private static void write(Path file, Properties values) throws IOException {
        var tmp = Files.createTempFile(file.getParent(), ".loadtest-", ".tmp",
                PosixFilePermissions.asFileAttribute(RunConfiguration.PRIVATE_FILE));
        try {
            try (var writer = Files.newBufferedWriter(tmp)) {
                values.store(writer, null);
            }
            try (var channel = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String digest(Path file) throws IOException {
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[4096];
            for (int read; (read = stream.read(buffer)) != -1;) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
