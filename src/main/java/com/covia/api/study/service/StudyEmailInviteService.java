package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.global.util.InviteTokenGenerator;
import com.covia.api.study.entity.StudyInvite;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.error.StudyInviteErrorCode;
import com.covia.api.study.repository.StudyInviteRepository;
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
    private final StudyService studies;

    @Transactional
    public IssuedEmailInvite issue(Long userId, Long studyId, String email) {
        var study = studies.lockForInvitation(userId, studyId);
        var status = invites.findRecipientMemberStatus(studyId, email).orElse(null);
        if (status == StudyMember.Status.ACTIVE) {
            throw new BizException(StudyInviteErrorCode.ALREADY_MEMBER);
        }
        if (status == StudyMember.Status.REMOVED) {
            throw new BizException(StudyInviteErrorCode.RECIPIENT_REMOVED);
        }
        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = createdAt.plus(INVITE_LIFETIME);
        String token = InviteTokenGenerator.generate();
        var invite = invites.save(new StudyInvite(studyId, userId, study.getLeaderVersion(), email,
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
