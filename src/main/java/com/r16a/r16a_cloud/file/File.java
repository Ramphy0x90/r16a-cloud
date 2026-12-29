package com.r16a.r16a_cloud.file;

import com.r16a.r16a_cloud.user.User;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(
    name = "files",
    indexes = {
        // Covers directory listing sorted by name (most common query)
        @Index(name = "idx_files_listing_name", columnList = "owner_id, parent_id, isDirectory DESC, name"),
        // Covers directory listing sorted by last modified
        @Index(name = "idx_files_listing_modified", columnList = "owner_id, parent_id, isDirectory DESC, updatedAt DESC, id")
    }
)
public class File implements Persistable<UUID> {

    /** Assigned by the application, so the storage key is known before the row is saved. */
    @Id
    private UUID id;

    @Column(nullable = false)
    private String name;

    private String description;

    @Column(nullable = false)
    private String fsPath;

    @Column(nullable = false)
    @Builder.Default
    private boolean isDirectory = false;

    @Column(nullable = false)
    @Builder.Default
    private long sizeBytes = 0L;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private Visibility visibility = Visibility.PRIVATE;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_id")
    private File parent;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_id", nullable = false)
    private User owner;

    @ManyToMany
    @JoinTable(
            name = "file_shares",
            joinColumns = @JoinColumn(name = "file_id"),
            inverseJoinColumns = @JoinColumn(name = "user_id")
    )
    @Builder.Default
    private Set<User> sharedWith = new HashSet<>();

    @Column(length = 100)
    private String blurHash;

    /** EXIF DateTimeOriginal when available; null means fall back to createdAt for display. */
    private Instant takenAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    /** The id says nothing about being saved, as it is assigned up front. */
    @Override
    public boolean isNew() {
        return createdAt == null;
    }

    @PrePersist
    protected void onCreate() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        createdAt = Instant.now();
        updatedAt = Instant.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }
}
