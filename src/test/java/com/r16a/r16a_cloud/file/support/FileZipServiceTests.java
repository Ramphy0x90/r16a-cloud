package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.storage.LocalFileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FileZipServiceTests {

    @Mock
    private FileRepository fileRepository;

    @TempDir
    private Path storageRoot;

    private final User owner = User.builder().id(UUID.randomUUID()).build();
    private LocalFileStorage storage;
    private FileZipService service;

    @BeforeEach
    void setUp() {
        storage = new LocalFileStorage(storageRoot);
        service = new FileZipService(fileRepository, storage);
    }

    @Test
    void nestedFoldersKeepTheirStructure() throws IOException {
        File docs = folder("docs",
                file("a.txt", "A"),
                folder("sub", file("b.txt", "B"), folder("empty")));

        assertEquals(Map.of("docs/a.txt", "A", "docs/sub/", "", "docs/sub/b.txt", "B", "docs/sub/empty/", ""),
                unzip(service.zipFiles(List.of(docs))));
    }

    @Test
    void filesAndFoldersWithTheSameNameStayApart() throws IOException {
        List<File> selection = List.of(file("same", "1"), file("same", "2"), folder("same", file("x", "3")));

        assertEquals(Map.of("same", "1", "same_1", "2", "same_2/x", "3"), unzip(service.zipFiles(selection)));
    }

    @Test
    void duplicateNamesInsideAFolderStayApart() throws IOException {
        File folder = folder("docs", file("a", "1"), file("a", "2"), file("a_1", "3"));

        assertEquals(Map.of("docs/a", "1", "docs/a_1", "2", "docs/a_1_1", "3"),
                unzip(service.zipFiles(List.of(folder))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", "../evil", "a/../../evil", "a/..", "..\\evil", "/etc/passwd", "\\server", "C:\\evil",
            "c:/evil", "C:", "C:evil", "a//b", "a/", ""})
    void namesThatCouldLeaveTheTargetFolderAreRejectedBeforeStreaming(String name) {
        File unsafe = file(name, "x");
        assertThrows(InvalidStorageRequestException.class, () -> service.zipFiles(List.of(unsafe)));

        File folder = folder("docs", unsafe);
        assertThrows(InvalidStorageRequestException.class, () -> service.zipFiles(List.of(folder)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Wow..mp4", "a..b.jpg", "...", "..hidden", "trailing..", "a../b", ".", "Part 1: intro.mp4"})
    void namesThatMerelyContainDotsOrColonsAreKept(String name) throws IOException {
        File file = file(name, "x");
        assertEquals(Map.of(name, "x"), unzip(service.zipFiles(List.of(file))));

        File folder = folder(name, file);
        assertEquals(Map.of(name + "/" + name, "x"), unzip(service.zipFiles(List.of(folder))));
    }

    @Test
    void missingObjectFailsTheDownloadInsteadOfLeavingTheFileOut() {
        File file = file("a.txt", "A");
        storage.delete(StorageKeys.file(owner.getId(), file.getId()));
        StreamingResponseBody zip = service.zipFiles(List.of(file));

        assertThrows(ResourceNotFoundException.class, () -> zip.writeTo(new ByteArrayOutputStream()));
    }

    private File folder(String name, File... children) {
        File folder = File.builder().id(UUID.randomUUID()).name(name).isDirectory(true).owner(owner).build();
        when(fileRepository.findByParentId(folder.getId())).thenReturn(List.of(children));
        return folder;
    }

    private File file(String name, String content) {
        File file = File.builder().id(UUID.randomUUID()).name(name).owner(owner).build();
        storage.put(StorageKeys.file(owner.getId(), file.getId()),
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), content.length(), "text/plain");
        return file;
    }

    private static Map<String, String> unzip(StreamingResponseBody zip) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        zip.writeTo(out);
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                entries.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }
}
