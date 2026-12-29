package com.r16a.r16a_cloud.file;

import java.util.Set;
import java.util.UUID;

/**
 * What a user asks to create, before any check against the database.
 *
 * @param parentId      null for the root folder
 * @param visibility    null for the default
 * @param sharedWithIds null for nobody
 */
public record NewFile(UUID ownerId, UUID parentId, String name, String description, Visibility visibility,
                      Set<UUID> sharedWithIds) {
}
