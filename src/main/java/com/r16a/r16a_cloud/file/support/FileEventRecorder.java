package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileEvent;
import com.r16a.r16a_cloud.file.FileEventRepository;
import com.r16a.r16a_cloud.file.FileEventType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Writes the changelog that clients use for delta sync.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileEventRecorder {

    private final FileEventRepository fileEventRepository;

    public void record(File file, FileEventType type) {
        try {
            FileEvent event = FileEvent.builder()
                    .ownerId(file.getOwner().getId())
                    .parentId(file.getParent() != null ? file.getParent().getId() : null)
                    .fileId(file.getId())
                    .fileName(file.getName())
                    .eventType(type)
                    .occurredAt(Instant.now())
                    .build();
            fileEventRepository.save(event);
        } catch (Exception ex) {
            log.warn("Failed to record file event for {} ({}): {}", file.getId(), type, ex.getMessage());
        }
    }
}
