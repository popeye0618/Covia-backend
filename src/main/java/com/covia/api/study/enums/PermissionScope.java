package com.covia.api.study.enums;

import com.fasterxml.jackson.annotation.JsonCreator;

public enum PermissionScope {
    ALL_MEMBERS, LEADER_AND_OPERATORS, LEADER_ONLY;

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static PermissionScope fromJson(String value) {
        return valueOf(value);
    }

    public boolean allows(StudyRole role) {
        return switch (this) {
            case ALL_MEMBERS -> true;
            case LEADER_AND_OPERATORS -> role == StudyRole.LEADER || role == StudyRole.OPERATOR;
            case LEADER_ONLY -> role == StudyRole.LEADER;
        };
    }
}
