package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Hands out entry names that are unique within one zip and stay inside the folder it is extracted to.
 */
class ZipLayout {

    private static final String SEPARATOR = "/";
    private static final Pattern WINDOWS_DRIVE = Pattern.compile("^[A-Za-z]:");
    private static final Set<String> UNSAFE_SEGMENTS = Set.of("", "..");

    private final Set<String> usedPaths = new HashSet<>();

    /**
     * @param folder path returned for the parent folder, or empty for the top level
     */
    String place(String folder, String name) {
        String safeName = requireSafe(name);
        String path = folder.isEmpty() ? safeName : folder + SEPARATOR + safeName;
        String candidate = path;
        int index = 1;
        while (!usedPaths.add(candidate)) {
            candidate = path + "_" + index++;
        }
        return candidate;
    }

    /**
     * Only whole segments count, so "a..b" is fine. A backslash counts as a separator, because extracting tools on
     * Windows treat it as one. An absolute path has an empty first segment.
     */
    private static String requireSafe(String name) {
        String normalized = name.replace("\\", SEPARATOR);
        boolean unsafe = WINDOWS_DRIVE.matcher(normalized).find();
        for (String segment : normalized.split(SEPARATOR, -1)) {
            unsafe |= UNSAFE_SEGMENTS.contains(segment);
        }
        if (unsafe) {
            throw new InvalidStorageRequestException("This name cannot be used in a zip file: " + name);
        }
        return normalized;
    }
}
