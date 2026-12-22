package com.covia.api.studysession.service;

import com.covia.api.global.error.BizException;
import com.covia.api.studysession.LiveTokenVerifier;
import com.covia.api.studysession.dto.SessionJoinIn;
import com.covia.api.studysession.dto.SessionJoinOut;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.error.SessionErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LiveJoinServiceTest {
    private static final String URL = "wss://live.example.test";
    private static final String KEY = "test-only-api-key";
    private static final String SECRET = "test-only-api-secret-that-is-not-used-anywhere-else";
    private static final long USER = 11;
    private static final long STUDY = 22;
    private static final long SESSION = 33;
    private static final UUID DEVICE = UUID.randomUUID();
    private static final UUID RESERVATION = UUID.randomUUID();

    private final SessionLiveEntryService seats = mock(SessionLiveEntryService.class);
    private final LiveJoinService service = new LiveJoinService(seats, URL, KEY, SECRET);

    @Test
    void reservedSeatIsReadyUntilTheReservationExpiresRoundedDownToSeconds() throws Exception {
        var wholeSecond = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(90);
        decide(new SessionSeatDecision.Reserved(RESERVATION, wholeSecond.plusNanos(987_654_000)));

        var out = join(service);

        assertThat(out.status()).isEqualTo(SessionJoinOut.Status.READY);
        assertThat(out.reservationId()).isEqualTo(RESERVATION);
        assertThat(out.serverUrl()).isEqualTo(URL);
        assertThat(out.tokenExpiresAt()).isEqualTo(wholeSecond);
        assertThat(LiveTokenVerifier.expiry(claims(out))).isEqualTo(wholeSecond);
    }

    @Test
    void connectedSeatIsReadyWithATokenThatLastsAtMostSixtySeconds() throws Exception {
        decide(new SessionSeatDecision.Connected(RESERVATION));

        var before = Instant.now();
        var out = join(service);
        var after = Instant.now();

        assertThat(out.status()).isEqualTo(SessionJoinOut.Status.READY);
        assertThat(out.reservationId()).isEqualTo(RESERVATION);
        assertThat(out.serverUrl()).isEqualTo(URL);
        assertThat(out.tokenExpiresAt()).isAfter(before).isBeforeOrEqualTo(after.plusSeconds(60));
        assertThat(LiveTokenVerifier.expiry(claims(out))).isEqualTo(out.tokenExpiresAt());
    }

    @Test
    void switchRequiredReturnsOnlyTheCurrentReservation() {
        decide(new SessionSeatDecision.SwitchRequired(RESERVATION));

        assertThat(join(service)).isEqualTo(
                new SessionJoinOut(SessionJoinOut.Status.SWITCH_REQUIRED, RESERVATION, null, null, null));
    }

    @Test
    void tokenIdentifiesTheMemberAndReservation() throws Exception {
        decideReserved();

        assertThat(claims(join(service)))
                .containsEntry("iss", KEY)
                .containsEntry("sub", "member-" + USER)
                .containsEntry("metadata", RESERVATION.toString());
    }

    @Test
    void tokenGrantsOnlyJoiningPublishingAndSubscribingInItsRoom() throws Exception {
        decideReserved();

        var claims = claims(join(service));
        var video = grants(claims, "video");

        // LiveKit은 생략된 canPublishData를 허용으로 볼 수 있으므로 false가 명시되어야 한다.
        assertThat(video).containsEntry("canPublishData", false).containsEntry("canUpdateOwnMetadata", false);
        video.values().removeIf(Boolean.FALSE::equals);
        assertThat(video).isEqualTo(Map.of(
                "roomJoin", true, "room", "session-" + SESSION, "canPublish", true, "canSubscribe", true));
        assertThat(grants(claims, "sip")).doesNotContainValue(true);
    }

    @ParameterizedTest
    @CsvSource(value = {"null,false", "false,false", "true,true"}, nullValues = "null")
    void requestIsPassedToTheSeatDecisionWithMissingConsentAsRefusal(Boolean consent, boolean expected) {
        decide(new SessionSeatDecision.SwitchRequired(RESERVATION));
        var confirmed = UUID.randomUUID();

        service.join(USER, STUDY, SESSION, new SessionJoinIn(DEVICE, consent, confirmed));

        verify(seats).join(USER, STUDY, SESSION, expected, DEVICE, confirmed);
    }

    @ParameterizedTest
    @CsvSource({
            "''," + KEY + "," + SECRET, URL + ",''," + SECRET, URL + "," + KEY + ",''",
            "' '," + KEY + "," + SECRET, URL + ",' '," + SECRET, URL + "," + KEY + ",' '"
    })
    void anyMissingSettingMakesLiveEntryUnavailable(String url, String key, String secret) {
        decideReserved();
        var unconfigured = new LiveJoinService(seats, url, key, secret);

        assertFails(unconfigured, SessionErrorCode.LIVE_UNAVAILABLE);
    }

    @Test
    void switchRequiredDoesNotNeedLiveSettings() {
        decide(new SessionSeatDecision.SwitchRequired(RESERVATION));

        assertThat(join(new LiveJoinService(seats, "", "", ""))).isEqualTo(
                new SessionJoinOut(SessionJoinOut.Status.SWITCH_REQUIRED, RESERVATION, null, null, null));
    }

    @Test
    void reservationWhoseRoundedExpiryHasPassedIsRejected() {
        // 내림하면 현재 초의 시작이므로, 실행 중에 초가 넘어가도 항상 현재보다 늦지 않다.
        decide(new SessionSeatDecision.Reserved(RESERVATION,
                Instant.now().truncatedTo(ChronoUnit.SECONDS).plusMillis(999)));

        assertFails(service, SessionErrorCode.RESERVATION_EXPIRED);
    }

    @Test
    void alreadyExpiredReservationIsRejected() {
        decide(new SessionSeatDecision.Reserved(RESERVATION, Instant.now().minusSeconds(30)));

        assertFails(service, SessionErrorCode.RESERVATION_EXPIRED);
    }

    private void decide(SessionSeatDecision decision) {
        when(seats.join(anyLong(), anyLong(), anyLong(), anyBoolean(), any(), any())).thenReturn(decision);
    }

    private void decideReserved() {
        decide(new SessionSeatDecision.Reserved(RESERVATION, Instant.now().plusSeconds(90)));
    }

    private static SessionJoinOut join(LiveJoinService target) {
        return target.join(USER, STUDY, SESSION, new SessionJoinIn(DEVICE, false, null));
    }

    private static void assertFails(LiveJoinService target, SessionErrorCode code) {
        assertThatThrownBy(() -> join(target)).isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }

    private static Map<String, Object> claims(SessionJoinOut out) throws Exception {
        return LiveTokenVerifier.verify(out.participantToken(), SECRET);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> grants(Map<String, Object> claims, String name) {
        return new HashMap<>((Map<String, Object>) claims.getOrDefault(name, Map.of()));
    }
}
