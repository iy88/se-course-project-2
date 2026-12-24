package io.github.iy88.project2.runtime.ledger;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.ListObjectsV2Request;
import io.github.iy88.project2.oss.OssConnection;
import io.github.iy88.project2.oss.OssObjectStorage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
final class OssLedgerObjects implements LedgerObjects, AutoCloseable {
    private final OSSClient client;
    private final OssObjectStorage storage;
    private final String bucket;
    private final String root;

    OssLedgerObjects(Environment env) {
        bucket = env.getRequiredProperty("OSS_MATERIAL_BUCKET");
        root = env.getRequiredProperty("OSS_PREFIX") + "/recovery-ledger/v1/";
        client = OssConnection.open(env.getRequiredProperty("OSS_REGION"), env.getRequiredProperty("OSS_ENDPOINT"),
                env.getRequiredProperty("OSS_ACCESS_KEY_ID"), env.getRequiredProperty("OSS_ACCESS_KEY_SECRET"),
                List.of(), OssConnection.Timeouts.fromProperties(env::getProperty));
        storage = new OssObjectStorage(client, bucket);
    }

    @Override
    public void create(String key, byte[] data) {
        storage.put(root + key, data);
    }

    @Override
    public byte[] read(String key) {
        var out = new ByteArrayOutputStream();
        try {
            storage.read(root + key, input -> input.transferTo(out));
            return out.toByteArray();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public List<String> keys(String prefix, int limit) {
        var keys = new ArrayList<String>();
        String token = null;
        do {
            var request = ListObjectsV2Request.newBuilder().bucket(bucket).prefix(root + prefix)
                    .maxKeys(Math.min(1000L, limit - keys.size()));
            if (token != null) {
                request.continuationToken(token);
            }
            var page = client.listObjectsV2(request.build());
            if (page.contents() != null) {
                page.contents().forEach(item -> keys.add(item.key().substring(root.length())));
            }
            token = Boolean.TRUE.equals(page.isTruncated())
                    ? java.util.Objects.requireNonNull(page.nextContinuationToken()) : null;
        } while (token != null && keys.size() < limit);
        return keys;
    }

    @Override
    public void close() throws Exception {
        client.close();
    }
}
