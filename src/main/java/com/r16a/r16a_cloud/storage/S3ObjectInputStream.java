package com.r16a.r16a_cloud.storage;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.io.IOException;

/**
 * Closing the SDK stream early downloads the rest of the object so the connection can be reused. For an abandoned
 * video download that could be gigabytes, so this drops the connection instead unless everything was read.
 */
class S3ObjectInputStream extends CountdownInputStream {

    private final ResponseInputStream<GetObjectResponse> response;

    S3ObjectInputStream(ResponseInputStream<GetObjectResponse> response) {
        super(response, response.response().contentLength());
        this.response = response;
    }

    @Override
    public void close() throws IOException {
        if (remaining() > 0) {
            response.abort();
        } else {
            super.close();
        }
    }
}
