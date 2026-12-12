package io.github.iy88.project2.search.query;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

final class SearchCursor {
    private final String filterHash;

    SearchCursor(String filterHash) {
        this.filterHash = filterHash;
    }

    String encode(int offset) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                (offset + "|" + filterHash).getBytes(StandardCharsets.UTF_8));
    }

    int decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            String value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = value.split("\\|", -1);
            if (parts.length != 2 || !filterHash.equals(parts[1])) {
                throw new SearchExceptions.InvalidSearchRequest("Search cursor does not match the query");
            }
            int offset = Integer.parseInt(parts[0]);
            if (offset < 0) {
                throw new SearchExceptions.InvalidSearchRequest("Search cursor is invalid");
            }
            return offset;
        } catch (IllegalArgumentException failure) {
            throw new SearchExceptions.InvalidSearchRequest("Search cursor is invalid");
        }
    }
}
