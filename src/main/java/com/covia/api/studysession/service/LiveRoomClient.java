package com.covia.api.studysession.service;

import com.covia.api.studysession.error.SessionErrorCode;
import io.livekit.server.RoomServiceClient;
import io.livekit.server.okhttp.OkHttpFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import retrofit2.Call;
import retrofit2.Response;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class LiveRoomClient {
    private final RoomServiceClient client;

    public LiveRoomClient(@Value("${app.livekit.url}") String serverUrl,
                          @Value("${app.livekit.api-key}") String apiKey,
                          @Value("${app.livekit.api-secret}") String apiSecret) {
        // SDK 인터셉터가 연결·읽기·쓰기 제한 시간을 덮어쓰므로 요청 전체에 제한을 둔다.
        this.client = serverUrl.isBlank() || apiKey.isBlank() || apiSecret.isBlank()
                ? null : RoomServiceClient.createClient(serverUrl, apiKey, apiSecret,
                        new OkHttpFactory(false, builder -> builder.callTimeout(3, TimeUnit.SECONDS)));
    }

    public record Connection(long userId, UUID reservationId) {
        private String identity() {
            return LiveKitNames.identity(userId, reservationId);
        }
    }

    public boolean isConfigured() {
        return client != null;
    }

    private RoomServiceClient requireClient() {
        if (client == null) {
            throw SessionErrorCode.LIVE_UNAVAILABLE.failure();
        }
        return client;
    }

    public List<Connection> listConnections(long sessionId) {
        var response = execute(requireClient().listParticipants(LiveKitNames.roomName(sessionId)));
        if (response.code() == 404) {
            return List.of();
        }
        var participants = response.body();
        if (participants == null) {
            throw new IllegalStateException("LiveKit 참가자 목록 응답에 본문이 없습니다.");
        }
        return participants.stream()
                .map(participant -> LiveKitNames.parseConnection(participant.getIdentity()))
                .filter(Objects::nonNull)
                .toList();
    }

    public void remove(long sessionId, Connection connection) {
        execute(requireClient().removeParticipant(LiveKitNames.roomName(sessionId), connection.identity()));
    }

    public void disconnect(long sessionId, Connection connection, String participantSid) {
        var response = execute(requireClient().getParticipant(LiveKitNames.roomName(sessionId), connection.identity()));
        if (response.code() == 404) {
            return;
        }
        var participant = response.body();
        if (participant == null || participant.getSid().isBlank()) {
            throw new IllegalStateException("LiveKit 참가자 조회 응답에 연결 ID가 없습니다.");
        }
        if (participant.getSid().equals(participantSid)) {
            remove(sessionId, connection);
        }
    }

    public void deleteRoom(long sessionId) {
        execute(requireClient().deleteRoom(LiveKitNames.roomName(sessionId)));
    }

    private static <T> Response<T> execute(Call<T> request) {
        try {
            var response = request.execute();
            if (response.isSuccessful()) {
                return response;
            }
            try (var error = response.errorBody()) {
                if (response.code() == 404 && isNotFound(error.string())) {
                    return response;
                }
            }
            throw new IllegalStateException("LiveKit 요청 실패: HTTP " + response.code());
        } catch (IOException e) {
            throw new UncheckedIOException("LiveKit 요청 실패", e);
        }
    }

    private static boolean isNotFound(String body) {
        try {
            return "not_found".equals(JsonMapper.shared().readTree(body).path("code").stringValue(null));
        } catch (JacksonException e) {
            return false;
        }
    }
}
