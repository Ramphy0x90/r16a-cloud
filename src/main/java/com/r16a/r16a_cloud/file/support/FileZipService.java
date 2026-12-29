package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
@RequiredArgsConstructor
public class FileZipService {

    private static final String TOP_LEVEL = "";
    private static final String FOLDER_SUFFIX = "/";

    private final FileRepository fileRepository;
    private final FileStorage fileStorage;

    /**
     * The content of the zip is settled now, so that bad names can still give an error response. The objects are
     * read one after the other while the zip is streamed.
     */
    public StreamingResponseBody zipFiles(List<File> files) {
        List<ZipItem> items = collectItems(files);
        return outputStream -> {
            try (ZipOutputStream zipOut = new ZipOutputStream(outputStream)) {
                for (ZipItem item : items) {
                    writeItem(zipOut, item);
                }
            } catch (IOException ex) {
                throw new StorageException("Failed to build zip for download.", ex);
            }
        };
    }

    private List<ZipItem> collectItems(List<File> files) {
        ZipLayout layout = new ZipLayout();
        List<ZipItem> items = new ArrayList<>();
        for (File file : files) {
            String path = layout.place(TOP_LEVEL, file.getName());
            if (file.isDirectory()) {
                // A selected folder has no entry of its own, only its content has.
                collectChildren(file, path, layout, items);
            } else {
                items.add(fileItem(file, path));
            }
        }
        return items;
    }

    private void collectChildren(File folder, String folderPath, ZipLayout layout, List<ZipItem> items) {
        for (File child : fileRepository.findByParentId(folder.getId())) {
            String path = layout.place(folderPath, child.getName());
            if (child.isDirectory()) {
                items.add(new ZipItem(path + FOLDER_SUFFIX, null));
                collectChildren(child, path, layout, items);
            } else {
                items.add(fileItem(child, path));
            }
        }
    }

    private static ZipItem fileItem(File file, String path) {
        return new ZipItem(path, StorageKeys.file(file.getOwner().getId(), file.getId()));
    }

    private void writeItem(ZipOutputStream zipOut, ZipItem item) throws IOException {
        zipOut.putNextEntry(new ZipEntry(item.entryName()));
        if (!item.isFolder()) {
            try (InputStream content = fileStorage.open(item.storageKey())) {
                content.transferTo(zipOut);
            }
        }
        zipOut.closeEntry();
    }
}
