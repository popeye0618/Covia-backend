package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.study.api.SessionStudyAccess;
import com.covia.api.study.api.StudyActivity;
import com.covia.api.study.api.StudyLiveAccess;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.dto.StudyMemberOut;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.dto.StudyPermissionsUpdateIn;
import com.covia.api.study.dto.StudyRemovedMemberOut;
import com.covia.api.study.dto.StudyUpdateIn;
import com.covia.api.study.entity.Study;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.enums.StudyAction;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.error.StudyInviteErrorCode;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.user.api.UserAccountAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Collection;
import java.util.TreeSet;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StudyService implements SessionStudyAccess {
    private final StudyRepository studies;
    private final StudyMemberRepository members;
    private final UserAccountAccess accounts;
    private final StudyActivity activity;
    private final StudyLiveAccess liveAccess;

    @Transactional
    public StudyOut create(Long userId, StudyCreateIn input) {
        if (!accounts.lockAndCheckActive(userId)) {
            throw new BizException(StudyErrorCode.ACTIVE_ACCOUNT_REQUIRED);
        }
        var study = studies.save(new Study(userId, input.title(), input.purpose(), input.description(), input.permissions()));
        return StudyOut.from(members.save(new StudyMember(study, userId)));
    }

    public List<StudyOut> list(Long userId) {
        return members.findVisible(userId, null).stream().map(StudyOut::from).toList();
    }

    public List<StudyMemberOut> listMembers(Long userId, Long studyId) {
        var result = members.findVisibleMembers(userId, studyId);
        // 조회 가능한 활성 멤버라면 본인도 결과에 포함된다.
        if (result.isEmpty()) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }
        return result;
    }

    @Transactional
    public StudyOut update(Long userId, Long studyId, StudyUpdateIn input) {
        var member = requireLeaderForUpdate(userId, studyId);
        member.getStudy().updateDetails(input.title(), input.purpose(), input.description(), input.descriptionProvided());
        return StudyOut.from(member);
    }

    @Transactional
    public StudyOut updatePermissions(Long userId, Long studyId, StudyPermissionsUpdateIn input) {
        var member = requireLeaderForUpdate(userId, studyId);
        member.getStudy().updatePermissions(input.permissions());
        return StudyOut.from(member);
    }

    @Transactional
    public StudyMemberOut updateMemberRole(Long callerId, Long studyId, Long targetUserId, StudyRole role) {
        var activeAccounts = accounts.lockActiveDisplayNames(List.of(callerId, targetUserId));
        var leader = requireLeaderForUpdate(callerId, studyId, activeAccounts.containsKey(callerId));
        leader.getStudy().requireActive();
        var target = requireActiveTarget(studyId, targetUserId, activeAccounts);
        target.changeRole(role);
        return new StudyMemberOut(target.getId(), targetUserId, activeAccounts.get(targetUserId),
                target.effectiveRole(), target.getJoinedAt());
    }

    @Transactional
    public void removeMember(Long callerId, Long studyId, Long targetUserId) {
        var activeAccounts = accounts.lockActiveDisplayNames(List.of(callerId, targetUserId));
        var caller = requireActiveCaller(callerId, studyId, activeAccounts);
        requireRemovalPermission(caller, StudyAction.REMOVE_STUDY_MEMBER, StudyErrorCode.REMOVAL_DENIED);
        var target = requireActiveTarget(studyId, targetUserId, activeAccounts);
        target.remove(caller.effectiveRole());
        liveAccess.leave(targetUserId, List.of(studyId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForVideoRemoval(long callerId, long studyId, long targetUserId, ErrorCode denied) {
        var activeAccounts = accounts.lockActiveDisplayNames(List.of(callerId, targetUserId));
        var caller = requireActiveCaller(callerId, studyId, activeAccounts);
        requireRemovalPermission(caller, StudyAction.REMOVE_VIDEO_PARTICIPANT, denied);
        var target = requireActiveTarget(studyId, targetUserId, activeAccounts);
        target.requireRemovableBy(caller.effectiveRole(), denied);
    }

    public List<StudyRemovedMemberOut> listRemovedMembers(Long userId, Long studyId) {
        var caller = requireVisibleMember(userId, studyId);
        requireRemovalPermission(caller, StudyAction.REMOVE_STUDY_MEMBER, StudyErrorCode.REMOVAL_DENIED);
        return members.findRemovedMembers(studyId);
    }

    private void requireRemovalPermission(StudyMember caller, StudyAction action, ErrorCode denied) {
        var scope = caller.getStudy().getPermissions().get(action);
        if (scope == null || !scope.allows(caller.effectiveRole())) {
            throw new BizException(denied);
        }
    }

    @Transactional
    public void releaseRemovedMember(Long callerId, Long studyId, Long targetUserId) {
        var activeAccounts = accounts.lockActiveDisplayNames(List.of(callerId, targetUserId));
        var caller = requireMemberForUpdate(callerId, studyId, activeAccounts.containsKey(callerId));
        caller.getStudy().requireActive();
        requireLeader(caller);
        members.findRemovedForUpdate(targetUserId, studyId)
                .orElseThrow(() -> new BizException(StudyErrorCode.REMOVED_MEMBER_NOT_FOUND)).leave();
    }

    @Transactional
    public StudyOut transferLeadership(Long callerId, Long studyId, Long successorId, long expectedLeaderVersion) {
        var activeAccounts = accounts.lockActiveDisplayNames(List.of(callerId, successorId));
        var leader = requireLeaderForUpdate(callerId, studyId, activeAccounts.containsKey(callerId));
        var study = leader.getStudy();
        study.requireActive();
        study.requireLeaderVersion(expectedLeaderVersion);
        var successor = requireActiveTarget(studyId, successorId, activeAccounts);
        study.transferLeadershipTo(successor.getUserId());
        leader.changeRole(StudyRole.MEMBER);
        return StudyOut.from(leader);
    }

    @Transactional
    public StudyOut close(Long callerId, Long studyId, long expectedLeaderVersion) {
        var leader = requireLeaderForUpdate(callerId, studyId);
        leader.getStudy().requireLeaderVersion(expectedLeaderVersion);
        activity.requireNoLiveSession(studyId);
        leader.getStudy().close(expectedLeaderVersion);
        return StudyOut.from(leader);
    }

    @Transactional
    public void leave(Long userId, Long studyId) {
        requireMemberForUpdate(userId, studyId, accounts.lockAndCheckActive(userId)).leave();
        liveAccess.leave(userId, List.of(studyId));
    }

    @Transactional
    public void leaveAsGuest(Long guestId, Long guestStudyId, Long memberId, Long requestedStudyId) {
        if (!guestStudyId.equals(requestedStudyId)) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }
        lockStudy(requestedStudyId);
        members.findActiveGuestForUpdate(requestedStudyId, guestId, memberId)
                .orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND)).leave();
    }

    private StudyMember requireActiveCaller(long callerId, long studyId, Map<Long, String> activeAccounts) {
        var caller = requireMemberForUpdate(callerId, studyId, activeAccounts.containsKey(callerId));
        caller.getStudy().requireActive();
        return caller;
    }

    private StudyMember requireActiveTarget(Long studyId, Long userId, Map<Long, String> activeAccounts) {
        if (!activeAccounts.containsKey(userId)) {
            throw new BizException(StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND);
        }
        return members.findActiveForUpdate(userId, studyId)
                .orElseThrow(() -> new BizException(StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StudyOut lockForSession(long userId, long studyId, Collection<Long> participants) {
        var users = new TreeSet<>(participants);
        users.add(userId);
        var active = accounts.lockActiveDisplayNames(users);
        var caller = requireActiveCaller(userId, studyId, active);
        for (long participant : participants) {
            if (participant != userId) {
                requireActiveTarget(studyId, participant, active);
            }
        }
        return StudyOut.from(caller);
    }

    private StudyMember requireLeaderForUpdate(Long userId, Long studyId) {
        return requireLeaderForUpdate(userId, studyId, accounts.lockAndCheckActive(userId));
    }

    private StudyMember requireLeaderForUpdate(Long userId, Long studyId, boolean activeAccount) {
        var member = requireMemberForUpdate(userId, studyId, activeAccount);
        requireLeader(member);
        return member;
    }

    private void requireLeader(StudyMember member) {
        if (member.effectiveRole() != StudyRole.LEADER) {
            throw new BizException(StudyErrorCode.LEADER_REQUIRED);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Study lockForInvitation(Long userId, Long studyId) {
        var member = requireMemberForUpdate(userId, studyId, accounts.lockAndCheckActive(userId));
        if (member.effectiveRole() != StudyRole.LEADER) {
            throw new BizException(StudyInviteErrorCode.INVITER_REQUIRED);
        }
        var study = member.getStudy();
        study.requireActive();
        return study;
    }

    private StudyMember requireMemberForUpdate(Long userId, Long studyId, boolean activeAccount) {
        if (!activeAccount) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }
        lockStudy(studyId);
        return members.findActiveForUpdate(userId, studyId)
                .orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
    }

    private void lockStudy(Long studyId) {
        // 장과 종료 시각은 studies 행에서 판정한다. 항상 멤버십보다 먼저 잠근다.
        studies.findAvailableForUpdate(studyId)
                .orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
    }

    public StudyOut detail(Long userId, Long studyId) {
        return StudyOut.from(requireVisibleMember(userId, studyId));
    }

    private StudyMember requireVisibleMember(Long userId, Long studyId) {
        return members.findVisible(userId, studyId).stream()
                .findFirst().orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
    }

    public StudyOut detailForGuest(
            Long guestId,
            Long guestStudyId,
            Long memberId,
            Long requestedStudyId
    ) {
        if (!guestStudyId.equals(requestedStudyId)) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }

        return members.findVisibleGuest(
                        requestedStudyId,
                        guestId,
                        memberId
                )
                .map(StudyOut::from)
                .orElseThrow(() ->
                        new BizException(StudyErrorCode.STUDY_NOT_FOUND)
                );
    }
}
