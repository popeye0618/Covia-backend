package com.covia.api.studysession.service;

import com.covia.api.studysession.error.SessionErrorCode;
import io.livekit.server.RoomServiceClient;
import io.livekit.server.okhttp.OkHttpFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import retrofit2.Call;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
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

    public void disconnect(long sessionId, long userId, String participantSid) {
        if (client == null) {
            throw SessionErrorCode.LIVE_UNAVAILABLE.failure();
        }
        String room = LiveKitNames.roomName(sessionId);
        String identity = LiveKitNames.identity(userId);
        var current = execute(client.getParticipant(room, identity));
        if (current != null && !participantSid.isBlank() && participantSid.equals(current.getSid())) {
            execute(client.removeParticipant(room, identity));
        }
    }

    private static <T> T execute(Call<T> request) {
        try {
            var response = request.execute();
            if (response.isSuccessful()) {
                return response.body();
            }
            try (var error = response.errorBody()) {
                if (response.code() == 404 && isNotFound(error.string())) {
                    return null;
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
