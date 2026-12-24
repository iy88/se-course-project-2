package loadtest.env;

import static loadtest.env.RunConfiguration.require;

import io.github.iy88.project2.maintenance.config.ExternalSettings;
import io.github.iy88.project2.maintenance.storage.OssInventory;
import io.github.iy88.project2.maintenance.storage.OssPurge;
import java.util.List;
import java.util.Properties;

final class OssResources {
    static final String COMPONENT = "OSS";
    private final ExternalSettings settings;
    private final String prefix;
    private final List<String> buckets;

    OssResources(Properties runtime) {
        settings = new ExternalSettings(runtime);
        prefix = settings.required("OSS_PREFIX") + "/";
        buckets = List.of(settings.verifiedBucket(settings.required("OSS_MATERIAL_BUCKET")),
                settings.verifiedBucket(settings.required("OSS_QA_BUCKET")));
    }

    String preflight() throws Exception {
        for (String bucket : buckets) {
            try (var client = settings.openOss(bucket)) {
                var inventory = new OssInventory(client, bucket, prefix);
                require(OssPurge.run(inventory, false) == 0, "OSS run prefix already contains objects");
            }
        }
        return "verified-private-unversioned-buckets";
    }

    void reserve(Ownership ownership) throws Exception {
        ownership.record(COMPONENT, preflight());
    }

    void cleanup(Ownership ownership) throws Exception {
        require("verified-private-unversioned-buckets".equals(ownership.identity(COMPONENT)),
                "OSS run ownership is missing");
        for (String bucket : buckets) {
            try (var client = settings.openOss(bucket)) {
                var inventory = new OssInventory(client, bucket, prefix);
                OssPurge.run(inventory, true);
                require(OssPurge.run(inventory, false) == 0, "OSS run prefix still contains objects");
            }
        }
    }
}
