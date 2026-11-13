package com.covia.api.workspace.service;

import com.covia.api.workspace.api.WorkspaceProvisioning;
import com.covia.api.workspace.entity.Workspace;
import com.covia.api.workspace.entity.WorkspaceMember;
import com.covia.api.workspace.repository.WorkspaceMemberRepository;
import com.covia.api.workspace.repository.WorkspaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WorkspaceProvisioningService implements WorkspaceProvisioning {

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;

    @Override
    @Transactional
    public void createPersonalWorkspace(Long userId, String displayName) {
        Workspace workspace = Workspace.createPersonal(userId, displayName + "님의 공간");

        workspaceRepository.save(workspace);

        WorkspaceMember ownerMember = WorkspaceMember.join(workspace, userId);

        workspaceMemberRepository.save(ownerMember);
    }
}
