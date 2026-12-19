package io.github.iy88.project2.search.query;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

public final class SearchDtos {
    private SearchDtos() {
    }

    public record CourseCategory(UUID categoryId, String name) { }

    public record PublicCourseTag(UUID tagId, String name) { }

    public record PublicCourseTagPage(List<PublicCourseTag> items,
            @JsonInclude(JsonInclude.Include.NON_NULL) String nextCursor) {
        public PublicCourseTagPage {
            items = List.copyOf(items);
        }
    }

    public record Match(String kind, String excerpt,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID sectionId,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID materialId) { }

    public record PublicCourse(UUID courseId, String name, String intro, CourseCategory category,
            List<UUID> tagIds, String cover,
            @JsonInclude(JsonInclude.Include.NON_NULL) Match match) {
        public PublicCourse {
            tagIds = List.copyOf(tagIds);
        }
    }

    public record CourseSearchResult(UUID courseId, String name, String intro, CourseCategory category,
            List<UUID> tagIds, String cover,
            @JsonInclude(JsonInclude.Include.NON_NULL) Match match) {
        public CourseSearchResult {
            tagIds = List.copyOf(tagIds);
        }
    }

    public record AccessSummary(long studentCount) { }

    public record CourseDiscoveryItem(UUID courseId, String name, String intro, CourseCategory category,
            List<UUID> tagIds, String cover,
            @JsonInclude(JsonInclude.Include.NON_NULL) AccessSummary accessSummary) {
        public CourseDiscoveryItem {
            tagIds = List.copyOf(tagIds);
        }
    }

    public record PublicPage(List<PublicCourse> items,
            @JsonInclude(JsonInclude.Include.NON_NULL) String nextCursor) {
        public PublicPage {
            items = List.copyOf(items);
        }
    }

    public enum PageResetReason {
        MISSING_INDEX_VERSION, INDEX_VERSION_CHANGED
    }

    public record PublicSearchPage(List<PublicCourse> items, int page, int size, long total, boolean hasNext,
            String indexVersion,
            @JsonInclude(JsonInclude.Include.NON_NULL) PageResetReason pageResetReason) {
        public PublicSearchPage {
            items = List.copyOf(items);
        }
    }

    public record CategoryList(List<CourseCategory> items) {
        public CategoryList {
            items = List.copyOf(items);
        }
    }

    public record DiscoveryPage(List<CourseDiscoveryItem> items) {
        public DiscoveryPage {
            items = List.copyOf(items);
        }
    }

    public record SessionPage(List<CourseSearchResult> items, int page, int size, long total, boolean hasNext,
            @JsonInclude(JsonInclude.Include.NON_NULL) String indexVersion,
            @JsonInclude(JsonInclude.Include.NON_NULL) PageResetReason pageResetReason) {
        public SessionPage {
            items = List.copyOf(items);
        }
    }
}
