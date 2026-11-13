package com.covia.api.user.api.withdrawal;

import java.time.LocalDateTime;
import java.util.List;

public record WithdrawalContext(
        Long userId,
        LocalDateTime withdrawnAt,
        List<OrganizationWorkspaceDecision> organizationWorkspaces
) {
    public WithdrawalContext {
        organizationWorkspaces = List.copyOf(organizationWorkspaces);
    }
}
