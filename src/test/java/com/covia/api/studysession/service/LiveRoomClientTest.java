package com.covia.api.studysession.service;

import com.covia.api.studysession.LiveTokenVerifier;
import com.covia.api.studysession.service.LiveRoomClient.Connection;
import com.covia.api.studysession.service.LiveRoomClient.Participant;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import livekit.LivekitModels;
import livekit.LivekitModels.ParticipantInfo.State;
import livekit.LivekitRoom;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
    private static final String LIST = "ListParticipants";
    private static final String ROOMS = "ListRooms";
    private static final String LOOKUP = "GetParticipant";
    private static final String REMOVAL = "RemoveParticipant";
    private static final String DELETION = "DeleteRoom";
    private static final String SID = "PA_CYMyxsdk7oaa";
    private static final long JOINED_AT_MS = 1_797_987_854_195L;
    private static final List<String> REQUESTS = List.of(LIST, ROOMS, LOOKUP, REMOVAL, DELETION);
    private static final Connection CONNECTION = new Connection(11, UUID.randomUUID());
    private static final Connection SAME_MEMBER = new Connection(11, UUID.randomUUID());
    private static final Connection OTHER_MEMBER = new Connection(12, UUID.randomUUID());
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

    /** 방 session-33에 CONNECTION이 SID로 접속해 있는 LiveKit이다. */
    private final Map<String, Reply> replies = new ConcurrentHashMap<>(
            Map.of(LIST, OK, ROOMS, OK, LOOKUP, OK, REMOVAL, OK, DELETION, OK));
    private final List<String> participants = new CopyOnWriteArrayList<>(List.of(identity(CONNECTION)));
    /** 따로 정하지 않은 참가자는 ACTIVE다. */
    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final List<String> roomNames = new CopyOnWriteArrayList<>();
    private final List<String> removed = new CopyOnWriteArrayList<>();
    /** 내보내기 요청이 보낸 revoke_token_ts. 보내지 않으면 0이다. */
    private final List<Long> revokedUntil = new CopyOnWriteArrayList<>();
    private final List<String> deletedRooms = new CopyOnWriteArrayList<>();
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
        client.disconnect(33, CONNECTION, SID);

        assertThat(removed).containsExactly("session-33/member-11-" + CONNECTION.reservationId());
        for (var authorization : authorizations) {
            assertThat(LiveTokenVerifier.verify(authorization.substring("Bearer ".length()), SECRET))
                    .containsEntry("iss", KEY);
        }
    }

    @Test
    void newerConnectionOfTheSameReservationIsKept() {
        client.disconnect(33, CONNECTION, "PA_olderConnection");

        assertThat(removed).isEmpty();
    }

    @Test
    void participantWhoAlreadyLeftNeedsNoRemoval() {
        replies.put(LOOKUP, NOT_FOUND);

        client.disconnect(33, CONNECTION, SID);

        assertThat(removed).isEmpty();
    }

    @Test
    void participantWhoLeavesBeforeTheRemovalIsNotAnError() {
        replies.put(REMOVAL, NOT_FOUND);

        assertThatCode(() -> client.disconnect(33, CONNECTION, SID)).doesNotThrowAnyException();
        assertThatCode(() -> client.remove(33, CONNECTION)).doesNotThrowAnyException();
    }

    static Stream<Arguments> otherNotFoundReplies() {
        return REQUESTS.stream().flatMap(request -> Stream.of(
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
    @FieldSource("REQUESTS")
    void failureResponseIsReported(String request) {
        for (int status : List.of(401, 500)) {
            replies.put(request, new Reply(status, "{\"code\":\"error\",\"msg\":\"test\"}"));
            assertThatThrownBy(commandUsing(request)).isInstanceOf(Exception.class);
        }
        assertThat(removed).isEmpty();
    }

    @Test
    void failureToRemoveTheCurrentConnectionIsReported() {
        replies.put(REMOVAL, new Reply(500, "{\"code\":\"internal\",\"msg\":\"test\"}"));

        assertThatThrownBy(() -> client.disconnect(33, CONNECTION, SID)).isInstanceOf(Exception.class);
    }

    @Test
    void unreachableServerIsReportedWithItsCause() {
        liveKit.stop(0);

        assertThatThrownBy(() -> client.listConnections(33)).hasRootCauseInstanceOf(ConnectException.class);
    }

    @ParameterizedTest
    @CsvSource({LIST + "," + SILENT, ROOMS + "," + SILENT, LOOKUP + "," + SILENT, REMOVAL + "," + SILENT, DELETION + "," + SILENT, LOOKUP + "," + ENDLESS})
    void requestWithoutACompleteResponseIsAbandonedAsATimeout(String request, int behavior) {
        replies.put(request, new Reply(behavior, null));

        // 제한 시간은 3초다. HTTP 클라이언트의 기본값 10초에 기대는 구현과 구분한다.
        assertTimeoutPreemptively(Duration.ofSeconds(8), () ->
                assertThatThrownBy(commandUsing(request)).hasStackTraceContaining("InterruptedIOException: timeout"));
    }

    @Test
    void connectionsOfEveryMemberInTheRoomAreListed() {
        participants.addAll(List.of(identity(SAME_MEMBER), identity(OTHER_MEMBER)));

        assertThat(client.listConnections(33)).containsExactlyInAnyOrder(CONNECTION, SAME_MEMBER, OTHER_MEMBER);
    }

    @Test
    void participantsWithOtherIdentitiesAreNotListed() {
        participants.addAll(0, List.of("member-11", "member-11-R5", "member-11-1-1-1-1-1",
                "guest-11-" + CONNECTION.reservationId(), ""));

        assertThat(client.listConnections(33)).containsExactly(CONNECTION);
    }

    /** 참가자가 없으면 protobuf 본문의 길이가 0이다. 본문이 없는 204와 다르다. */
    @Test
    void emptyRoomHasNoConnections() {
        participants.clear();

        assertThat(client.listConnections(33)).isEmpty();
    }

    @Test
    void missingRoomHasNoConnections() {
        assertThat(client.listConnections(34)).isEmpty();
    }

    /** 접속 여부를 알 수 없는 응답이다. 이미 나간 것으로 보면 자격 없는 연결이 남는다. */
    @Test
    void successWithoutAnAnswerIsReported() {
        replies.put(LIST, NO_CONTENT);
        assertThatThrownBy(() -> client.listConnections(33)).isInstanceOf(Exception.class);

        for (var reply : List.of(NO_CONTENT, new Reply(WITHOUT_SID, null))) {
            replies.put(LOOKUP, reply);
            assertThatThrownBy(() -> client.disconnect(33, CONNECTION, SID)).isInstanceOf(Exception.class);
        }
        assertThat(removed).isEmpty();
    }

    /** 아직 접속 중인 참가자는 목록에 있지만 ACTIVE와 구분하고, 이미 끊긴 참가자는 없는 것으로 본다. */
    @Test
    void participantsAreListedWithTheirConnectionAndWhetherTheyAreActive() {
        var disconnected = new Connection(13, UUID.randomUUID());
        var joining = new Connection(14, UUID.randomUUID());
        participants.addAll(List.of(identity(OTHER_MEMBER), identity(disconnected), identity(joining), "guest-11"));
        states.putAll(Map.of(identity(OTHER_MEMBER), State.JOINED, identity(disconnected), State.DISCONNECTED,
                identity(joining), State.JOINING));

        assertThat(client.listParticipants(33)).containsExactlyInAnyOrder(
                new Participant(CONNECTION, SID, JOINED_AT_MS, true),
                new Participant(OTHER_MEMBER, SID, JOINED_AT_MS, false),
                new Participant(joining, SID, JOINED_AT_MS, false));
        assertThat(client.listConnections(33)).as("끊기 작업은 상태와 관계없이 모두 확인한다")
                .containsExactlyInAnyOrder(CONNECTION, OTHER_MEMBER, disconnected, joining);
    }

    @Test
    void emptyOrMissingRoomHasNoParticipants() {
        participants.clear();

        assertThat(client.listParticipants(33)).isEmpty();
        assertThat(client.listParticipants(34)).isEmpty();
    }

    /** 빈 목록으로 보면 접속해 있는 회원의 자리를 비우게 된다. */
    @Test
    void participantsThatCannotBeListedAreReported() {
        for (var reply : List.of(NO_CONTENT, new Reply(500, "{\"code\":\"internal\",\"msg\":\"test\"}"),
                new Reply(404, "{\"code\":\"bad_route\",\"msg\":\"route not_found\"}"))) {
            replies.put(LIST, reply);
            assertThatThrownBy(() -> client.listParticipants(33)).isInstanceOf(Exception.class);
        }
    }

    @Test
    void onlyRoomsOfSessionsAreListed() {
        assertThat(client.listSessionIds()).isEmpty();

        roomNames.addAll(List.of("lobby", "session-33", "session-", "session-33a", "session-034", "session-0",
                "session-99999999999999999999", "my-session-35", "session-36"));

        assertThat(client.listSessionIds()).containsExactlyInAnyOrder(33L, 36L);
    }

    /** 목록 조회에는 없는 대상이라는 뜻이 없으므로 not_found도 실패다. */
    @Test
    void roomsThatCannotBeListedAreReported() {
        for (var reply : List.of(NO_CONTENT, NOT_FOUND)) {
            replies.put(ROOMS, reply);
            assertThatThrownBy(() -> client.listSessionIds()).isInstanceOf(Exception.class);
        }
    }

    @Test
    void onlyTheConnectionOfTheReservationIsRemoved() {
        client.remove(33, SAME_MEMBER);

        assertThat(removed).containsExactly("session-33/" + identity(SAME_MEMBER));
    }

    /**
     * LiveKit이 접속 중에 새로 준 토큰까지 무효로 만든다. LiveKit은 자기 시각과 60초 넘게 다른 값을 거절하므로
     * 30초 뒤로 정하면 초 단위 반올림과 요청 지연을 빼도 두 서버의 시계가 앞뒤로 25초까지 어긋나도 된다.
     */
    @ParameterizedTest
    @ValueSource(strings = {REMOVAL, LOOKUP})
    void removalRevokesTokensIssuedUntilThirtySecondsLater(String request) throws Throwable {
        long before = Instant.now().getEpochSecond();
        commandUsing(request).call();
        long after = Instant.now().getEpochSecond();

        assertThat(removed).containsExactly("session-33/" + identity(CONNECTION));
        assertThat(revokedUntil).singleElement().satisfies(until ->
                assertThat(until).as("epoch 초").isBetween(before + 30, after + 30));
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

    private static String identity(Connection connection) {
        return "member-" + connection.userId() + "-" + connection.reservationId();
    }

    /** 해당 LiveKit 요청을 보내게 되는 명령이다. */
    private ThrowingCallable commandUsing(String request) {
        return switch (request) {
            case LIST -> () -> client.listConnections(33);
            case ROOMS -> () -> client.listSessionIds();
            case LOOKUP -> () -> client.disconnect(33, CONNECTION, SID);
            case REMOVAL -> () -> client.remove(33, CONNECTION);
            default -> () -> client.deleteRoom(33);
        };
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
                        LivekitModels.ParticipantInfo.newBuilder().setIdentity(identity(CONNECTION)).build().toByteArray());
            } else if (reply.status() != 200) {
                send(exchange, reply.status(), "application/json", reply.body().getBytes());
            } else if (request.equals(DELETION)) {
                deletedRooms.add(LivekitRoom.DeleteRoomRequest.parseFrom(body).getRoom());
                send(exchange, 200, "application/protobuf", new byte[0]);
            } else if (request.equals(LIST)) {
                if (!LivekitRoom.ListParticipantsRequest.parseFrom(body).getRoom().equals("session-33")) {
                    send(exchange, NOT_FOUND.status(), "application/json", NOT_FOUND.body().getBytes());
                    return;
                }
                var list = LivekitRoom.ListParticipantsResponse.newBuilder();
                participants.forEach(identity -> list.addParticipants(LivekitModels.ParticipantInfo.newBuilder()
                        .setSid(SID).setIdentity(identity).setState(states.getOrDefault(identity, State.ACTIVE))
                        .setJoinedAt(JOINED_AT_MS / 1000).setJoinedAtMs(JOINED_AT_MS)));
                send(exchange, 200, "application/protobuf", list.build().toByteArray());
            } else if (request.equals(ROOMS)) {
                var list = LivekitRoom.ListRoomsResponse.newBuilder();
                roomNames.forEach(name -> list.addRooms(LivekitModels.Room.newBuilder().setName(name)));
                send(exchange, 200, "application/protobuf", list.build().toByteArray());
            } else if (request.equals(LOOKUP)) {
                var target = LivekitRoom.RoomParticipantIdentity.parseFrom(body);
                if (!target.getRoom().equals("session-33") || !participants.contains(target.getIdentity())) {
                    send(exchange, NOT_FOUND.status(), "application/json", NOT_FOUND.body().getBytes());
                    return;
                }
                send(exchange, 200, "application/protobuf", LivekitModels.ParticipantInfo.newBuilder()
                        .setSid(SID).setIdentity(target.getIdentity()).build().toByteArray());
            } else {
                var target = LivekitRoom.RoomParticipantIdentity.parseFrom(body);
                removed.add(target.getRoom() + "/" + target.getIdentity());
                revokedUntil.add(target.getRevokeTokenTs());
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
