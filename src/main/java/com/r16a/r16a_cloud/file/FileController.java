package com.r16a.r16a_cloud.file;

import com.r16a.r16a_cloud.file.dto.*;
import com.r16a.r16a_cloud.file.support.ChunkedUploadService;
import com.r16a.r16a_cloud.file.support.FileAccessPolicy;
import com.r16a.r16a_cloud.file.support.FileCursorService;
import com.r16a.r16a_cloud.file.support.ThumbnailService;
import com.r16a.r16a_cloud.user.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/fs")
@RequiredArgsConstructor
public class FileController {

    private static final String CONTENT_TYPE_OPTIONS_HEADER = "X-Content-Type-Options";
    private static final String CONTENT_SECURITY_POLICY_HEADER = "Content-Security-Policy";
    private static final String NO_SNIFFING = "nosniff";
    private static final String NO_ACTIVE_CONTENT = "sandbox; default-src 'none'";

    private final FileService fileService;
    private final ThumbnailService thumbnailService;
    private final ChunkedUploadService chunkedUploadService;
    private final FileCursorService fileCursorService;
    private final FileAccessPolicy fileAccessPolicy;

    @PostMapping
    public ResponseEntity<FileResponse> createFile(
            @Valid @RequestBody CreateFileRequest request,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(fileService.createFile(request, user.getId()));
    }

    @PostMapping("/upload/init")
    public ResponseEntity<ChunkUploadInitResponse> initChunkedUpload(
            @Valid @RequestBody ChunkUploadInitRequest request,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                chunkedUploadService.initChunkedUpload(request, user.getId())
        );
    }

    @PutMapping(value = "/upload/{uploadId}/part", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<Void> uploadChunk(
            @PathVariable UUID uploadId,
            @AuthenticationPrincipal User user,
            InputStream body
    ) {
        chunkedUploadService.uploadChunk(uploadId, user.getId(), body);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/upload/{uploadId}/status")
    public ResponseEntity<ChunkUploadStatusResponse> getChunkedUploadStatus(
            @PathVariable UUID uploadId,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.ok(chunkedUploadService.getChunkedUploadStatus(uploadId, user.getId()));
    }

    @PostMapping("/upload/{uploadId}/complete")
    public ResponseEntity<FileResponse> completeChunkedUpload(
            @PathVariable UUID uploadId,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                chunkedUploadService.completeChunkedUpload(uploadId, user.getId())
        );
    }

    @DeleteMapping("/upload/{uploadId}")
    public ResponseEntity<Void> cancelChunkedUpload(
            @PathVariable UUID uploadId,
            @AuthenticationPrincipal User user
    ) {
        chunkedUploadService.cancelChunkedUpload(uploadId, user.getId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/upload")
    public ResponseEntity<FileResponse> uploadFile(
            @RequestParam UUID ownerId,
            @RequestParam(required = false) UUID parentId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String description,
            @RequestParam(required = false) Visibility visibility,
            @RequestParam(required = false) Set<UUID> sharedWithIds,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                fileService.uploadFile(ownerId, parentId, file, description, visibility, sharedWithIds, user.getId())
        );
    }

    @GetMapping("/{id}")
    public ResponseEntity<FileResponse> getFile(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(fileService.getFileById(id, user.getId()));
    }

    @GetMapping
    public ResponseEntity<CursorPageResponse<FileResponse>> getFiles(
            @RequestParam UUID ownerId,
            @RequestParam(required = false) UUID parentId,
            @RequestParam(defaultValue = "name") String sort,
            @RequestParam(defaultValue = "asc") String dir,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor,
            @AuthenticationPrincipal User user,
            WebRequest webRequest
    ) {
        // Before the ETag check: a 304 must not confirm another user's folder state.
        FileAccessPolicy.requireSelf(ownerId, user.getId());
        String eTag = fileService.getFolderETag(ownerId, parentId);
        if (webRequest.checkNotModified(eTag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).build();
        }

        int clampedLimit = Math.max(1, Math.min(200, limit));
        CursorPageResponse<FileResponse> page = fileCursorService.getFilesCursorPage(ownerId, parentId, sort, dir, cursor, clampedLimit);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .eTag(eTag)
                .body(page);
    }

    @GetMapping("/shared-with-me")
    public ResponseEntity<Page<FileResponse>> getFilesSharedWithMe(
            @AuthenticationPrincipal User user,
            Pageable pageable
    ) {
        return ResponseEntity.ok(fileService.getFilesSharedWithUser(user.getId(), pageable));
    }

    @GetMapping("/dashboard")
    public ResponseEntity<DashboardResponse> getDashboard(
            @RequestParam UUID ownerId,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.ok(fileService.getDashboard(ownerId, user.getId()));
    }

    @PutMapping("/{id}")
    public ResponseEntity<FileResponse> updateFile(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateFileRequest request,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.ok(fileService.updateFile(id, request, user.getId()));
    }

    @PatchMapping("/{id}/sharing")
    public ResponseEntity<FileResponse> updateFileSharing(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateFileSharingRequest request,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.ok(fileService.updateFileSharing(id, request, user.getId()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteFile(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        fileService.deleteFile(id, user.getId());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> downloadFile(
            @PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            @AuthenticationPrincipal User user
    ) {
        return buildResponse(fileService.downloadSingle(id, user.getId()), rangeHeader);
    }

    @GetMapping("/{id}/thumbnail")
    public ResponseEntity<byte[]> downloadThumbnail(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "small") String size,
            @AuthenticationPrincipal User user,
            WebRequest webRequest
    ) {
        // Checked here, not in ThumbnailService: its result is cached per file, not per user.
        fileAccessPolicy.requireReadable(id, user.getId());
        ThumbnailService.ThumbnailSize thumbnailSize = ThumbnailService.ThumbnailSize.fromQueryValue(size);
        ThumbnailService.ThumbnailPayload payload = thumbnailService.downloadThumbnail(id, thumbnailSize);

        if (webRequest.checkNotModified(payload.eTag(), payload.lastModifiedEpochMs())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).build();
        }

        return storedContent(HttpStatus.OK, payload.contentType())
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
                .eTag(payload.eTag())
                .lastModified(payload.lastModifiedEpochMs())
                .body(payload.content());
    }

    @PostMapping("/download")
    public ResponseEntity<StreamingResponseBody> downloadFiles(
            @Valid @RequestBody DownloadFilesRequest request,
            @AuthenticationPrincipal User user
    ) {
        DownloadPayload payload = fileService.downloadMultiple(request.ids(), user.getId());
        return buildDownloadResponse(payload);
    }

    /**
     * Issues a short-lived (5 min) signed download token for a single file.
     */
    @GetMapping("/{id}/download-token")
    public ResponseEntity<Map<String, String>> getDownloadToken(
            @PathVariable UUID id,
            @AuthenticationPrincipal User user
    ) {
        String token = fileService.generateDownloadToken(id, user.getId());
        return ResponseEntity.ok(Map.of("token", token));
    }

    /**
     * Token-authenticated download — no bearer token required (used for direct browser links).
     */
    @GetMapping("/download/token")
    public ResponseEntity<StreamingResponseBody> downloadByToken(
            @RequestParam String token,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader
    ) {
        return buildResponse(fileService.downloadByToken(token), rangeHeader);
    }

    /**
     * Returns file events since the given epoch-ms cursor for delta sync.
     */
    @GetMapping("/events")
    public ResponseEntity<FileEventsResponse> getEvents(
            @RequestParam UUID ownerId,
            @RequestParam(defaultValue = "0") long since,
            @RequestParam(defaultValue = "100") int limit,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.ok(fileService.getEventsSince(ownerId, since, limit, user.getId()));
    }

    /**
     * Start of every response with user content. Scripts in it must never run on our origin. This is not limited to
     * the types known to run scripts, because such a list would never be complete.
     */
    private static ResponseEntity.BodyBuilder storedContent(HttpStatus status, String contentType) {
        return ResponseEntity.status(status)
                .contentType(MediaType.parseMediaType(contentType))
                .header(CONTENT_TYPE_OPTIONS_HEADER, NO_SNIFFING)
                .header(CONTENT_SECURITY_POLICY_HEADER, NO_ACTIVE_CONTENT);
    }

    private ResponseEntity<StreamingResponseBody> buildResponse(DownloadPayload payload, String rangeHeader) {
        return rangeHeader != null && payload.supportsRanges()
                ? buildRangeResponse(payload, rangeHeader)
                : buildDownloadResponse(payload);
    }

    private static String contentDisposition(DownloadPayload payload) {
        return ContentDisposition.attachment()
                .filename(payload.fileName(), StandardCharsets.UTF_8)
                .build()
                .toString();
    }

    private ResponseEntity<StreamingResponseBody> buildDownloadResponse(DownloadPayload payload) {
        ResponseEntity.BodyBuilder builder = storedContent(HttpStatus.OK, payload.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(payload))
                .header(HttpHeaders.ACCEPT_RANGES, payload.supportsRanges() ? "bytes" : "none");

        if (payload.contentLength() >= 0) {
            builder = builder.contentLength(payload.contentLength());
        }

        return builder.body(payload.body());
    }

    private ResponseEntity<StreamingResponseBody> buildRangeResponse(DownloadPayload payload, String rangeHeader) {
        long total = payload.contentLength();

        if (!rangeHeader.startsWith("bytes=")) {
            return buildDownloadResponse(payload);
        }

        String[] parts = rangeHeader.substring(6).split("-", 2);
        long start, end;
        try {
            if (parts[0].isEmpty()) {
                long suffix = Long.parseLong(parts[1]);
                start = Math.max(0, total - suffix);
                end = total - 1;
            } else if (parts.length < 2 || parts[1].isEmpty()) {
                start = Long.parseLong(parts[0]);
                end = total - 1;
            } else {
                start = Long.parseLong(parts[0]);
                end = Long.parseLong(parts[1]);
            }
        } catch (NumberFormatException ex) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + total)
                    .build();
        }

        if (start < 0 || end >= total || start > end) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + total)
                    .build();
        }

        return storedContent(HttpStatus.PARTIAL_CONTENT, payload.contentType())
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + total)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition(payload))
                .contentLength(end - start + 1)
                .body(payload.rangeBody().create(start, end));
    }
}
