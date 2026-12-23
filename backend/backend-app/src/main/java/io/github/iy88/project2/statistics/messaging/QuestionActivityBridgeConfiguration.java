package io.github.iy88.project2.statistics.messaging;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Bridges the QA session slice's first-ASK fact reader into the statistics projection port. */
@Configuration(proxyBeanMethods = false)
public class QuestionActivityBridgeConfiguration {
    @Bean
    @ConditionalOnBean(QaPorts.QuestionActivityReader.class)
    @ConditionalOnMissingBean(QuestionActivityPort.class)
    QuestionActivityPort questionActivityPort(QaPorts.QuestionActivityReader reader) {
        return eventId -> reader.readByEventId(eventId)
                .map(fact -> new QuestionActivityPort.QuestionActivity(
                        fact.eventId(), fact.actorId(), fact.actorRoleSnapshot(),
                        fact.countsAsStudent(), fact.sessionId(), fact.questionId(),
                        fact.questionVersionId(), fact.courseId(), fact.sectionId(),
                        fact.materialVersionId(), fact.occurredAt()))
                .orElse(null);
    }
}
