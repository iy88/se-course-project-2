package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.maintenance.IdentityChangeMessaging;
import io.github.iy88.project2.account.profile.AccountAvatarMessaging;
import io.github.iy88.project2.notification.runtime.NotificationMessaging;
import io.github.iy88.project2.smtp.MailDelivery;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@MockitoBean(types = {MailDelivery.class, AccountVerificationMessaging.class, AccountAvatarMessaging.class,
        IdentityChangeMessaging.class, NotificationMessaging.class},
        enforceOverride = true)
public @interface MockAccountDelivery { }
