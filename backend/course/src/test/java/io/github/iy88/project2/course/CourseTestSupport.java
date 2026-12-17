package io.github.iy88.project2.course;

import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;
import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;

/** Builds course services with their required collaborators for focused unit tests. */
final class CourseTestSupport {
    private CourseTestSupport() {
    }

    static CourseAccountNames accountNames() {
        return mock(CourseAccountNames.class);
    }

    static CourseMaintenanceWorkflow workflow(CourseRepository repo, CourseAccountNames accountNames) {
        return workflow(repo, accountNames, mock(NotificationRegistration.class),
                mock(ActiveAdministratorReader.class));
    }

    static CourseMaintenanceWorkflow workflow(CourseRepository repo, CourseAccountNames accountNames,
            NotificationRegistration notifications, ActiveAdministratorReader administrators) {
        return new CourseMaintenanceWorkflow(repo, Objects.requireNonNull(accountNames), notifications, administrators);
    }

    static CourseAuthoringService authoring(CourseRepository repo, CourseAccountNames accountNames,
            MaterialPorts materials) {
        return new CourseAuthoringService(repo, accountNames, materials, workflow(repo, accountNames),
                mock(ApplicationEventPublisher.class));
    }

    static CourseReviewService reviews(CourseRepository repo, CourseAccountNames accountNames,
            MaterialPorts materials, PublicationPort publications, CourseIndexOutbox outbox) {
        return new CourseReviewService(repo, accountNames, materials, publications, outbox,
                workflow(repo, accountNames));
    }

    static CourseMaintenanceService maintenance(CourseRepository repo, CourseAccountNames accountNames,
            MaterialPorts materials) {
        return new CourseMaintenanceService(repo, accountNames, materials, workflow(repo, accountNames));
    }

    static CoursePublicationService publicationService(CourseRepository repo, CourseAccountNames accountNames,
            MaterialPorts materials, PublicationPort publications, MaterialPorts.CourseActivation activations,
            CourseIndexOutbox outbox) {
        return new CoursePublicationService(repo, accountNames, materials, publications, activations, outbox);
    }

    static CoursePortsAdapter ports(CourseRepository repo, CourseAccountNames accountNames,
            MaterialPorts materials, PublicationPort publications, CourseIndexOutbox outbox) {
        return new CoursePortsAdapter(repo, accountNames, materials, publications, outbox);
    }

    static CourseReadService reads(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials) {
        return new CourseReadService(repo, accountNames, materials);
    }
}
