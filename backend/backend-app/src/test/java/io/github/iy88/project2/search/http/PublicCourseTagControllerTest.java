package io.github.iy88.project2.search.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.PublicCourseTagPort;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PublicCourseTagControllerTest {
    private PublicCourseTagPort tags;
    private ObjectProvider<PublicCourseTagPort> provider;
    private MockMvc mvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        tags = mock(PublicCourseTagPort.class);
        provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(tags);
        ObjectProvider<SessionAccess> sessions = mock(ObjectProvider.class);
        var controller = new PublicCourseTagController(provider, new PaginationLimits(50));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiErrorAdvice())
                .addFilters(new RequestCorrelation())
                .addInterceptors(new ApiSecurity(sessions))
                .build();
    }

    @Test
    void mapsDirectoryEntriesToThePublicTagWireShape() throws Exception {
        UUID tagId = UUID.randomUUID();
        UUID categoryId = UUID.randomUUID();
        when(tags.list(any())).thenReturn(new PublicCourseTagPort.Page(
                List.of(new CoursePorts.DirectoryEntry(tagId, "机器学习")), "next-page"));

        mvc.perform(get("/api/v1/public/course-tags")
                        .param("categoryId", categoryId.toString())
                        .param("cursor", "cursor")
                        .param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].tagId").value(tagId.toString()))
                .andExpect(jsonPath("$.items[0].name").value("机器学习"))
                .andExpect(jsonPath("$.items[0].id").doesNotExist())
                .andExpect(jsonPath("$.nextCursor").value("next-page"));

        ArgumentCaptor<PublicCourseTagPort.Filter> filter = ArgumentCaptor.forClass(
                PublicCourseTagPort.Filter.class);
        verify(tags).list(filter.capture());
        assertThat(filter.getValue()).isEqualTo(new PublicCourseTagPort.Filter(categoryId, "cursor", 2));
    }

    @Test
    void omitsABlankNextCursorOnTheLastPage() throws Exception {
        when(tags.list(any())).thenReturn(new PublicCourseTagPort.Page(List.of(), " "));
        mvc.perform(get("/api/v1/public/course-tags"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void aMissingProviderIsUnavailableInsteadOfAnEmptySuccess() throws Exception {
        when(provider.getIfAvailable()).thenReturn(null);
        mvc.perform(get("/api/v1/public/course-tags"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("COURSE_DISCOVERY_UNAVAILABLE"))
                .andExpect(jsonPath("$.items").doesNotExist());
    }

    @Test
    void rejectsAnInvalidCursorAndAProviderFailure() throws Exception {
        doThrow(new IllegalArgumentException("bad cursor")).when(tags).list(any());
        mvc.perform(get("/api/v1/public/course-tags").param("cursor", "bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        doThrow(new IllegalStateException("catalogue down")).when(tags).list(any());
        mvc.perform(get("/api/v1/public/course-tags"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("COURSE_DISCOVERY_UNAVAILABLE"));
    }

    @Test
    void usesTheSharedPaginationMaximum() throws Exception {
        mvc.perform(get("/api/v1/public/course-tags").param("limit", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
}
