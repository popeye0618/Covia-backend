package com.covia.api.studysession.service;

import com.covia.api.studysession.error.SessionErrorCode;
import io.livekit.server.RoomServiceClient;
import io.livekit.server.okhttp.OkHttpFactory;
import livekit.LivekitModels.ParticipantInfo;
import livekit.LivekitModels.ParticipantInfo.State;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import retrofit2.Call;
import retrofit2.Response;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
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

    public record Participant(Connection connection, String sid, long joinedAtMs, boolean active) {}

    public boolean isConfigured() {
        return client != null;
    }

    private RoomServiceClient requireClient() {
        if (client == null) {
            throw SessionErrorCode.LIVE_UNAVAILABLE.failure();
        }
        return client;
    }

    public List<Long> listSessionIds() {
        var response = execute(requireClient().listRooms());
        var rooms = response.body();
        if (!response.isSuccessful() || rooms == null) {
            throw new IllegalStateException("LiveKit 방 목록 조회 실패: HTTP " + response.code());
        }
        return rooms.stream()
                .map(room -> LiveKitNames.parseSessionId(room.getName()))
                .filter(Objects::nonNull)
                .toList();
    }

    public List<Participant> listParticipants(long sessionId) {
        var result = new ArrayList<Participant>();
        for (var participant : participants(sessionId)) {
            var connection = LiveKitNames.parseConnection(participant.getIdentity());
            if (connection != null && participant.getState() != State.DISCONNECTED) {
                result.add(new Participant(connection, participant.getSid(), participant.getJoinedAtMs(),
                        participant.getState() == State.ACTIVE));
            }
        }
        return result;
    }

    public List<Connection> listConnections(long sessionId) {
        return participants(sessionId).stream()
                .map(participant -> LiveKitNames.parseConnection(participant.getIdentity()))
                .filter(Objects::nonNull)
                .toList();
    }

    private List<ParticipantInfo> participants(long sessionId) {
        var response = execute(requireClient().listParticipants(LiveKitNames.roomName(sessionId)));
        if (response.code() == 404) {
            return List.of();
        }
        var participants = response.body();
        if (participants == null) {
            throw new IllegalStateException("LiveKit 참가자 목록 응답에 본문이 없습니다.");
        }
        return participants;
    }

    public void remove(long sessionId, Connection connection) {
        // LiveKit은 60초 넘게 차이 나는 값을 거절하고, 초 단위로 이 값보다 먼저 발급된 토큰만 막는다.
        // 반올림과 요청 지연을 빼도 양쪽 시계가 앞뒤로 25초까지 어긋나도 된다.
        long revokeTokenTs = Instant.now().plusSeconds(30).getEpochSecond();
        execute(requireClient().removeParticipant(LiveKitNames.roomName(sessionId), connection.identity(), revokeTokenTs));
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
