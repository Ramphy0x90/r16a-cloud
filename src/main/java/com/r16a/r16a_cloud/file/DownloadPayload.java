package com.r16a.r16a_cloud.file;

import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * @param contentLength negative when unknown
 * @param rangeBody     null when range requests are not supported
 */
public record DownloadPayload(String fileName, String contentType, StreamingResponseBody body, long contentLength,
                              RangeBodyFactory rangeBody) {

    private static final String ZIP_CONTENT_TYPE = "application/zip";
    private static final long UNKNOWN_LENGTH = -1;

    public static DownloadPayload zip(String fileName, StreamingResponseBody body) {
        return new DownloadPayload(fileName, ZIP_CONTENT_TYPE, body, UNKNOWN_LENGTH, null);
    }

    public boolean supportsRanges() {
        return rangeBody != null;
    }
}
