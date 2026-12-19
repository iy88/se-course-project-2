package io.github.iy88.project2.material.upload;

/** File specification supplied by the authoring client. The server revalidates everything. */
public record MaterialFileRequest(String fileName, String mediaType, long sizeBytes, String checksumAlgorithm,
        String checksum) { }
