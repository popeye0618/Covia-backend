package com.covia.api.auth.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record WithdrawalIn(

        @NotBlank(message = "현재 비밀번호를 입력해주세요.")
        @Size(max = 72, message = "비밀번호는 72자 이하여야 합니다.")
        String password,

        @NotNull(message = "조직 워크스페이스 처리 목록을 전달해주세요.")
        @Valid
        List<@NotNull(message = "워크스페이스 처리 항목은 null일 수 없습니다.") OrganizationWorkspaceDecisionIn> organizationWorkspaces
) {
}