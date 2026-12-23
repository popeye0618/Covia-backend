package com.covia.api.studysession.service;

final class LiveKitNames {
    private static final String ROOM_PREFIX = "session-";
    private static final String IDENTITY_PREFIX = "member-";

    private LiveKitNames() {
    }

    static String roomName(long sessionId) {
        return ROOM_PREFIX + sessionId;
    }

    static String identity(long userId) {
        return IDENTITY_PREFIX + userId;
    }

    static Long parseSessionId(String roomName) {
        return parseId(roomName, ROOM_PREFIX);
    }

    static Long parseUserId(String identity) {
        return parseId(identity, IDENTITY_PREFIX);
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
