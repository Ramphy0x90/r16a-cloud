package com.r16a.r16a_cloud.file.support;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/**
 * A directory only this user can access, safe to use at a fixed name inside a shared temp directory.
 */
final class PrivateDirectory {

    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rwx------");

    private PrivateDirectory() {
    }

    /**
     * Creates the directory, or takes over an existing one.
     *
     * @throws IOException if the path is a link or not a directory, or if it belongs to another user
     */
    static void ensure(Path directory) throws IOException {
        Files.createDirectories(directory.getParent());
        boolean posix = Files.getFileAttributeView(directory.getParent(), PosixFileAttributeView.class) != null;
        try {
            if (posix) {
                Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
            } else {
                Files.createDirectory(directory);
            }
        } catch (FileAlreadyExistsException ex) {
            requireOwnDirectory(directory, posix);
        }
    }

    private static void requireOwnDirectory(Path directory, boolean posix) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new NotDirectoryException(directory.toString());
        }
        if (posix) {
            // Also proves ownership: the system refuses this for a directory of another user.
            Files.setPosixFilePermissions(directory, OWNER_ONLY);
        }
    }
}
