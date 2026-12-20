package io.github.iy88.project2.runtime;

public enum AppRole {
    API("api"),
    WORKER("worker"),
    SCHEDULER("scheduler");

    public static final String PROPERTY = "APP_ROLE";

    private final String value;

    AppRole(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public boolean exposesBusinessApi() {
        return this == API;
    }

    public static AppRole require(String raw) {
        if (raw != null) {
            for (AppRole role : values()) {
                if (role.value.equals(raw)) {
                    return role;
                }
            }
        }
        throw new IllegalArgumentException("APP_ROLE must be one of api, worker, scheduler");
    }
}
