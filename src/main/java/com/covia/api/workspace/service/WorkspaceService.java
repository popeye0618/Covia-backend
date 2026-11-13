package com.covia.api.workspace.service;

import com.covia.api.workspace.dto.WorkspaceListItemOut;
import com.covia.api.workspace.entity.Workspace;
import com.covia.api.workspace.enums.WorkspaceMemberStatus;
import com.covia.api.workspace.repository.WorkspaceMemberRepository;
import com.covia.api.workspace.repository.WorkspaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional
public class WorkspaceService {

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;

    @Transactional(readOnly = true)
    public List<WorkspaceListItemOut> getMyWorkspaces(Long userId) {
        return workspaceMemberRepository.findAllWithWorkspace(userId, WorkspaceMemberStatus.ACTIVE)
                .stream()
                .map(member -> {
                    Workspace workspace = member.getWorkspace();

                    return new WorkspaceListItemOut(
                            workspace.getId(),
                            workspace.getName(),
                            workspace.getWorkspaceType(),
                            workspace.getOwnerUserId().equals(userId),
                            workspace.isClosed()
                    );
                })
                .toList();
    }
}
