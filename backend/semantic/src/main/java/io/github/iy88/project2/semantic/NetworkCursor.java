package io.github.iy88.project2.semantic;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class NetworkCursor {
    private final SecretKeySpec key;

    NetworkCursor(@Value("${SESSION_ENTRY_SIGNING_KEY}") String signingKey) {
        key = new SecretKeySpec(Base64.getUrlDecoder().decode(signingKey), "HmacSHA256");
    }

    String encode(String filters, UUID projection, String last) {
        String payload = projection + "." + last;
        return payload + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(filters, payload));
    }

    String decode(String cursor, String filters, UUID projection) {
        if (cursor == null) {
            return "";
        }
        if (cursor.length() > 256) {
            throw new SemanticViews.Invalid();
        }
        var fields = cursor.split("\\.", -1);
        try {
            if (fields.length != 3 || !MessageDigest.isEqual(Base64.getUrlDecoder().decode(fields[2]),
                    sign(filters, fields[0] + "." + fields[1]))) {
                throw new SemanticViews.Invalid();
            }
            if (!UUID.fromString(fields[0]).equals(projection)) {
                throw new SemanticViews.Changed();
            }
            return fields[1];
        } catch (IllegalArgumentException invalid) {
            throw new SemanticViews.Invalid();
        }
    }

    private byte[] sign(String filters, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(("semantic.cursor.v1:" + filters + "\n" + payload).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
