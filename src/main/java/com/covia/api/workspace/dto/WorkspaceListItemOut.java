package com.covia.api.workspace.dto;

import com.covia.api.workspace.enums.WorkspaceType;

public record WorkspaceListItemOut(
        Long id,
        String name,
        WorkspaceType workspaceType,
        boolean isOwner,
        boolean closed
) {
}