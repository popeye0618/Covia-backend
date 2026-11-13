package com.covia.api.workspace.service;

import com.covia.api.global.error.BizException;
import com.covia.api.user.api.UserWithdrawal;
import com.covia.api.user.api.withdrawal.OrganizationWorkspaceAction;
import com.covia.api.user.api.withdrawal.OrganizationWorkspaceDecision;
import com.covia.api.user.api.withdrawal.WithdrawalCallback;
import com.covia.api.user.api.withdrawal.WithdrawalContext;
import com.covia.api.workspace.entity.Workspace;
import com.covia.api.workspace.entity.WorkspaceMember;
import com.covia.api.workspace.enums.WorkspaceType;
import com.covia.api.workspace.error.WorkspaceErrorCode;
import com.covia.api.workspace.repository.WorkspaceMemberRepository;
import com.covia.api.workspace.repository.WorkspaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.covia.api.workspace.enums.WorkspaceMemberStatus.ACTIVE;

@Component
@Order(200)
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class WorkspaceWithdrawalCallback implements WithdrawalCallback {

    private final WorkspaceRepository workspaces;
    private final WorkspaceMemberRepository members;
    private final UserWithdrawal users;

    @Override
    public void validate(WithdrawalContext context) {
        Map<Long, OrganizationWorkspaceDecision> decisions = decisionsByWorkspace(context);
        for (Workspace workspace : workspaces.findOpenOwnedForUpdate(context.userId())) {
            if (workspace.getWorkspaceType() == WorkspaceType.PERSONAL) {
                continue;
            }
            // 소유 공간마다 선택을 하나씩 소비한다. 남은 항목은 소유하지 않은 공간의 선택이다.
            OrganizationWorkspaceDecision decision = decisions.remove(workspace.getId());
            if (decision == null) {
                throw new BizException(WorkspaceErrorCode.INVALID_WITHDRAWAL_DECISIONS);
            }
            if (decision.action() == OrganizationWorkspaceAction.TRANSFER) {
                Long target = decision.newOwnerUserId();
                if (target == null || target.equals(context.userId()) || !users.isActiveForUpdate(target)
                        || members.findMemberForUpdate(workspace.getId(), target, ACTIVE).isEmpty()) {
                    throw new BizException(WorkspaceErrorCode.INVALID_TRANSFER_TARGET);
                }
            } else if (decision.newOwnerUserId() != null) {
                throw new BizException(WorkspaceErrorCode.INVALID_WITHDRAWAL_DECISIONS);
            }
        }
        if (!decisions.isEmpty()) {
            throw new BizException(WorkspaceErrorCode.INVALID_WITHDRAWAL_DECISIONS);
        }
    }

    @Override
    public void execute(WithdrawalContext context) {
        Map<Long, OrganizationWorkspaceDecision> decisions = decisionsByWorkspace(context);
        List<Workspace> owned = workspaces.findOpenOwnedForUpdate(context.userId());
        List<WorkspaceMember> memberships = members.findOpenMembershipsForUpdate(context.userId(), ACTIVE);
        for (Workspace workspace : owned) {
            if (workspace.getWorkspaceType() == WorkspaceType.PERSONAL) {
                workspace.close(context.userId(), context.withdrawnAt());
                continue;
            }
            OrganizationWorkspaceDecision decision = decisions.get(workspace.getId());
            switch (decision.action()) {
                case CLOSE -> workspace.close(context.userId(), context.withdrawnAt());
                case TRANSFER -> workspace.transferOwnership(context.userId(), decision.newOwnerUserId());
            }
        }
        // 종료된 공간은 종료 당시의 멤버십을 보존한다.
        for (WorkspaceMember membership : memberships) {
            if (!membership.getWorkspace().isClosed()) {
                membership.leave(context.withdrawnAt());
            }
        }
    }

    private Map<Long, OrganizationWorkspaceDecision> decisionsByWorkspace(WithdrawalContext context) {
        Map<Long, OrganizationWorkspaceDecision> decisions = new HashMap<>();
        for (OrganizationWorkspaceDecision decision : context.organizationWorkspaces()) {
            if (decisions.putIfAbsent(decision.workspaceId(), decision) != null) {
                throw new BizException(WorkspaceErrorCode.INVALID_WITHDRAWAL_DECISIONS);
            }
        }
        return decisions;
    }
}
