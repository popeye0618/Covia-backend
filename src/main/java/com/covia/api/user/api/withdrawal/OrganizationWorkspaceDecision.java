package com.covia.api.user.api.withdrawal;

public record OrganizationWorkspaceDecision(
        Long workspaceId,
        OrganizationWorkspaceAction action,
        Long newOwnerUserId
) {
}
