package io.github.iy88.project2.feedback.bridge;

import io.github.iy88.project2.feedback.QaEvidenceScope;
import io.github.iy88.project2.feedback.QaFeedbackEvidence;
import io.github.iy88.project2.qa.QaPorts;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Production bridge between the QA-09 evidence port and the feedback evidence consumer.
 * The authorization callback delegates to the feedback current-handler scope; no feedback code
 * reads QA tables directly.
 */
@Configuration(proxyBeanMethods = false)
public class FeedbackQaBridgeConfiguration {

    @Bean
    QaPorts.FeedbackAuthorizer feedbackEvidenceAuthorizer(QaEvidenceScope scope) {
        return scope::canReadEvidence;
    }

    @Bean
    QaFeedbackEvidence qaFeedbackEvidence(QaPorts.FeedbackEvidencePort port) {
        return new FeedbackQaEvidenceAdapter(port);
    }
}
