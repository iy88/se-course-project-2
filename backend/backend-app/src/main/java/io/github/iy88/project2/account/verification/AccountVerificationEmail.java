package io.github.iy88.project2.account.verification;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.web.util.HtmlUtils;

record AccountVerificationEmail(String subject, String html) {
    private static final DateTimeFormatter DEADLINE = DateTimeFormatter
            .ofPattern("yyyy年M月d日 HH:mm:ss", Locale.SIMPLIFIED_CHINESE)
            .withZone(ZoneId.of("Asia/Shanghai"));

    static AccountVerificationEmail render(AccountVerificationStore.Delivery item, String secret,
            AccountInvitationLinks links) {
        return switch (item.purpose()) {
            case REGISTER -> code(item, secret, "注册账号验证码",
                    "有人正在使用此邮箱注册课笺账号。请在注册页面输入下方验证码，验证通过后即可提交注册。");
            case PASSWORD_RESET -> code(item, secret, "重置密码验证码",
                    "课笺收到了与你的账号关联的密码重置请求。请在找回密码页面输入下方验证码，然后设置新密码。");
            case EMAIL_CHANGE -> emailChange(item, secret);
            case INVITE_TEACHER -> invitation(item, links, secret, "教师账号激活邀请", "业务端");
            case INVITE_ADMIN -> invitation(item, links, secret, "管理员账号激活邀请", "管理端");
        };
    }

    private static AccountVerificationEmail emailChange(AccountVerificationStore.Delivery item, String secret) {
        return switch (item.side()) {
            case "OLD" -> code(item, secret, "更换邮箱验证码（原邮箱）",
                    "你的课笺账号正在申请更换绑定邮箱。这封邮件发往当前绑定的邮箱，请将验证码填入「当前邮箱验证码」。"
                    + "提交更换时还需要新邮箱收到的验证码。若非本人操作，请登录课笺检查账号安全。");
            case "NEW" -> code(item, secret, "更换邮箱验证码（新邮箱）",
                    "有人申请将课笺账号绑定到此邮箱。若是你本人操作，请将验证码填入「新邮箱验证码」。"
                    + "提交更换时还需要原邮箱收到的验证码，收到此邮件本身不会完成绑定。");
            case null, default -> throw new IllegalArgumentException("Email change delivery side is required");
        };
    }

    private static AccountVerificationEmail code(AccountVerificationStore.Delivery item, String secret,
            String title, String instructions) {
        String code = "<p style=\"font-size:26px;font-weight:bold;letter-spacing:4px;color:#1555bd\">"
                + HtmlUtils.htmlEscape(secret) + "</p>";
        return compose(item, title, instructions, code, "验证码仅供本次操作使用，请勿告知他人。");
    }

    private static AccountVerificationEmail invitation(AccountVerificationStore.Delivery item,
            AccountInvitationLinks links, String secret, String title, String site) {
        String url = HtmlUtils.htmlEscape(links.url(item.purpose(), secret));
        String action = "<p><a style=\"color:#1555bd;font-weight:bold\" href=\"" + url
                + "\">前往课笺" + site + "激活账号</a></p>"
                + "<p style=\"overflow-wrap:anywhere\">如无法点击链接，可将以下地址复制到浏览器打开：<br>" + url + "</p>";
        return compose(item, title, "你收到了课笺的" + title + "。请在" + site
                + "打开下方链接，设置昵称和密码。激活完成后即可使用此邮箱登录。",
                action, "激活链接仅供受邀人使用，请勿转发。");
    }

    private static AccountVerificationEmail compose(AccountVerificationStore.Delivery item,
            String title, String instructions, String action, String reminder) {
        String html = """
                <!doctype html>
                <html lang="zh-CN">
                <head><meta charset="UTF-8"><title>%s</title></head>
                <body style="margin:0;background:#f4f6fa;color:#20304a;font-family:sans-serif;line-height:1.65">
                  <main style="max-width:560px;margin:24px auto;background:#fff;padding:24px">
                    <p style="color:#1555bd;font-weight:bold">课笺</p>
                    <h1 style="font-size:22px">%s</h1>
                    <p>%s</p>
                    %s
                    <p>有效期至北京时间 %s。%s</p>
                    <hr style="border:0;border-top:1px solid #dce2eb">
                    <h2 style="font-size:16px">误收与骚扰说明</h2>
                    <p>若你未发起此操作或不认识此邀请，请忽略本邮件，不要使用或转发其中的验证码或链接。
                    若反复收到类似邮件，可通过课笺官方渠道反馈。反馈时请勿附上验证码或激活链接。</p>
                    <p style="color:#52627a">本邮件由课笺系统自动发送，请勿直接回复。</p>
                  </main>
                </body>
                </html>
                """.formatted(title, title, instructions, action, DEADLINE.format(item.expiresAt()), reminder);
        return new AccountVerificationEmail("【课笺】" + title, html);
    }
}
