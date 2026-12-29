package com.r16a.r16a_cloud.file.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PrivateDirectoryTests {

    @TempDir
    private Path tempDir;

    @BeforeEach
    void requirePosix() {
        assumeTrue(tempDir.getFileSystem().supportedFileAttributeViews().contains("posix"));
    }

    @Test
    void createsADirectoryOnlyTheOwnerCanAccess() throws IOException {
        Path directory = tempDir.resolve("parent/private");

        PrivateDirectory.ensure(directory);

        assertEquals("rwx------", permissions(directory));
    }

    @Test
    void tightensAnExistingDirectoryAndKeepsItsContent() throws IOException {
        Path directory = Files.createDirectory(tempDir.resolve("private"));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxrwxrwx"));
        Path content = Files.createFile(directory.resolve("content"));

        PrivateDirectory.ensure(directory);

        assertEquals("rwx------", permissions(directory));
        assertTrue(Files.exists(content));
    }

    @Test
    void refusesALink() throws IOException {
        Path target = Files.createDirectory(tempDir.resolve("target"));
        Path link = Files.createSymbolicLink(tempDir.resolve("private"), target);

        assertThrows(NotDirectoryException.class, () -> PrivateDirectory.ensure(link));
    }

    private static String permissions(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    }
}
