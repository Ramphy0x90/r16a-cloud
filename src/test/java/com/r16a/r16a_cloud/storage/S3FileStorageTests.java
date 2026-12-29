package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.StorageException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks the requests that go over the wire against a stub server. S3FileStorageIT covers a real Garage.
 */
class S3FileStorageTests {

    private static final String KEY = "users/owner/file";
    private static final String CONTENT_TYPE = "text/plain";
    private static final String UPLOAD_ID = "upload-1";
    private static final int MIB = 1024 * 1024;

    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private Responder responder = request -> new StubResponse(200, "");
    private HttpServer server;
    private S3Client client;
    private S3FileStorage storage;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
        client = S3ClientFactory.create(new S3StorageProperties(
                "http://127.0.0.1:" + server.getAddress().getPort(), "garage", "bucket", "access", "secret", false));
        storage = new S3FileStorage(client, "bucket");
    }

    @AfterEach
    void tearDown() {
        client.close();
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void smallPutUsesOnePathStyleRequestThatGarageUnderstands() {
        storage.put(KEY, unrewindable(new byte[1000]), 1000, CONTENT_TYPE);

        assertThat(requests).hasSize(1);
        RecordedRequest put = requests.getFirst();
        assertThat(put.line()).isEqualTo("PUT /bucket/" + KEY);
        assertThat(put.headers()).containsEntry("content-type", CONTENT_TYPE);
        assertThat(put.headers().get("authorization")).contains("/garage/s3/aws4_request");
        assertGarageCompatible(put);
    }

    @Test
    void putAboveTheThresholdUsesMultipart() {
        responder = this::multipartResponse;
        int length = 65 * MIB;

        storage.put(KEY, unrewindable(new byte[length]), length, CONTENT_TYPE);

        assertThat(requests).extracting(RecordedRequest::method)
                .containsExactly("POST", "PUT", "PUT", "PUT", "PUT", "PUT", "POST");
        assertThat(requests.getLast().body()).contains("<PartNumber>5</PartNumber>");
        requests.forEach(S3FileStorageTests::assertGarageCompatible);
    }

    @Test
    void failedMultipartUploadIsAborted() {
        responder = this::multipartResponse;

        assertThatThrownBy(() -> storage.put(KEY, unrewindable(new byte[MIB]), 65L * MIB, CONTENT_TYPE))
                .isInstanceOf(StorageException.class);

        assertThat(requests).extracting(RecordedRequest::method).containsExactly("POST", "DELETE");
        assertThat(requests.getLast().line()).contains("uploadId=" + UPLOAD_ID);
    }

    @Test
    void failedPutOfAnUnrewindableStreamIsAStorageException() {
        responder = request -> new StubResponse(500, error("InternalError"));

        assertThatThrownBy(() -> storage.put(KEY, unrewindable(new byte[1000]), 1000, CONTENT_TYPE))
                .isInstanceOf(StorageException.class);
    }

    @Test
    void partSizeGrowsToStayWithinTheS3PartLimit() {
        assertThat(S3MultipartUploader.partSize(65L * MIB)).isEqualTo(16 * MIB);
        long oneTebibyte = 1024L * 1024 * MIB;
        assertThat(Math.ceilDiv(oneTebibyte, S3MultipartUploader.partSize(oneTebibyte))).isLessThanOrEqualTo(10_000);
    }

    @Test
    void openRangeSendsTheRangeHeader() throws IOException {
        responder = request -> new StubResponse(206, "234");

        try (InputStream content = storage.openRange(KEY, 2, 4)) {
            assertThat(content.readAllBytes()).asString(StandardCharsets.UTF_8).isEqualTo("234");
        }

        assertThat(requests.getFirst().headers()).containsEntry("range", "bytes=2-4");
    }

    @Test
    void missingObjectIsNotFound() {
        responder = request -> new StubResponse(404, error("NoSuchKey"));

        assertThatThrownBy(() -> storage.open(KEY)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(storage.stat(KEY)).isEmpty();
    }

    @Test
    void missingBucketIsAStorageException() {
        responder = request -> new StubResponse(404, error("NoSuchBucket"));

        assertThatThrownBy(() -> storage.open(KEY)).isInstanceOf(StorageException.class);
    }

    @Test
    void deleteAllSendsChunksAndIgnoresMissingKeys() {
        responder = request -> new StubResponse(200, deleteResult("NoSuchKey"));

        storage.deleteAll(IntStream.range(0, 1200).mapToObj(i -> "key-" + i).toList());

        assertThat(requests).extracting(request -> request.body().split("<Key>", -1).length - 1)
                .containsExactly(1000, 200);
        requests.forEach(S3FileStorageTests::assertGarageCompatible);
    }

    @Test
    void deletePrefixDeletesEveryListedPage() {
        responder = request -> switch (request.method()) {
            case "GET" -> new StubResponse(200, request.line().contains("continuation-token=next")
                    ? listing("users/1/b", "<IsTruncated>false</IsTruncated>")
                    : listing("users/1/a", "<IsTruncated>true</IsTruncated>"
                            + "<NextContinuationToken>next</NextContinuationToken>"));
            default -> new StubResponse(200, "<DeleteResult/>");
        };

        storage.deletePrefix("users/1/");

        assertThat(requests).filteredOn(request -> request.method().equals("GET")).hasSize(2)
                .allSatisfy(request -> assertThat(request.line()).contains("prefix=users%2F1%2F"));
        assertThat(requests).filteredOn(request -> request.method().equals("POST"))
                .extracting(RecordedRequest::body)
                .satisfiesExactly(
                        first -> assertThat(first).contains("<Key>users/1/a</Key>"),
                        second -> assertThat(second).contains("<Key>users/1/b</Key>"));
    }

    @Test
    void deletePrefixRefusesToDeleteTheWholeBucket() {
        assertThatThrownBy(() -> storage.deletePrefix("")).isInstanceOf(IllegalArgumentException.class);

        assertThat(requests).isEmpty();
    }

    @Test
    void deleteAllReportsRealFailures() {
        responder = request -> new StubResponse(200, deleteResult("AccessDenied"));

        assertThatThrownBy(() -> storage.deleteAll(List.of("key")))
                .isInstanceOf(StorageException.class).hasMessageContaining("AccessDenied");
    }

    @Test
    void deleteAllOfNothingSendsNothing() {
        storage.deleteAll(List.of());

        assertThat(requests).isEmpty();
    }

    /**
     * Garage 1.0.1 only knows plain signed payloads and signed chunks without a checksum trailer.
     */
    private static void assertGarageCompatible(RecordedRequest request) {
        assertThat(request.headers()).doesNotContainKey("x-amz-trailer");
        assertThat(request.headers().get("x-amz-content-sha256"))
                .matches("STREAMING-AWS4-HMAC-SHA256-PAYLOAD|UNSIGNED-PAYLOAD|[0-9a-f]{64}");
    }

    private StubResponse multipartResponse(RecordedRequest request) {
        if (request.line().contains("uploads")) {
            return new StubResponse(200, "<InitiateMultipartUploadResult><UploadId>" + UPLOAD_ID
                    + "</UploadId></InitiateMultipartUploadResult>");
        }
        if (request.method().equals("POST")) {
            return new StubResponse(200, "<CompleteMultipartUploadResult><ETag>etag</ETag>"
                    + "</CompleteMultipartUploadResult>");
        }
        return new StubResponse(200, "");
    }

    private static String error(String code) {
        return "<Error><Code>%s</Code><Message>stub</Message></Error>".formatted(code);
    }

    private static String listing(String key, String paging) {
        return "<ListBucketResult><Contents><Key>%s</Key></Contents>%s</ListBucketResult>".formatted(key, paging);
    }

    private static String deleteResult(String errorCode) {
        return "<DeleteResult><Error><Key>key</Key><Code>%s</Code></Error></DeleteResult>".formatted(errorCode);
    }

    /** Like a network or file stream: does not support mark/reset. */
    private static InputStream unrewindable(byte[] content) {
        return new FilterInputStream(new ByteArrayInputStream(content)) {
            @Override
            public boolean markSupported() {
                return false;
            }
        };
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            RecordedRequest request = RecordedRequest.read(exchange);
            requests.add(request);
            StubResponse response = responder.respond(request);
            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("ETag", "\"etag\"");
            boolean noBody = request.method().equals("HEAD") || body.length == 0;
            exchange.sendResponseHeaders(response.status(), noBody ? -1 : body.length);
            if (!noBody) {
                exchange.getResponseBody().write(body);
            }
        }
    }

    private interface Responder {
        StubResponse respond(RecordedRequest request);
    }

    private record StubResponse(int status, String body) {
    }

    private record RecordedRequest(String method, String line, Map<String, String> headers, String body) {

        static RecordedRequest read(HttpExchange exchange) throws IOException {
            Map<String, String> headers = exchange.getRequestHeaders().entrySet().stream()
                    .collect(Collectors.toMap(
                            entry -> entry.getKey().toLowerCase(), entry -> entry.getValue().getFirst()));
            String method = exchange.getRequestMethod();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            return new RecordedRequest(method, method + " " + exchange.getRequestURI(), headers, body);
        }
    }
}
