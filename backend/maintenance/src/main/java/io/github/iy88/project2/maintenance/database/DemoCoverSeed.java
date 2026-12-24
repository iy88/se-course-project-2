package io.github.iy88.project2.maintenance.database;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import io.github.iy88.project2.oss.OssConnection;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Packaged cover images uploaded before the demo seed transaction starts. */
final class DemoCoverSeed {
    private static final List<Definition> DEFINITIONS = List.of(
            new Definition("course0", "course-cover-0.jpg"),
            new Definition("course1", "course-cover-1.jpg"),
            new Definition("course2", "course-cover-2.jpg"),
            new Definition("course3", "course-cover-3.jpg"),
            new Definition("course4", "course-cover-4.jpg"),
            new Definition("course5", "course-cover-5.jpg"),
            new Definition("course6", "course-cover-6.jpg"),
            new Definition("course7", "course-cover-7.jpg"),
            new Definition("handoff", "course-cover-handoff.jpg"));

    private DemoCoverSeed() { }

    static Prepared prepare(DemoContext ctx) throws IOException {
        String prefix = ctx.external.required("OSS_PREFIX");
        List<Asset> assets = new ArrayList<>();
        List<Definition> definitions = new ArrayList<>(DEFINITIONS);
        for (String key : DemoComputingCatalog.courseKeys()) {
            definitions.add(new Definition(key, key + ".jpg"));
        }
        for (Definition definition : definitions) {
            byte[] bytes = readAsset(definition.fileName());
            validateJpeg(bytes, definition.fileName());
            assets.add(prepareCover(ctx, prefix, definition.courseKey(), bytes));
            for (String courseKey : DemoCourseCatalog.courseKeysUsingCover(definition.courseKey())) {
                assets.add(prepareCover(ctx, prefix, courseKey, bytes));
            }
        }
        return new Prepared(List.copyOf(assets));
    }

    private static Asset prepareCover(DemoContext ctx, String prefix, String courseKey, byte[] bytes) {
        UUID courseId = ctx.id("course:" + courseKey);
        UUID uploadId = ctx.id("course-cover-upload:" + courseKey);
        String objectKey = prefix + "/course-cover/" + courseId + "/" + uploadId + ".jpg";
        ctx.covers.put(courseKey, new DemoContext.CoverRef(objectKey, "image/jpeg"));
        return new Asset(objectKey, bytes);
    }

    static void upload(DemoContext ctx, Prepared prepared) throws IOException {
        String bucket = ctx.external.required("OSS_MATERIAL_BUCKET");
        if (!bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")) {
            throw new IllegalArgumentException("Invalid OSS_MATERIAL_BUCKET");
        }
        String region = ctx.external.required("OSS_REGION");
        String endpoint = ctx.external.required("OSS_ENDPOINT");
        String accessKey = ctx.external.required("OSS_ACCESS_KEY_ID");
        String secret = ctx.external.required("OSS_ACCESS_KEY_SECRET");
        try (OSSClient client = OssConnection.open(region, endpoint, accessKey, secret)) {
            for (Asset asset : prepared.assets()) {
                if (alreadyUploaded(client, bucket, asset)) {
                    continue;
                }
                client.putObject(PutObjectRequest.newBuilder()
                        .bucket(bucket)
                        .key(asset.objectKey())
                        .contentType("image/jpeg")
                        .contentLength(asset.bytes().length)
                        .body(BinaryData.fromBytes(asset.bytes()))
                        .build());
            }
        } catch (Exception failure) {
            throw new IOException("Cannot upload demo course covers", failure);
        }
    }

    private static boolean alreadyUploaded(OSSClient client, String bucket, Asset asset) {
        try {
            var head = client.headObject(HeadObjectRequest.newBuilder().bucket(bucket).key(asset.objectKey()).build());
            return head != null && head.contentLength() != null
                    && head.contentLength() == asset.bytes().length;
        } catch (RuntimeException failure) {
            ServiceException missing = ServiceException.asCause(failure);
            if (missing != null && missing.statusCode() == 404) {
                return false;
            }
            throw failure;
        }
    }

    private static byte[] readAsset(String fileName) throws IOException {
        try (InputStream stream = DemoCoverSeed.class.getResourceAsStream("/demo/covers/" + fileName)) {
            if (stream == null) {
                throw new IOException("Missing packaged demo cover: " + fileName);
            }
            return stream.readAllBytes();
        }
    }

    private static void validateJpeg(byte[] bytes, String fileName) throws IOException {
        if (bytes.length < 4 || (bytes[0] & 0xff) != 0xff || (bytes[1] & 0xff) != 0xd8) {
            throw new IOException("Demo cover is not a JPEG: " + fileName);
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IOException("Demo cover cannot be decoded: " + fileName);
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                if (!"jpeg".equalsIgnoreCase(reader.getFormatName())
                        || reader.getWidth(0) < 1 || reader.getHeight(0) < 1) {
                    throw new IOException("Demo cover has an invalid image header: " + fileName);
                }
            } finally {
                reader.dispose();
            }
        }
    }

    record Prepared(List<Asset> assets) { }

    private record Asset(String objectKey, byte[] bytes) { }

    private record Definition(String courseKey, String fileName) { }
}
