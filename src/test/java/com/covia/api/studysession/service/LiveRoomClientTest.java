package com.covia.api.studysession.service;

import com.covia.api.studysession.LiveTokenVerifier;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import livekit.LivekitModels;
import livekit.LivekitRoom;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class LiveRoomClientTest {
    private static final String KEY = "test-only-api-key";
    private static final String SECRET = "test-only-api-secret-that-is-not-used-anywhere-else";
    private static final String LOOKUP = "GetParticipant";
    private static final String REMOVAL = "RemoveParticipant";
    private static final String DELETION = "DeleteRoom";
    private static final String SID = "PA_CYMyxsdk7oaa";
    private static final int SILENT = -1;
    private static final int ENDLESS = -2;
    private static final int WITHOUT_SID = -3;
    private static final Reply OK = new Reply(200, null);
    private static final Reply NOT_FOUND = new Reply(404,
            "{\"code\":\"not_found\",\"msg\":\"participant does not exist\"}");
    private static final Reply NO_CONTENT = new Reply(204, "");

    /** 오류 응답은 상태와 본문을 그대로 보내고, 200이면 요청에 맞는 정상 응답을 보낸다. */
    private record Reply(int status, String body) {
    }

    /** 방 session-33에 member-11이 SID로 접속해 있는 LiveKit이다. */
    private final Map<String, Reply> replies = new ConcurrentHashMap<>(
            Map.of(LOOKUP, OK, REMOVAL, OK, DELETION, OK));
    private final List<String> removed = new CopyOnWriteArrayList<>();
    private final List<String> deletedRooms = new CopyOnWriteArrayList<>();
    private volatile String metadata = "";
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private final CountDownLatch finished = new CountDownLatch(1);
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private HttpServer liveKit;
    private LiveRoomClient client;

    @BeforeEach
    void startLiveKit() throws IOException {
        liveKit = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        liveKit.setExecutor(workers);
        liveKit.createContext("/twirp/livekit.RoomService/", this::reply);
        liveKit.start();
        client = new LiveRoomClient("ws://127.0.0.1:" + liveKit.getAddress().getPort(), KEY, SECRET);
    }

    @AfterEach
    void stopLiveKit() {
        finished.countDown();
        liveKit.stop(0);
        workers.close();
    }

    @Test
    void currentConnectionIsRemovedWithRequestsSignedByTheApiKey() throws Exception {
        client.disconnect(33, 11, SID);

        assertThat(removed).containsExactly("session-33/member-11");
        for (var authorization : authorizations) {
            assertThat(LiveTokenVerifier.verify(authorization.substring("Bearer ".length()), SECRET))
                    .containsEntry("iss", KEY);
        }
    }

    @Test
    void newerConnectionOfTheSameMemberIsKept() {
        client.disconnect(33, 11, "PA_olderConnection");

        assertThat(removed).isEmpty();
    }

    @Test
    void participantWhoAlreadyLeftNeedsNoRemoval() {
        replies.put(LOOKUP, NOT_FOUND);

        client.disconnect(33, 11, SID);

        assertThat(removed).isEmpty();
    }

    @Test
    void participantWhoLeavesBeforeTheRemovalIsNotAnError() {
        replies.put(REMOVAL, NOT_FOUND);

        assertThatCode(() -> client.disconnect(33, 11, SID)).doesNotThrowAnyException();
    }

    static Stream<Arguments> otherNotFoundReplies() {
        return Stream.of(LOOKUP, REMOVAL, DELETION).flatMap(request -> Stream.of(
                "{\"code\":\"bad_route\",\"msg\":\"route not_found\"}", "404 page not found", "")
                .map(body -> Arguments.of(request, body)));
    }

    /** 주소가 잘못되어도 404다. 이미 나간 참가자나 없는 방으로 보면 자격 없는 연결이 남는다. */
    @ParameterizedTest
    @MethodSource("otherNotFoundReplies")
    void notFoundForAnyOtherReasonIsReported(String request, String body) {
        replies.put(request, new Reply(404, body));

        assertThatThrownBy(commandUsing(request)).isInstanceOf(Exception.class);
        assertThat(removed).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({LOOKUP + ",401", LOOKUP + ",500", REMOVAL + ",401", REMOVAL + ",500",
            DELETION + ",401", DELETION + ",500"})
    void failureResponseIsReported(String request, int status) {
        replies.put(request, new Reply(status, "{\"code\":\"error\",\"msg\":\"test\"}"));

        assertThatThrownBy(commandUsing(request)).isInstanceOf(Exception.class);
        assertThat(removed).isEmpty();
    }

    @Test
    void unreachableServerIsReportedWithItsCause() {
        liveKit.stop(0);

        assertThatThrownBy(() -> client.disconnect(33, 11, SID)).hasRootCauseInstanceOf(ConnectException.class);
    }

    @ParameterizedTest
    @CsvSource({LOOKUP + "," + SILENT, REMOVAL + "," + SILENT, DELETION + "," + SILENT, LOOKUP + "," + ENDLESS})
    void requestWithoutACompleteResponseIsAbandonedAsATimeout(String request, int behavior) {
        replies.put(request, new Reply(behavior, null));

        // 제한 시간은 3초다. HTTP 클라이언트의 기본값 10초에 기대는 구현과 구분한다.
        assertTimeoutPreemptively(Duration.ofSeconds(8), () ->
                assertThatThrownBy(commandUsing(request)).hasStackTraceContaining("InterruptedIOException: timeout"));
    }

    /** metadata는 원문 그대로다. 예약 ID인지는 호출한 쪽이 판단한다. */
    @ParameterizedTest
    @ValueSource(strings = {"6f1c2b9e-3d1f-4c55-9a53-0b8f5d2c7a10", "R5", ""})
    void currentConnectionIsFoundWithItsMetadata(String value) {
        metadata = value;

        assertThat(client.findConnection(33, 11)).contains(new LiveRoomClient.Connection(SID, value));
    }

    @Test
    void memberWhoIsNotInTheRoomHasNoConnection() {
        assertThat(client.findConnection(33, 12)).isEmpty();
    }

    static List<Reply> lookupsWithoutAnAnswer() {
        return List.of(NO_CONTENT, new Reply(WITHOUT_SID, null), new Reply(404, "404 page not found"), new Reply(500, ""));
    }

    /** 접속 여부를 알 수 없는 응답이다. 이미 나간 것으로 보면 자격 없는 연결이 남는다. */
    @ParameterizedTest
    @MethodSource("lookupsWithoutAnAnswer")
    void lookupThatDoesNotTellWhetherTheMemberIsConnectedIsReported(Reply reply) {
        replies.put(LOOKUP, reply);

        assertThatThrownBy(() -> client.findConnection(33, 11)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> client.disconnect(33, 11, SID)).isInstanceOf(Exception.class);
        assertThat(removed).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {REMOVAL, DELETION})
    void successfulCommandNeedsNoResponseBody(String request) {
        replies.put(request, NO_CONTENT);

        assertThatCode(commandUsing(request)).doesNotThrowAnyException();
    }

    @Test
    void roomOfTheSessionIsDeleted() {
        client.deleteRoom(33);

        assertThat(deletedRooms).containsExactly("session-33");
    }

    @Test
    void roomThatNoLongerExistsNeedsNoDeletion() {
        replies.put(DELETION, NOT_FOUND);

        assertThatCode(() -> client.deleteRoom(33)).doesNotThrowAnyException();
    }

    @Test
    void clientIsConfiguredOnlyWhenEverySettingIsPresent() {
        assertThat(client.isConfigured()).isTrue();
        for (var blank : List.of("", " ")) {
            assertThat(new LiveRoomClient(blank, KEY, SECRET).isConfigured()).isFalse();
            assertThat(new LiveRoomClient("ws://127.0.0.1", blank, SECRET).isConfigured()).isFalse();
            assertThat(new LiveRoomClient("ws://127.0.0.1", KEY, blank).isConfigured()).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void missingSettingsDoNotPreventStartup(String blank) {
        assertThatCode(() -> new LiveRoomClient(blank, blank, blank)).doesNotThrowAnyException();
    }

    /** 해당 LiveKit 요청을 보내게 되는 명령이다. 연결 제거는 조회한 뒤에 제거를 요청한다. */
    private ThrowingCallable commandUsing(String request) {
        return request.equals(DELETION) ? () -> client.deleteRoom(33) : () -> client.disconnect(33, 11, SID);
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            var path = exchange.getRequestURI().getPath();
            var request = path.substring(path.lastIndexOf('/') + 1);
            var body = exchange.getRequestBody().readAllBytes();
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));

            var reply = replies.getOrDefault(request, new Reply(501, ""));
            if (reply.status() == SILENT) {
                finished.await();
            } else if (reply.status() == ENDLESS) {
                sendForever(exchange);
            } else if (reply.status() == WITHOUT_SID) {
                send(exchange, 200, "application/protobuf",
                        LivekitModels.ParticipantInfo.newBuilder().setIdentity("member-11").build().toByteArray());
            } else if (reply.status() != 200) {
                send(exchange, reply.status(), "application/json", reply.body().getBytes());
            } else if (request.equals(DELETION)) {
                deletedRooms.add(LivekitRoom.DeleteRoomRequest.parseFrom(body).getRoom());
                send(exchange, 200, "application/protobuf", new byte[0]);
            } else if (request.equals(LOOKUP)) {
                var target = LivekitRoom.RoomParticipantIdentity.parseFrom(body);
                if (!target.getRoom().equals("session-33") || !target.getIdentity().equals("member-11")) {
                    send(exchange, NOT_FOUND.status(), "application/json", NOT_FOUND.body().getBytes());
                    return;
                }
                send(exchange, 200, "application/protobuf", LivekitModels.ParticipantInfo.newBuilder()
                        .setSid(SID).setIdentity(target.getIdentity()).setMetadata(metadata).build().toByteArray());
            } else {
                var target = LivekitRoom.RoomParticipantIdentity.parseFrom(body);
                removed.add(target.getRoom() + "/" + target.getIdentity());
                send(exchange, 200, "application/protobuf", new byte[0]);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private void sendForever(HttpExchange exchange) throws IOException, InterruptedException {
        exchange.getResponseHeaders().set("Content-Type", "application/protobuf");
        exchange.sendResponseHeaders(200, 0);
        // 길이 2MiB인 첫 필드를 조금씩 보내, 본문이 끝나지 않은 정상 응답으로 보이게 한다.
        exchange.getResponseBody().write(new byte[]{0x0A, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01});
        while (!finished.await(200, TimeUnit.MILLISECONDS)) {
            exchange.getResponseBody().write('A');
            exchange.getResponseBody().flush();
        }
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
    }
}
