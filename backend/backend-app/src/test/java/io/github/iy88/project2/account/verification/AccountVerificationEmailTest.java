package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class AccountVerificationEmailTest {
    @ParameterizedTest
    @CsvSource({
        "REGISTER,,注册账号验证码,注册页面",
        "PASSWORD_RESET,,重置密码验证码,找回密码页面",
        "EMAIL_CHANGE,OLD,更换邮箱验证码（原邮箱）,当前邮箱验证码",
        "EMAIL_CHANGE,NEW,更换邮箱验证码（新邮箱）,新邮箱验证码",
        "INVITE_TEACHER,,教师账号激活邀请,https://teacher.example.test/activate?token=",
        "INVITE_ADMIN,,管理员账号激活邀请,https://admin.example.test/activate?token="
    })
    void rendersPurposeSpecificChineseMail(Purpose purpose, String side, String title, String instruction) {
        var item = new AccountVerificationStore.Delivery(UUID.randomUUID(), "fixture@example.test",
                purpose, side, "encrypted-fixture", 1, Instant.parse("2026-12-08T06:00:00Z"));
        var links = AccountInvitationLinks.configured("https://teacher.example.test", "https://admin.example.test");
        String secret = purpose == Purpose.INVITE_TEACHER || purpose == Purpose.INVITE_ADMIN
                ? "A".repeat(43) : "123456";

        var email = AccountVerificationEmail.render(item, secret, links);

        assertThat(email.subject()).isEqualTo("【课笺】" + title);
        assertThat(email.html()).contains("<html lang=\"zh-CN\">", title, instruction, secret,
                "北京时间 2026年12月8日 14:00:00", "误收与骚扰说明");
    }
}
