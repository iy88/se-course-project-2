package io.github.iy88.project2.semantic.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.semantic.RecommendationReadPort;
import io.github.iy88.project2.semantic.SemanticNetworkReadPort;
import io.github.iy88.project2.semantic.SemanticViews;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ApiAccess(minimum = AccessLevel.STUDENT)
@RequestMapping("/api/v1")
public class SemanticController {
    private final RecommendationReadPort recommendations;
    private final SemanticNetworkReadPort network;
    private final PaginationLimits limits;

    public SemanticController(RecommendationReadPort recommendations, SemanticNetworkReadPort network,
            PaginationLimits limits) {
        this.recommendations = recommendations;
        this.network = network;
        this.limits = limits;
    }

    @GetMapping("/me/recommendations")
    SemanticViews.Recommendations recommendations(@RequestAttribute(ApiAccess.IDENTITY) Identity actor,
            @RequestParam(defaultValue = "4") int limit) {
        return read(() -> recommendations.read(actor.accountId(), size(limit, 20)));
    }

    @GetMapping("/semantic-network")
    SemanticViews.Graph courses(@RequestAttribute(ApiAccess.IDENTITY) Identity actor,
            @RequestParam(defaultValue = "COURSE") String mode, @RequestParam(required = false) UUID focusCourseId,
            @RequestParam(required = false) UUID projectionId, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "60") int limit) {
        if (!"COURSE".equals(mode)) {
            throw invalid();
        }
        return read(() -> network.graph(actor.accountId(), new SemanticViews.Scope(null, null, false, focusCourseId),
                projectionId, cursor, size(limit, 100)));
    }

    @GetMapping("/courses/{courseId}/semantic-network")
    SemanticViews.Graph sections(@RequestAttribute(ApiAccess.IDENTITY) Identity actor, @PathVariable UUID courseId,
            @RequestParam(required = false) UUID focusSectionId, @RequestParam(defaultValue = "true") boolean includeCrossCourse,
            @RequestParam(required = false) UUID projectionId, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "60") int limit) {
        var scope = new SemanticViews.Scope(courseId, focusSectionId, includeCrossCourse, null);
        return read(() -> network.graph(actor.accountId(), scope, projectionId, cursor, size(limit, 100)));
    }

    @GetMapping("/semantic-network/nodes")
    SemanticViews.NodePage titles(@RequestAttribute(ApiAccess.IDENTITY) Identity actor, @RequestParam String q,
            @RequestParam(required = false) UUID courseId, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        if (q.isBlank() || q.length() > 120) {
            throw invalid();
        }
        return read(() -> network.search(actor.accountId(), q.strip(), courseId, cursor, size(limit, 50)));
    }

    private int size(int limit, int maximum) {
        if (limit > maximum) {
            throw invalid();
        }
        return limits.resolve(limit);
    }

    private static <T> T read(Supplier<T> request) {
        try {
            return request.get();
        } catch (SemanticViews.Missing missing) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "COURSE_NOT_FOUND", "Content is unavailable.");
        } catch (SemanticViews.Unavailable unavailable) {
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "SEMANTIC_NETWORK_UNAVAILABLE",
                    "The knowledge network is temporarily unavailable.");
        } catch (SemanticViews.Changed changed) {
            throw new ApiFailure(HttpStatus.CONFLICT, "SEMANTIC_PROJECTION_CHANGED", "The network has changed.");
        } catch (SemanticViews.Invalid invalid) {
            throw invalid();
        } catch (SemanticViews.Forbidden forbidden) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "FORBIDDEN", "Student access is required.");
        }
    }

    private static ApiFailure invalid() {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid semantic query.");
    }
}
