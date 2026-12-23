package com.covia.api.studysession;

import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** LiveKit이 보내는 알림의 본문과 서명을 만든다. */
public final class LiveWebhook {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private LiveWebhook() {
    }

    /** LiveKit 1.14.1이 보낸 본문과 같은 모양이다. 값이 없는 metadata와 reason은 실제처럼 필드를 생략한다. */
    public static String participantEvent(String event, String room, String identity, String participantSid,
                                          long joinedAtMs, String metadata, String reason) {
        var participant = new LinkedHashMap<String, Object>();
        participant.put("sid", participantSid);
        participant.put("identity", identity);
        participant.put("name", "member");
        participant.put("state", event.equals("participant_joined") ? "ACTIVE" : "DISCONNECTED");
        if (metadata != null) {
            participant.put("metadata", metadata);
        }
        participant.put("joinedAt", String.valueOf(joinedAtMs / 1000));
        participant.put("joinedAtMs", String.valueOf(joinedAtMs));
        participant.put("permission", Map.of("canSubscribe", true, "canPublish", true));
        if (reason != null) {
            participant.put("disconnectReason", reason);
        }
        participant.put("clientProtocol", 2);
        participant.put("capabilities", List.of("CAP_PACKET_TRAILER", "CAP_COMPRESSION_DEFLATE_RAW"));
        participant.put("fieldUnknownToTheSdk", "value");
        return JSON.writeValueAsString(Map.of(
                "event", event,
                "room", Map.of("sid", "RM_2jEeetLh8DPG", "name", room, "creationTimeMs", "1797987844217"),
                "participant", participant,
                "id", "EV_RmKv8MiBnC68",
                "createdAt", "1797987854"));
    }

    /** LiveKit처럼 본문의 해시를 담아 HS256으로 서명한 Authorization 값이다. */
    public static String sign(String body, String key, String secret, Instant expiresAt) throws GeneralSecurityException {
        var hash = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8));
        long issuedAt = expiresAt.getEpochSecond() - 300;
        var unsigned = encode(JSON.writeValueAsBytes(Map.of("alg", "HS256", "typ", "JWT"))) + "."
                + encode(JSON.writeValueAsBytes(Map.of("iss", key, "exp", expiresAt.getEpochSecond(),
                "nbf", issuedAt, "iat", issuedAt, "sha256", Base64.getEncoder().encodeToString(hash))));
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return unsigned + "." + encode(mac.doFinal(unsigned.getBytes(StandardCharsets.US_ASCII)));
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
