package com.covia.api.study.dto;

import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.enums.PermissionScope;
import com.covia.api.study.enums.StudyAction;
import com.covia.api.study.enums.StudyRole;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public record StudyOut(
        Long id,
        String publicId,
        String title,
        String purpose,
        String description,
        Long leaderUserId,
        StudyRole myRole,
        Map<StudyAction, PermissionScope> permissions,
        Set<StudyAction> allowedActions,
        LocalDateTime createdAt
) {
    public static StudyOut from(StudyMember member) {
        var study = member.getStudy();
        var role = member.effectiveRole();
        var actions = EnumSet.noneOf(StudyAction.class);

        study.getPermissions().forEach((action, scope) -> {
            if (scope.allows(role)) {
                actions.add(action);
            }
        });

        return new StudyOut(
                study.getId(),
                study.getPublicId(),
                study.getTitle(),
                study.getPurpose(),
                study.getDescription(),
                study.getLeaderUserId(),
                role,
                Map.copyOf(study.getPermissions()),
                actions,
                study.getCreatedAt()
        );
    }
}