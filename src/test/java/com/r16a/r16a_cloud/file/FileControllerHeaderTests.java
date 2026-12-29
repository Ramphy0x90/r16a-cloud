package com.r16a.r16a_cloud.file;

import com.r16a.r16a_cloud.file.support.ChunkedUploadService;
import com.r16a.r16a_cloud.file.support.FileAccessPolicy;
import com.r16a.r16a_cloud.file.support.FileCursorService;
import com.r16a.r16a_cloud.file.support.ThumbnailService;
import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailPayload;
import com.r16a.r16a_cloud.security.OidcJwtAuthenticationConverter;
import com.r16a.r16a_cloud.security.SecurityConfig;
import com.r16a.r16a_cloud.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Goes through the real security filters, because they set response headers too.
 */
@WebMvcTest(FileController.class)
@Import(SecurityConfig.class)
class FileControllerHeaderTests {

    private static final byte[] CONTENT = {1, 2, 3};

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private FileService fileService;
    @MockitoBean
    private ThumbnailService thumbnailService;
    @MockitoBean
    private ChunkedUploadService chunkedUploadService;
    @MockitoBean
    private FileCursorService fileCursorService;
    @MockitoBean
    private FileAccessPolicy fileAccessPolicy;
    @MockitoBean
    private OidcJwtAuthenticationConverter oidcJwtAuthenticationConverter;

    private final User user = User.builder().id(UUID.randomUUID()).build();
    private final UUID fileId = UUID.randomUUID();
    private final CountDownLatch requestThreadDone = new CountDownLatch(1);

    @ParameterizedTest
    @ValueSource(strings = {"image/svg+xml", "image/jpeg"})
    void thumbnail(String contentType) throws Exception {
        when(thumbnailService.downloadThumbnail(any(), any()))
                .thenReturn(new ThumbnailPayload(contentType, CONTENT, 1000, "\"tag\""));

        expectLockedDown(mockMvc.perform(asUser(get("/api/fs/{id}/thumbnail", fileId))), contentType)
                .andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"image/svg+xml", "text/html", "application/xhtml+xml", "text/xml", "application/pdf",
            "application/octet-stream"})
    void download(String contentType) throws Exception {
        when(fileService.downloadSingle(fileId, user.getId())).thenReturn(payload(contentType));

        expectLockedDown(stream(asUser(get("/api/fs/{id}/download", fileId))), contentType)
                .andExpect(status().isOk());
    }

    @Test
    void rangeDownload() throws Exception {
        when(fileService.downloadSingle(fileId, user.getId())).thenReturn(payload("image/svg+xml"));

        expectLockedDown(stream(asUser(get("/api/fs/{id}/download", fileId)).header(HttpHeaders.RANGE, "bytes=0-2")),
                "image/svg+xml").andExpect(status().isPartialContent());
    }

    @Test
    void downloadWithTokenInsteadOfLogin() throws Exception {
        when(fileService.downloadByToken("token")).thenReturn(payload("image/svg+xml"));

        expectLockedDown(stream(get("/api/fs/download/token").param("token", "token")), "image/svg+xml")
                .andExpect(status().isOk());
    }

    @Test
    void multiDownload() throws Exception {
        when(fileService.downloadMultiple(List.of(fileId), user.getId())).thenReturn(DownloadPayload.zip("a.zip", this::writeBody));

        expectLockedDown(stream(asUser(post("/api/fs/download")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[\"" + fileId + "\"]}")), "application/zip").andExpect(status().isOk());
    }

    private static ResultActions expectLockedDown(ResultActions response, String contentType) throws Exception {
        return response
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, contentType))
                .andExpect(header().stringValues("X-Content-Type-Options", "nosniff"))
                .andExpect(header().stringValues("Content-Security-Policy", "sandbox; default-src 'none'"));
    }

    private ResultActions stream(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult started = mockMvc.perform(request).andReturn();
        requestThreadDone.countDown();
        return mockMvc.perform(asyncDispatch(started));
    }

    private MockHttpServletRequestBuilder asUser(MockHttpServletRequestBuilder request) {
        return request.with(authentication(new UsernamePasswordAuthenticationToken(user, null, List.of())));
    }

    private DownloadPayload payload(String contentType) {
        return new DownloadPayload("file", contentType, this::writeBody, CONTENT.length,
                (start, end) -> this::writeBody);
    }

    /**
     * Waits for the request thread: the security filters may still be adding headers there, and the mock response
     * is not safe for use by two threads.
     */
    private void writeBody(OutputStream out) throws IOException {
        try {
            assertTrue(requestThreadDone.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        out.write(CONTENT);
    }
}
