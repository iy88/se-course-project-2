package io.github.iy88.project2.http;

import java.util.Set;
import java.util.UUID;

import io.github.iy88.project2.account.AccountLifecycleFailure;
import io.github.iy88.project2.account.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.core.security.SessionAccess.Identity;

final class AccountLifecycleRequests {
    private AccountLifecycleRequests() {}

    static UUID caller(Identity identity) {
        return identity.accountId();
    }

    static PageQuery page(Integer page, Integer size, String value, Set<String> sortFields, String defaultSort) {
        int number = page == null ? 1 : page;
        int limit = size == null ? 20 : size;
        if (number < 1 || limit < 1 || limit > 100) {
            throw AccountLifecycleFailure.input(number < 1 ? "page" : "size");
        }
        String[] order = (value == null ? defaultSort : value).split(",", -1);
        if (order.length != 2 || !sortFields.contains(order[0]) || !Set.of("asc", "desc").contains(order[1])) {
            throw AccountLifecycleFailure.input("sort");
        }
        return new PageQuery(number, limit, order[0], "desc".equals(order[1]));
    }

    static <T extends Enum<T>> T filter(Class<T> type, String value, String field) {
        if (value == null) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException invalid) {
            throw AccountLifecycleFailure.input(field);
        }
    }

    static long readRevision(String value) {
        if (value == null || !value.matches("\"[1-9][0-9]*\"")) {
            throw AccountLifecycleFailure.input("If-Match");
        }
        try {
            return Long.parseLong(value.substring(1, value.length() - 1));
        } catch (NumberFormatException invalid) {
            throw AccountLifecycleFailure.input("If-Match");
        }
    }
}
