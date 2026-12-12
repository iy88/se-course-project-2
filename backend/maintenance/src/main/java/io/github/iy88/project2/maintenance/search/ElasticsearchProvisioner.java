package io.github.iy88.project2.maintenance.search;

import io.github.iy88.project2.maintenance.config.ResetSettings;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ElasticsearchProvisioner {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> CURRENT_INDEX_PRIVILEGES = Set.of(
            "create_index", "index", "read", "maintenance", "view_index_metadata", "delete", "delete_index");
    private static final Set<String> SCOPE_CLEANUP_INDEX_PRIVILEGES = Set.of(
            "create_index", "index", "read", "maintenance", "view_index_metadata", "delete");
    private static final Set<String> LEGACY_INDEX_PRIVILEGES = Set.of(
            "create_index", "index", "read", "maintenance");
    private final Settings settings;
    private final Connector connector;

    public ElasticsearchProvisioner(Settings settings) {
        this(settings, settings.target()::connect);
    }

    ElasticsearchProvisioner(Settings settings, Connector connector) {
        this.settings = settings;
        this.connector = connector;
    }

    public void initialize(String administrator, String password) throws IOException {
        provision(administrator, password, true);
    }

    public void preview(String administrator, String password) throws IOException {
        provision(administrator, password, false);
    }

    private void provision(String administrator, String password, boolean applyChanges) throws IOException {
        if (administrator.equals(settings.runtimeUsername())) {
            throw new IllegalArgumentException("Elasticsearch administrator and runtime usernames must differ");
        }

        var runtime = new Account(settings.runtimeUsername(), settings.runtimePassword(), roleName(),
                CURRENT_INDEX_PRIVILEGES);
        try (var admin = connector.connect(administrator, password)) {
            Plan plan = inspect(admin, runtime);
            if (!applyChanges) {
                return;
            }
            apply(admin, plan);
            verifyAccount(runtime);
        }
    }

    String roleName() {
        return "project2-" + settings.target().prefix() + "runtime";
    }

    private Plan inspect(ElasticsearchRest admin, Account account) throws IOException {
        var role = admin.find(new Request("GET", account.rolePath())).map(body -> body.required(account.roleName()));
        RoleState roleState = role.map(existing -> roleState(existing, account)).orElse(RoleState.MISSING);
        var user = admin.find(new Request("GET", account.userPath())).flatMap(body -> body.optional(account.username()));
        if (user.isPresent()) {
            if (roleState == RoleState.MISSING || !user.get().path("enabled").asBoolean(false)
                    || !strings(user.get().path("roles")).equals(Set.of(account.roleName()))) {
                throw new IllegalStateException("Existing Elasticsearch account does not match its Project2 role");
            }
            verifyLogin(account);
        }
        return new Plan(account, roleState != RoleState.CURRENT, user.isEmpty());
    }

    private RoleState roleState(JsonNode role, Account account) {
        JsonNode indices = role.path("indices");
        if (!role.path("cluster").isEmpty()
                || indices.size() != 1
                || !matchesIndexGrant(indices.path(0))
                || List.of("applications", "run_as", "remote_indices", "remote_cluster", "global", "restriction")
                        .stream().anyMatch(field -> !role.path(field).isEmpty())) {
            throw new IllegalStateException("Existing Elasticsearch role does not match the configured Project2 privileges");
        }
        Set<String> privileges = strings(indices.path(0).path("privileges"));
        if (privileges.equals(account.indexPrivileges())) {
            return RoleState.CURRENT;
        }
        if (privileges.equals(LEGACY_INDEX_PRIVILEGES) || privileges.equals(SCOPE_CLEANUP_INDEX_PRIVILEGES)) {
            return RoleState.UPGRADEABLE;
        }
        throw new IllegalStateException("Existing Elasticsearch role does not match a known Project2 privilege version");
    }

    private boolean matchesIndexGrant(JsonNode grant) {
        return strings(grant.path("names")).equals(Set.of(settings.target().prefix() + "*"))
                && !grant.path("allow_restricted_indices").asBoolean(false)
                && !grant.hasNonNull("query") && !grant.hasNonNull("field_security");
    }

    private void apply(ElasticsearchRest admin, Plan plan) throws IOException {
        Account account = plan.account();
        if (plan.writeRole()) {
            put(admin, account.rolePath(), Map.of("cluster", List.of(), "indices", List.of(
                    Map.of("names", List.of(settings.target().prefix() + "*"), "privileges", account.indexPrivileges()))));
        }
        if (plan.createUser()) {
            put(admin, account.userPath(), Map.of("password", account.password(), "roles", List.of(account.roleName())));
            verifyLogin(account);
        }
    }

    private void verifyLogin(Account account) throws IOException {
        try (var login = connector.connect(account.username(), account.password())) {
            var identity = login.send(new Request("GET", "/_security/_authenticate"));
            if (!account.username().equals(identity.path("username").asText())
                    || !strings(identity.path("roles")).equals(Set.of(account.roleName()))
                    || !"native".equals(identity.path("authentication_realm").path("type").asText())) {
                throw new IllegalStateException("Elasticsearch runtime account authentication did not match");
            }
        }
    }

    private void verifyAccount(Account account) throws IOException {
        try (var login = connector.connect(account.username(), account.password())) {
            var identity = login.send(new Request("GET", "/_security/_authenticate"));
            if (!account.username().equals(identity.path("username").asText())
                    || !strings(identity.path("roles")).equals(Set.of(account.roleName()))
                    || !"native".equals(identity.path("authentication_realm").path("type").asText())) {
                throw new IllegalStateException("Elasticsearch runtime account authentication did not match");
            }
            var required = new Request("POST", "/_security/user/_has_privileges");
            required.setJsonEntity(JSON.writeValueAsString(Map.of("index", List.of(Map.of(
                    "names", List.of(settings.target().prefix() + "*"),
                    "privileges", account.indexPrivileges())))));
            if (!login.send(required).path("has_all_requested").asBoolean(false)) {
                throw new IllegalStateException("Elasticsearch runtime role lacks required index privileges");
            }
        }
    }

    private static Set<String> strings(JsonNode node) {
        return node.valueStream().map(JsonNode::asText).collect(Collectors.toUnmodifiableSet());
    }

    private static void put(ElasticsearchRest admin, String path, Map<String, ?> body) {
        var request = new Request("PUT", path);
        request.setJsonEntity(JSON.writeValueAsString(body));
        admin.send(request);
    }

    public record Settings(ResetSettings.SearchTarget target, String runtimeUsername, String runtimePassword) {
        public Settings {
            if (!runtimeUsername.matches("[A-Za-z0-9_][A-Za-z0-9_.@-]{0,127}")) {
                throw new IllegalArgumentException("Invalid Elasticsearch runtime username");
            }
            if (runtimePassword.length() < 6) {
                throw new IllegalArgumentException("Elasticsearch runtime password requires at least six characters");
            }
        }

        public static Settings load(Path file, Map<String, String> environment) throws IOException {
            var overrides = environment.entrySet().stream()
                    .filter(entry -> List.of("APP_ENV", "ELASTICSEARCH_PASSWORD")
                            .contains(entry.getKey()))
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
            var properties = ResetSettings.loadProperties(file, overrides);
            return new Settings(ResetSettings.SearchTarget.load(properties),
                    ResetSettings.required(properties, "ELASTICSEARCH_USERNAME"),
                    ResetSettings.required(properties, "ELASTICSEARCH_PASSWORD"));
        }

    }

    private record Account(String username, String password, String roleName, Set<String> indexPrivileges) {
        private String rolePath() {
            return "/_security/role/" + roleName;
        }

        private String userPath() {
            return "/_security/user/" + username;
        }
    }

    @FunctionalInterface
    interface Connector {
        ElasticsearchRest connect(String username, String password);
    }

    private enum RoleState {
        MISSING,
        UPGRADEABLE,
        CURRENT
    }

    private record Plan(Account account, boolean writeRole, boolean createUser) {}
}
