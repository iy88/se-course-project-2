package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import io.github.iy88.project2.llm.ChatModel;
import io.github.iy88.project2.llm.DashScopeChatModel;
import io.github.iy88.project2.oss.ObjectStorage;
import io.github.iy88.project2.oss.OssObjectStorage;
import io.github.iy88.project2.smtp.MailDelivery;
import io.github.iy88.project2.smtp.SmtpDelivery;

final class ExternalCommands {
    private static final String ENV = "--env-file=";
    private static final String BUCKET = "--bucket=";
    private static final String TO = "--to=";
    static final String USAGE = " | probe smtp --env-file=<path> --to=<test-address>"
            + " | probe oss --env-file=<path> --bucket=<name>"
            + " | probe llm --env-file=<path>";

    private ExternalCommands() {}

    static String run(String[] args, Map<String, String> environment) throws IOException {
        if (args.length < 3 || !args[2].startsWith(ENV) || args[2].length() == ENV.length()) {
            throw new IllegalArgumentException(USAGE);
        }
        var config = ExternalSettings.load(Path.of(args[2].substring(ENV.length())), environment);
        if (!"probe".equals(args[0]) || "prod".equals(config.mode())) {
            throw new IllegalArgumentException("Acceptance probes require APP_ENV=dev or test");
        }
        return switch (args[1]) {
            case "smtp" -> smtp(config, recipient(args));
            case "oss" -> {
                if (args.length != 4 || !args[3].startsWith(BUCKET)) {
                    throw new IllegalArgumentException("OSS probe requires --bucket=<name>");
                }
                yield oss(config, config.verifiedBucket(args[3].substring(BUCKET.length())));
            }
            case "llm" -> {
                if (args.length != 3) {
                    throw new IllegalArgumentException(USAGE);
                }
                yield llm(config);
            }
            default -> throw new IllegalArgumentException(USAGE);
        };
    }

    private static String recipient(String[] args) {
        if (args.length != 4 || !args[3].startsWith(TO) || args[3].substring(TO.length()).isBlank()) {
            throw new IllegalArgumentException("SMTP probe requires --to=<test-address>");
        }
        try {
            var address = new jakarta.mail.internet.InternetAddress(args[3].substring(TO.length()), true);
            address.validate();
            if (!address.isGroup() && address.getPersonal() == null) {
                return address.getAddress();
            }
        } catch (jakarta.mail.internet.AddressException failure) {
            throw new IllegalArgumentException("SMTP probe requires one valid email address");
        }
        throw new IllegalArgumentException("SMTP probe requires one valid email address");
    }

    private static String smtp(ExternalSettings c, String recipient) {
        var id = UUID.randomUUID();
        String host = c.required("SMTP_HOST");
        String security = c.required("SMTP_SECURITY");
        var tls = SmtpDelivery.Security.valueOf("TLS".equals(security) ? "SMTPS" : security);
        MailDelivery smtp = new SmtpDelivery(host, Integer.parseInt(c.required("SMTP_PORT")),
                tls, c.required("SMTP_USERNAME"),
                c.required("SMTP_PASSWORD"), c.required("SMTP_FROM"));
        smtp.send(recipient, "Project2 SK-04 " + id, "Synthetic SMTP probe " + id);
        return "SMTP accepted probe " + id + ". Verify delivery in the test inbox.";
    }

    private static String llm(ExternalSettings c) {
        String endpoint = c.required("DASHSCOPE_BASE_URL");
        String model = c.required("DASHSCOPE_GENERAL_MODEL");
        ChatModel chat = new DashScopeChatModel(endpoint, c.required("DASHSCOPE_API_KEY"), model);
        var text = new StringBuilder();
        var completion = chat.stream("Reply with the word OK.", text::append);
        if (text.toString().isBlank() || !"stop".equals(completion.finishReason())
                || completion.inputTokens() == 0 || completion.outputTokens() == 0) {
            throw new IllegalStateException("DashScope probe did not produce text, stop and positive token usage");
        }
        ChatModel invalid = new DashScopeChatModel(endpoint, "invalid-sk04-probe-key", model);
        try {
            invalid.stream("Reply with OK.", ignored -> {});
        } catch (DashScopeChatModel.AuthenticationRejected rejected) {
            return "DashScope completed the stream, reported token usage and rejected the invalid key: " + completion;
        }
        throw new IllegalStateException("DashScope accepted the invalid probe key");
    }

    private static String oss(ExternalSettings c, String bucket) {
        String scope = bucket + "/" + c.ossPrefix();
        var client = c.openOss(bucket);
        String stage = "bucket preflight";
        try (client) {
            var inventory = new OssInventory(client, bucket);
            if (inventory.versioned()) {
                throw new IllegalStateException("The round-trip probe requires an unversioned bucket");
            }
            ObjectStorage storage = new OssObjectStorage(client, bucket);
            String key = c.ossPrefix() + "sk04-probe/" + UUID.randomUUID();
            byte[] bytes = ("Synthetic OSS probe " + key).getBytes(StandardCharsets.UTF_8);
            stage = "upload";
            storage.put(key, bytes);
            stage = "read-back or cleanup";
            try {
                storage.read(key, stream -> {
                    if (!Arrays.equals(bytes, stream.readNBytes(bytes.length + 1))) {
                        throw new IOException("OSS probe payload mismatch");
                    }
                });
            } finally {
                storage.delete(key);
            }
            return "OSS upload, read-back and delete passed for " + scope;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("OSS command interrupted");
        } catch (Exception failure) {
            throw new IllegalStateException("OSS probe failed for " + scope + " during " + stage
                    + safeServiceCode(failure));
        }
    }

    private static String safeServiceCode(Exception failure) {
        Throwable cause = failure;
        if (failure instanceof com.aliyun.sdk.service.oss2.exceptions.OperationException) {
            cause = failure.getCause();
        }
        if (cause instanceof com.aliyun.sdk.service.oss2.exceptions.ServiceException service) {
            String code = service.errorCode();
            if (code != null && code.matches("[A-Za-z0-9]{1,64}")) {
                return " (" + code + ")";
            }
        }
        return "";
    }
}
