package com.covia.api.study.enums;

import com.covia.api.global.error.BizException;
import com.covia.api.study.error.StudyErrorCode;

import java.util.EnumMap;
import java.util.Map;

import static com.covia.api.study.enums.PermissionScope.ALL_MEMBERS;
import static com.covia.api.study.enums.PermissionScope.LEADER_ONLY;

public enum StudyAction {
    CREATE_SESSION(ALL_MEMBERS),
    EDIT_SESSION(ALL_MEMBERS),
    START_SESSION(ALL_MEMBERS),
    END_SESSION(ALL_MEMBERS),
    SET_COMMON_TASK(ALL_MEMBERS),
    ASSIGN_PERSONAL_TASK(ALL_MEMBERS),
    REMOVE_STUDY_MEMBER(LEADER_ONLY),
    REMOVE_VIDEO_PARTICIPANT(LEADER_ONLY);

    private final PermissionScope defaultScope;

    StudyAction(PermissionScope defaultScope) {
        this.defaultScope = defaultScope;
    }

    public static Map<StudyAction, PermissionScope> initialPermissions(Map<StudyAction, PermissionScope> overrides) {
        var result = new EnumMap<StudyAction, PermissionScope>(StudyAction.class);
        for (StudyAction action : values()) {
            result.put(action, action.defaultScope);
        }
        if (overrides != null) {
            validatePermissions(overrides);
            result.putAll(overrides);
        }
        return result;
    }

    public static void validatePermissions(Map<StudyAction, PermissionScope> permissions) {
        permissions.forEach((action, scope) -> {
            if (action == null || scope == null || (action.defaultScope == LEADER_ONLY && scope == ALL_MEMBERS)) {
                throw new BizException(StudyErrorCode.INVALID_PERMISSION);
            }
        });
    }
}
