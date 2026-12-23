package com.covia.api.studysession.service;

import com.covia.api.studysession.dto.SessionJoinIn;
import com.covia.api.studysession.dto.SessionJoinOut;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.error.SessionErrorCode;
import io.livekit.server.AccessToken;
import io.livekit.server.CanPublish;
import io.livekit.server.CanPublishData;
import io.livekit.server.CanSubscribe;
import io.livekit.server.CanUpdateOwnMetadata;
import io.livekit.server.RoomJoin;
import io.livekit.server.RoomName;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.UUID;

@Service
public class LiveJoinService {
    private final SessionLiveEntryService seats;
    private final String serverUrl;
    private final String apiKey;
    private final String apiSecret;

    public LiveJoinService(SessionLiveEntryService seats,
                           @Value("${app.livekit.url}") String serverUrl,
                           @Value("${app.livekit.api-key}") String apiKey,
                           @Value("${app.livekit.api-secret}") String apiSecret) {
        this.seats = seats;
        this.serverUrl = serverUrl;
        this.apiKey = apiKey;
        this.apiSecret = apiSecret;
    }

    @Transactional
    public SessionJoinOut join(long userId, long studyId, long sessionId, SessionJoinIn input) {
        var decision = seats.join(userId, studyId, sessionId, Boolean.TRUE.equals(input.recordingConsent()),
                input.deviceId(), input.confirmedReservationId());
        return switch (decision) {
            case SessionSeatDecision.SwitchRequired(var currentId) ->
                    new SessionJoinOut(SessionJoinOut.Status.SWITCH_REQUIRED, currentId, null, null, null);
            case SessionSeatDecision.Reserved(var id, var expiresAt) -> ready(userId, sessionId, id, expiresAt);
            case SessionSeatDecision.Connected(var id) -> ready(userId, sessionId, id, Instant.now().plusSeconds(60));
        };
    }

    private SessionJoinOut ready(long userId, long sessionId, UUID reservationId, Instant expiresAt) {
        var tokenExpiresAt = expiresAt.truncatedTo(ChronoUnit.SECONDS);
        if (!tokenExpiresAt.isAfter(Instant.now())) {
            throw SessionErrorCode.RESERVATION_EXPIRED.failure();
        }
        if (serverUrl.isBlank() || apiKey.isBlank() || apiSecret.isBlank()) {
            throw SessionErrorCode.LIVE_UNAVAILABLE.failure();
        }

        var token = new AccessToken(apiKey, apiSecret);
        token.setIdentity(LiveKitNames.identity(userId));
        token.setMetadata(reservationId.toString());
        token.setExpiration(Date.from(tokenExpiresAt));
        token.addGrants(new RoomJoin(true), new RoomName(LiveKitNames.roomName(sessionId)),
                new CanPublish(true), new CanSubscribe(true),
                new CanPublishData(false), new CanUpdateOwnMetadata(false));
        return new SessionJoinOut(SessionJoinOut.Status.READY, reservationId, serverUrl, token.toJwt(), tokenExpiresAt);
    }
}
