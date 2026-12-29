package com.r16a.r16a_cloud.photo;

import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.file.support.MediaDateExtractor;
import com.r16a.r16a_cloud.file.support.TemporaryFile;
import com.r16a.r16a_cloud.file.support.TemporaryFiles;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Looks up the date taken of images that were uploaded before it was recorded. Runs at startup, only when enabled:
 * it downloads every image without a date, one at a time, including those that turned out to have none before.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty("app.photo.taken-at-backfill-enabled")
public class MediaMetadataBackfillService {

    private final FileRepository fileRepository;
    private final MediaDateExtractor mediaDateExtractor;
    private final TemporaryFiles temporaryFiles;

    @EventListener(ApplicationReadyEvent.class)
    public void scheduleBackfill() {
        Thread.ofVirtual().name("takenAt-backfill").start(this::backfillTakenAt);
    }

    void backfillTakenAt() {
        List<UUID> ids = fileRepository.findAllImageIdsMissingTakenAt();
        if (ids.isEmpty()) return;

        log.info("Backfilling takenAt for {} image(s) missing EXIF date...", ids.size());
        int updated = 0;

        for (UUID id : ids) {
            try {
                if (fileRepository.findById(id).map(this::updateTakenAt).orElse(false)) {
                    updated++;
                }
            } catch (Exception ex) {
                log.debug("Could not backfill takenAt for file {}: {}", id, ex.getMessage());
            }
        }

        log.info("takenAt backfill complete — updated {}/{} files.", updated, ids.size());
    }

    private boolean updateTakenAt(File file) {
        Instant takenAt;
        try (TemporaryFile content = temporaryFiles.download(file)) {
            takenAt = mediaDateExtractor.extractOldestDate(content.path());
        }
        if (takenAt == null) {
            return false;
        }
        fileRepository.updateTakenAt(file.getId(), takenAt);
        return true;
    }
}
