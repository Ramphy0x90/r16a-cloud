package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailSize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StorageKeysTests {

    private static final UUID OWNER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID FILE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void fileKeyIsBuiltFromOwnerAndFileId() {
        assertEquals("users/11111111-1111-1111-1111-111111111111/22222222-2222-2222-2222-222222222222",
                StorageKeys.file(OWNER_ID, FILE_ID));
    }

    @Test
    void ownerPrefixCoversExactlyTheFilesOfOneOwner() {
        assertEquals("users/11111111-1111-1111-1111-111111111111/", StorageKeys.ownerPrefix(OWNER_ID));
    }

    @ParameterizedTest
    @CsvSource({
            "SMALL, JPG, small.jpg",
            "MEDIUM, PNG, medium.png",
            "LARGE, GIF, large.gif"
    })
    void thumbnailKeyIsBuiltFromFileIdSizeAndFormat(ThumbnailSize size, ThumbnailFormat format, String suffix) {
        assertEquals("thumbnails/22222222-2222-2222-2222-222222222222_" + suffix,
                StorageKeys.thumbnail(FILE_ID, size, format));
    }

    @Test
    void missingIdsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> StorageKeys.file(null, FILE_ID));
        assertThrows(IllegalArgumentException.class, () -> StorageKeys.file(OWNER_ID, null));
        assertThrows(IllegalArgumentException.class,
                () -> StorageKeys.thumbnail(null, ThumbnailSize.SMALL, ThumbnailFormat.JPG));
    }
}
