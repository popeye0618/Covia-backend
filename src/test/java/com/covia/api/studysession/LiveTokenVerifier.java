package com.covia.api.studysession;

import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public final class LiveTokenVerifier {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private LiveTokenVerifier() {
    }

    /** HS256 서명을 확인하고 클레임을 돌려준다. */
    public static Map<String, Object> verify(String token, String secret) throws GeneralSecurityException {
        var parts = token.split("\\.", -1);
        assertThat(parts).as("JWT 구성 요소").hasSize(3);
        assertThat(decode(parts[0])).containsEntry("alg", "HS256");

        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        var expected = mac.doFinal((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(Base64.getUrlDecoder().decode(parts[2])).as("API 시크릿으로 만든 서명").isEqualTo(expected);
        return decode(parts[1]);
    }

    public static Instant expiry(Map<String, Object> claims) {
        return Instant.ofEpochSecond(((Number) claims.get("exp")).longValue());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decode(String part) {
        return JSON.readValue(Base64.getUrlDecoder().decode(part), Map.class);
    }
}
