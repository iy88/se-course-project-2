package io.github.iy88.project2.maintenance.database;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.json.JsonMapper;

final class DemoAccountManifest implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final Path directory;
    private Path file;
    private boolean committed;

    DemoAccountManifest(Path output) {
        directory = output.toAbsolutePath().normalize();
        if (directory.getParent() == null) {
            throw new IllegalArgumentException("Use a dedicated output directory");
        }
    }

    void write(List<Credential> accounts) {
        try {
            boolean posix = Files.getFileStore(existingParent()).supportsFileAttributeView("posix");
            prepareDirectory(posix);
            createPrivateFile(posix);
            Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("accounts", accounts)) + System.lineSeparator(), StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not write the demo credential manifest", failure);
        }
    }

    private Path existingParent() {
        Path parent = directory.getParent();
        while (parent.getParent() != null && Files.notExists(parent)) {
            parent = parent.getParent();
        }
        return parent;
    }

    private void prepareDirectory(boolean posix) throws IOException {
        if (posix) {
            Files.createDirectories(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            var permissions = Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS);
            if (permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
                throw new IOException("The manifest directory must not be writable by other users");
            }
        } else {
            Files.createDirectories(directory);
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The manifest directory must be a real directory");
        }
    }

    private void createPrivateFile(boolean posix) throws IOException {
        if (posix) {
            file = Files.createTempFile(directory, "demo-accounts-", ".json",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            return;
        }

        // No secret is written until we have replaced the inherited ACL with owner-only access.
        file = Files.createTempFile(directory, "demo-accounts-", ".json");
        AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (view == null) {
            throw new IOException("The manifest filesystem does not support private file permissions");
        }
        view.setAcl(List.of(AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(view.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .build()));
    }

    String complete(int accountCount) {
        committed = true;
        return file == null ? "No new demo accounts; existing credentials unchanged"
                : "Demo accounts inserted: " + accountCount + "; credential manifest: " + file;
    }

    @Override
    public void close() throws IOException {
        if (!committed && file != null) {
            Files.deleteIfExists(file);
        }
    }

    record Credential(String email, String displayName, String role, String password) {}
}
