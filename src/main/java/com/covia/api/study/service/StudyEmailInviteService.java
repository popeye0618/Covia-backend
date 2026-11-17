package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.global.util.InviteTokenGenerator;
import com.covia.api.study.entity.StudyInvite;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.error.StudyInviteErrorCode;
import com.covia.api.study.repository.StudyInviteRepository;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.user.api.UserAccountAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Duration;
import java.time.temporal.ChronoUnit;

@Service
@RequiredArgsConstructor
public class StudyEmailInviteService {

    private static final Duration INVITE_LIFETIME = Duration.ofHours(24);

    private final StudyInviteRepository invites;
    private final StudyRepository studies;
    private final StudyMemberRepository members;
    private final UserAccountAccess accounts;

    @Transactional
    public IssuedEmailInvite issue(Long userId, Long studyId, String email) {
        if (!accounts.lockAndCheckActive(userId)) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }
        // 참여 처리와 같은 스터디 행을 잠가 이미 참여한 사람의 대기 초대가 생기지 않게 한다.
        var study = studies.findAvailableForUpdate(studyId)
                .orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
        var sender = members.findActiveForUpdate(userId, studyId)
                .orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
        if (sender.effectiveRole() != StudyRole.LEADER) {
            throw new BizException(StudyInviteErrorCode.INVITER_REQUIRED);
        }
        if (invites.recipientIsActiveMember(studyId, email)) {
            throw new BizException(StudyInviteErrorCode.ALREADY_MEMBER);
        }
        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = createdAt.plus(INVITE_LIFETIME);
        String token = InviteTokenGenerator.generate();
        var invite = invites.save(new StudyInvite(studyId, userId, email,
                InviteTokenGenerator.hash(token), createdAt, expiresAt));
        return new IssuedEmailInvite(invite.getId(), studyId, study.getTitle(), email, token, createdAt, expiresAt);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void acceptForMember(Long studyId, Long userId) {
        invites.acceptForMember(studyId, userId, Instant.now());
    }

    @Transactional
    public void cancelFailedDelivery(Long inviteId) {
        invites.cancelFailedDelivery(inviteId, Instant.now());
    }

    public record IssuedEmailInvite(Long id, Long studyId, String studyTitle, String recipientEmail,
                                    String token, Instant createdAt, Instant expiresAt) {
    }
}
