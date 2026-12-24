package io.github.iy88.project2.runtime.ledger;

import io.github.iy88.project2.oss.OssConnection;
import io.github.iy88.project2.oss.OssObjectStorage;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.springframework.mock.env.MockEnvironment;

final class LiveBucket implements LedgerObjects, AutoCloseable {
    private final String root;
    private final Properties cfg;
    private final OssLedgerObjects oss;
    private final Set<String> written = new LinkedHashSet<>();

    LiveBucket(Properties properties) {
        cfg = properties;
        String prefix = properties.getProperty("OSS_PREFIX");
        if (prefix == null || prefix.isBlank() || prefix.startsWith("/") || prefix.contains("..")) {
            throw new IllegalArgumentException("An isolated development storage prefix is required");
        }
        root = prefix + "/recovery-live/" + UUID.randomUUID();
        MockEnvironment env = new MockEnvironment();
        properties.forEach((k, v) -> env.setProperty((String) k, (String) v));
        env.setProperty("OSS_PREFIX", root);
        oss = new OssLedgerObjects(env);
    }

    @Override
    public void create(String key, byte[] bytes) {
        if (!key.matches("(registered|heads|resolved|checkpoints|checkpoint-epochs)/[a-f0-9]{1,64}")) {
            throw new IllegalArgumentException("unexpected key");
        }
        written.add(key);
        oss.create(key, bytes);
    }

    @Override
    public byte[] read(String key) {
        return oss.read(key);
    }

    @Override
    public List<String> keys(String prefix, int limit) {
        return oss.keys(prefix, limit);
    }

    @Override
    public void close() throws Exception {
        try (oss; var client = OssConnection.open(cfg.getProperty("OSS_REGION"), cfg.getProperty("OSS_ENDPOINT"),
                cfg.getProperty("OSS_ACCESS_KEY_ID"), cfg.getProperty("OSS_ACCESS_KEY_SECRET"))) {
            var storage = new OssObjectStorage(client, cfg.getProperty("OSS_MATERIAL_BUCKET"));
            for (String key: written) {
                storage.delete(root + "/recovery-ledger/v1/" + key);
            }
            if (!oss.keys("", 1).isEmpty()) {
                throw new IllegalStateException("bucket cleanup incomplete");
            }
            System.out.println("LIVE_BUCKET cleaned=" + written.size() + " remaining=0");
        }
    }
}
