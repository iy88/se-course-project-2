package loadtest.env;

import static loadtest.env.RunConfiguration.require;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.maintenance.config.ResetSettings;
import io.github.iy88.project2.maintenance.search.ElasticsearchProvisioner;
import io.github.iy88.project2.maintenance.search.ElasticsearchReset;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.io.IOException;
import java.util.Properties;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

final class SearchResources {
    static final String COMPONENT = "Elasticsearch";
    private final ElasticsearchProvisioner.Settings settings;
    private final String adminUsername;
    private final String adminPassword;
    private final String roleName;
    private final String rolePath;
    private final String userPath;

    SearchResources(Properties runtime, Properties admin) {
        settings = new ElasticsearchProvisioner.Settings(ResetSettings.SearchTarget.load(runtime),
                RunConfiguration.required(runtime, "ELASTICSEARCH_USERNAME"),
                RunConfiguration.required(runtime, "ELASTICSEARCH_PASSWORD"));
        adminUsername = RunConfiguration.required(admin, "ELASTICSEARCH_ADMIN_USERNAME");
        adminPassword = RunConfiguration.required(admin, "ELASTICSEARCH_ADMIN_PASSWORD");
        require(!adminUsername.equals(settings.runtimeUsername()), "Elasticsearch administrator must differ from run account");
        roleName = "project2-" + settings.target().prefix() + "runtime";
        rolePath = "/_security/role/" + roleName;
        userPath = "/_security/user/" + settings.runtimeUsername();
    }

    String preflight() throws IOException {
        try (var admin = open()) {
            require(!hasUser(admin) && !hasRole(admin), "Elasticsearch run account or role already exists");
            var privileges = new Request("POST", "/_security/user/_has_privileges");
            privileges.setJsonEntity(JsonMapper.builder().build().writeValueAsString(
                    java.util.Map.of("cluster", java.util.List.of("manage_security"))));
            require(admin.send(privileges).path("has_all_requested").asBoolean(false),
                    "Elasticsearch load testing requires manage_security");
            requireNoAliasesOrStreams(admin);
            var preview = reset(admin).preview();
            require(preview.indexes().isEmpty(), "Elasticsearch run indexes already exist");
            return preview.clusterUuid();
        }
    }

    void initialize(String expected, Ownership ownership) throws Exception {
        require(expected.equals(preflight()), "Elasticsearch cluster changed before initialization");
        ownership.record(COMPONENT, expected);
        new ElasticsearchProvisioner(settings).initialize(adminUsername, adminPassword);
    }

    void cleanup(Ownership ownership) throws IOException {
        try (var admin = open()) {
            requireNoAliasesOrStreams(admin);
            var reset = reset(admin);
            var preview = reset.preview();
            require(ownership.identity(COMPONENT).equals(preview.clusterUuid()),
                    "Elasticsearch cluster differs from the owned cluster");
            var user = admin.find(new Request("GET", userPath)).flatMap(body -> body.optional(settings.runtimeUsername()));
            if (user.isPresent()) {
                var roles = user.get().path("roles");
                require(roles.isArray() && roles.size() == 1 && roleName.equals(roles.path(0).asText()),
                        "Elasticsearch run account has an unexpected role");
            }
            // Existing role validation is also available after a partially completed init.
            new ElasticsearchProvisioner(settings).preview(adminUsername, adminPassword);
            reset.clear(preview);
            if (user.isPresent()) {
                require(admin.send(new Request("DELETE", userPath)).path("found").asBoolean(false),
                        "Elasticsearch account deletion failed");
            }
            if (hasRole(admin)) {
                require(admin.send(new Request("DELETE", rolePath)).path("found").asBoolean(false),
                        "Elasticsearch role deletion failed");
            }
            require(!hasUser(admin) && !hasRole(admin), "Elasticsearch account or role still exists");
        }
    }

    private void requireNoAliasesOrStreams(ElasticsearchRest admin) {
        var request = new Request("GET", "/_resolve/index/" + settings.target().prefix() + "*");
        request.addParameter("expand_wildcards", "all");
        request.addParameter("allow_no_indices", "true");
        var result = admin.send(request);
        var aliases = result.path("aliases");
        var streams = result.path("data_streams");
        require(aliases.isArray() && streams.isArray() && aliases.isEmpty() && streams.isEmpty(),
                "Elasticsearch run prefix matches aliases or data streams");
    }

    private boolean hasUser(ElasticsearchRest admin) {
        return admin.find(new Request("GET", userPath)).flatMap(body -> body.optional(settings.runtimeUsername())).isPresent();
    }

    private boolean hasRole(ElasticsearchRest admin) {
        return admin.find(new Request("GET", rolePath)).flatMap(body -> body.optional(roleName)).isPresent();
    }

    private ElasticsearchReset reset(ElasticsearchRest admin) {
        return new ElasticsearchReset(admin, settings.target().prefix());
    }

    private ElasticsearchRest open() {
        return settings.target().connect(adminUsername, adminPassword);
    }
}
