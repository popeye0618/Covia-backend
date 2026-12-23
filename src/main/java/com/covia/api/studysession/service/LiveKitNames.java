package com.covia.api.studysession.service;

import com.covia.api.studysession.service.LiveRoomClient.Connection;

import java.util.UUID;

final class LiveKitNames {
    private static final String ROOM_PREFIX = "session-";
    private static final String IDENTITY_PREFIX = "member-";

    private LiveKitNames() {
    }

    static String roomName(long sessionId) {
        return ROOM_PREFIX + sessionId;
    }

    static String identity(long userId, UUID reservationId) {
        return IDENTITY_PREFIX + userId + "-" + reservationId;
    }

    static Long parseSessionId(String roomName) {
        return parseId(roomName, ROOM_PREFIX);
    }

    static Connection parseConnection(String identity) {
        int separator = identity.indexOf('-', IDENTITY_PREFIX.length());
        if (separator < 0) {
            return null;
        }
        var userId = parseId(identity.substring(0, separator), IDENTITY_PREFIX);
        if (userId == null) {
            return null;
        }
        String text = identity.substring(separator + 1);
        try {
            // UUID.fromString은 1-1-1-1-1처럼 짧은 값도 허용한다.
            var reservationId = UUID.fromString(text);
            return reservationId.toString().equals(text) ? new Connection(userId, reservationId) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Long parseId(String value, String prefix) {
        if (!value.startsWith(prefix)) {
            return null;
        }
        try {
            long id = Long.parseLong(value, prefix.length(), value.length(), 10);
            return id > 0 && value.equals(prefix + id) ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
