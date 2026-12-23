package com.covia.api.studysession.service;

import com.covia.api.studysession.LiveTokenVerifier;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import livekit.LivekitModels;
import livekit.LivekitRoom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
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
    private static final String SID = "PA_CYMyxsdk7oaa";
    private static final int SILENT = -1;
    private static final int ENDLESS = -2;
    private static final Reply OK = new Reply(200, null);
    private static final Reply NOT_FOUND = new Reply(404,
            "{\"code\":\"not_found\",\"msg\":\"participant does not exist\"}");

    /** 오류 응답은 상태와 본문을 그대로 보내고, 200이면 요청에 맞는 정상 응답을 보낸다. */
    private record Reply(int status, String body) {
    }

    /** 방 session-33에 member-11이 SID로 접속해 있는 LiveKit이다. */
    private final Map<String, Reply> replies = new ConcurrentHashMap<>(Map.of(LOOKUP, OK, REMOVAL, OK));
    private final List<String> removed = new CopyOnWriteArrayList<>();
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
        return Stream.of(LOOKUP, REMOVAL).flatMap(request -> Stream.of(
                "{\"code\":\"bad_route\",\"msg\":\"route not_found\"}", "404 page not found", "")
                .map(body -> Arguments.of(request, body)));
    }

    /** 주소가 잘못되어도 404다. 이미 나간 참가자로 보면 자격 없는 연결이 남는다. */
    @ParameterizedTest
    @MethodSource("otherNotFoundReplies")
    void notFoundForAnyOtherReasonIsReported(String request, String body) {
        replies.put(request, new Reply(404, body));

        assertThatThrownBy(() -> client.disconnect(33, 11, SID)).isInstanceOf(Exception.class);
        assertThat(removed).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({LOOKUP + ",401", LOOKUP + ",500", REMOVAL + ",401", REMOVAL + ",500"})
    void failureResponseIsReported(String request, int status) {
        replies.put(request, new Reply(status, "{\"code\":\"error\",\"msg\":\"test\"}"));

        assertThatThrownBy(() -> client.disconnect(33, 11, SID)).isInstanceOf(Exception.class);
        assertThat(removed).isEmpty();
    }

    @Test
    void unreachableServerIsReported() {
        liveKit.stop(0);

        assertThatThrownBy(() -> client.disconnect(33, 11, SID)).isInstanceOf(Exception.class);
    }

    @ParameterizedTest
    @CsvSource({LOOKUP + "," + SILENT, REMOVAL + "," + SILENT, LOOKUP + "," + ENDLESS})
    void requestWithoutACompleteResponseIsAbandoned(String request, int behavior) {
        replies.put(request, new Reply(behavior, null));

        // 제한 시간은 3초다. HTTP 클라이언트의 기본값 10초에 기대는 구현과 구분한다.
        assertTimeoutPreemptively(Duration.ofSeconds(8), () ->
                assertThatThrownBy(() -> client.disconnect(33, 11, SID)).isInstanceOf(Exception.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void missingSettingsDoNotPreventStartup(String blank) {
        assertThatCode(() -> new LiveRoomClient(blank, blank, blank)).doesNotThrowAnyException();
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            var path = exchange.getRequestURI().getPath();
            var request = path.substring(path.lastIndexOf('/') + 1);
            var target = LivekitRoom.RoomParticipantIdentity.parseFrom(exchange.getRequestBody().readAllBytes());
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));

            var reply = replies.getOrDefault(request, new Reply(501, ""));
            if (reply.status() == SILENT) {
                finished.await();
            } else if (reply.status() == ENDLESS) {
                sendForever(exchange);
            } else if (reply.status() != 200) {
                send(exchange, reply.status(), "application/json", reply.body().getBytes());
            } else if (request.equals(LOOKUP)) {
                send(exchange, 200, "application/protobuf", LivekitModels.ParticipantInfo.newBuilder()
                        .setSid(SID).setIdentity(target.getIdentity()).build().toByteArray());
            } else {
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
