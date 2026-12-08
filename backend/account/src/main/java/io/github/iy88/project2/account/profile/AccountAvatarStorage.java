package io.github.iy88.project2.account.profile;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;

public interface AccountAvatarStorage {
    SignedUpload signUpload(String objectKey, String mediaType, int sizeBytes, Instant expiresAt);
    String signRead(String objectKey, Instant expiresAt);
    byte[] readBounded(String objectKey, int readLimit) throws IOException;
    void putPng(String objectKey, byte[] content);
    void delete(String objectKey);

    record SignedUpload(String url, Map<String, String> headers) {}
}
