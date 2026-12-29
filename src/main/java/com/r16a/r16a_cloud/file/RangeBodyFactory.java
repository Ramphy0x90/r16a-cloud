package com.r16a.r16a_cloud.file;

import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@FunctionalInterface
public interface RangeBodyFactory {

    /**
     * Returns a body that streams the bytes from {@code start} to {@code endInclusive}.
     */
    StreamingResponseBody create(long start, long endInclusive);
}
