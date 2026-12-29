package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.ResourceAlreadyExistsException;
import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

/**
 * Single place that decides where a file may be placed and what it may be called.
 */
@Component
public class FileLocationPolicy {

    private static final String OWNER_FOLDER_PREFIX = "user_";
    private static final Set<String> RELATIVE_NAMES = Set.of(".", "..");

    private final FileRepository fileRepository;
    private final String uploadRootPath;

    public FileLocationPolicy(FileRepository fileRepository, @Value("${app.upload.path}") String uploadRootPath) {
        this.fileRepository = fileRepository;
        this.uploadRootPath = uploadRootPath;
    }

    /**
     * Reduces the name sent with an upload to a single path segment.
     */
    public static String requireUploadName(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            throw invalidUploadName();
        }

        Path lastSegment = Path.of(originalName).getFileName();
        String fileName = lastSegment != null ? lastSegment.toString().trim() : "";
        if (fileName.isBlank() || RELATIVE_NAMES.contains(fileName)) {
            throw invalidUploadName();
        }

        return fileName;
    }

    /**
     * Returns the folder to place a file in, or null for the root folder.
     */
    public File requireParent(UUID parentId, UUID ownerId) {
        if (parentId == null) {
            return null;
        }

        File parent = fileRepository.findById(parentId)
                .filter(folder -> ownerId.equals(folder.getOwner().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("File", "id", parentId));

        if (!parent.isDirectory()) {
            throw new InvalidStorageRequestException("Parent must be a directory.");
        }

        return parent;
    }

    public void requireNameAvailable(String name, File parent, UUID ownerId) {
        boolean exists = parent != null
                ? fileRepository.existsByNameAndParentIdAndOwnerId(name, parent.getId(), ownerId)
                : fileRepository.existsByNameAndParentIsNullAndOwnerId(name, ownerId);

        if (exists) {
            throw new ResourceAlreadyExistsException("File", "name", name);
        }
    }

    /**
     * Same check for a file that already exists, which does not conflict with itself.
     */
    public void requireNameAvailableFor(UUID fileId, String name, File parent, UUID ownerId) {
        boolean exists = parent != null
                ? fileRepository.existsByNameAndParentIdAndOwnerIdAndIdNot(name, parent.getId(), ownerId, fileId)
                : fileRepository.existsByNameAndParentIsNullAndOwnerIdAndIdNot(name, ownerId, fileId);

        if (exists) {
            throw new ResourceAlreadyExistsException("File", "name", name);
        }
    }

    /**
     * Builds the path shown to users and kept in the database. Nothing is stored there.
     */
    public String resolveLogicalPath(UUID ownerId, File parent, String name) {
        Path folder = parent != null
                ? Path.of(parent.getFsPath())
                : Path.of(uploadRootPath).resolve(OWNER_FOLDER_PREFIX + ownerId).normalize();
        Path target = folder.resolve(name).normalize();

        if (!target.startsWith(folder) || target.equals(folder)) {
            throw new InvalidStorageRequestException("The name is not valid.");
        }

        return target.toString();
    }

    private static InvalidStorageRequestException invalidUploadName() {
        return new InvalidStorageRequestException("Uploaded file name is invalid.");
    }
}
