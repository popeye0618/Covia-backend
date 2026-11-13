package com.covia.api.auth.dto;

import com.covia.api.user.api.withdrawal.OrganizationWorkspaceAction;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record OrganizationWorkspaceDecisionIn(

        @NotNull(message = "워크스페이스 ID가 필요합니다.")
        @Positive(message = "워크스페이스 ID는 양수여야 합니다.")
        Long workspaceId,

        @NotNull(message = "워크스페이스 처리 방식을 선택해주세요.")
        OrganizationWorkspaceAction action,

        @Positive(message = "승계받을 사용자 ID는 양수여야 합니다.")
        Long newOwnerUserId
) {
}