package io.github.iy88.project2.qa;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({QaRepository.class, QaSessionAttachmentGuard.class})
public class QaSessionAttachmentTestConfiguration {
}
