package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.global.mail.api.EmailMessage;
import com.covia.api.global.mail.api.EmailSender;
import com.covia.api.global.util.InviteTokenGenerator;
import com.covia.api.study.dto.StudyEmailInviteTokenIn;
import com.covia.api.study.dto.StudyInviteCodeIn;
import com.covia.api.study.dto.StudyInviteCodeOut;
import com.covia.api.study.dto.StudyInviteCreateIn;
import com.covia.api.study.dto.StudyInviteOut;
import com.covia.api.study.dto.StudyInvitePreviewOut;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.entity.Study;
import com.covia.api.study.entity.StudyInvite;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyInviteErrorCode;
import com.covia.api.study.repository.StudyInviteStore;
import com.covia.api.study.repository.StudyInviteRepository;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.user.api.UserAccountAccess;
import com.covia.api.user.api.login.UserLoginQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.time.Instant;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
@RequiredArgsConstructor
public class StudyInviteService {

    private static final String EMAIL_SUBJECT = "[Covia] 스터디 초대가 도착했습니다";
    private static final DateTimeFormatter EMAIL_DATE_FORMAT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Seoul"));

    private final StudyService studyService;
    private final StudyRepository studyRepository;
    private final StudyMemberRepository memberRepository;
    private final StudyInviteStore studyInviteStore;
    private final UserAccountAccess userAccountAccess;
    private final UserLoginQuery userLoginQuery;
    private final EmailSender emailSender;
    private final TemplateEngine templateEngine;
    private final StudyInviteRepository inviteRepository;
    private final StudyEmailInviteService emailInvites;

    @Value("${app.study-invite.page-url}")
    private String invitePageUrl;

    public StudyInviteCodeOut createCode(Long userId, Long studyId) {
        requireInviter(userId, studyId);
        var issued = studyInviteStore.issue(studyId, userId);
        return new StudyInviteCodeOut(issued.code(), studyId, issued.data().expiresAt());
    }

    public void sendEmail(Long userId, Long studyId, StudyInviteCreateIn input) {
        var issued = emailInvites.issue(userId, studyId, input.email());
        try {
            String inviteUrl = UriComponentsBuilder
                    .fromUriString(invitePageUrl)
                    .fragment("token=" + issued.token())
                    .build()
                    .toUriString();

            Context context = new Context();
            context.setVariable("studyTitle", issued.studyTitle());
            context.setVariable("inviteUrl", inviteUrl);
            context.setVariable("expiresAtText", EMAIL_DATE_FORMAT.format(issued.expiresAt()));
            context.setVariable("expiresInHours", Duration.between(issued.createdAt(), issued.expiresAt()).toHours());

            String htmlBody = templateEngine.process("mail/study-invitation", context);

            // 이력 저장 트랜잭션이 끝난 뒤 메일을 발송한다.
            emailSender.sendEmail(new EmailMessage(input.email(), EMAIL_SUBJECT, htmlBody));
        } catch (RuntimeException failure) {
            try {
                emailInvites.cancelFailedDelivery(issued.id());
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    @Transactional(readOnly = true)
    public List<StudyInviteOut> sent(Long userId, Long studyId) {
        requireInviter(userId, studyId);
        return inviteRepository.findSent(studyId);
    }

    @Transactional(readOnly = true)
    public List<StudyInviteOut> received(Long userId) {
        return inviteRepository.findReceived(userId);
    }

    private StudyOut requireInviter(Long userId, Long studyId) {
        // 기존 detail()이 활성 계정과 활성 멤버십을 확인한다.
        StudyOut study = studyService.detail(userId, studyId);

        if (study.myRole() != StudyRole.LEADER) {
            throw new BizException(StudyInviteErrorCode.INVITER_REQUIRED);
        }

        return study;
    }

    @Transactional(readOnly = true)
    public StudyInvitePreviewOut preview(StudyInviteCodeIn input) {
        var invite = studyInviteStore.requireValid(input.code());

        Study study = studyRepository.findByIdAndDeletedAtIsNull(invite.studyId())
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));

        requireValidForStudy(invite, study);

        return new StudyInvitePreviewOut(
                study.getId(),
                study.getTitle(),
                invite.recipientEmail() != null,
                invite.expiresAt()
        );
    }

    @Transactional
    public StudyOut join(Long userId, StudyInviteCodeIn input) {
        requireActiveAccount(userId);
        var invite = studyInviteStore.requireValid(input.code());

        Study study = studyRepository.findAvailableForUpdate(invite.studyId())
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));

        requireValidForStudy(invite, study);
        return joinStudy(userId, study);
    }

    @Transactional(readOnly = true)
    public StudyInvitePreviewOut previewEmail(StudyEmailInviteTokenIn input) {
        var invite = inviteRepository.findByTokenHashAndRecipientEmailIsNotNull(InviteTokenGenerator.hash(input.token()))
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        var study = studyRepository.findByIdAndDeletedAtIsNull(invite.getStudyId())
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        requireValidEmail(invite, study);
        if (invite.getUsedAt() != null) {
            throw new BizException(StudyInviteErrorCode.INVALID_INVITE);
        }
        return new StudyInvitePreviewOut(study.getId(), study.getTitle(), true, invite.getExpiresAt());
    }

    @Transactional
    public StudyOut acceptEmail(Long userId, StudyEmailInviteTokenIn input) {
        requireActiveAccount(userId);
        String hash = InviteTokenGenerator.hash(input.token());
        Long studyId = inviteRepository.findStudyIdByTokenHash(hash)
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        var study = studyRepository.findAvailableForUpdate(studyId)
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        // 스터디 잠금 이후 초대 행을 처음 읽어 최신 만료·취소·수락 상태를 검증한다.
        var invite = inviteRepository.findByTokenHashForUpdate(hash)
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        return acceptEmailRecord(userId, study, invite);
    }

    @Transactional
    public StudyOut acceptReceived(Long userId, Long inviteId) {
        requireActiveAccount(userId);
        Long studyId = inviteRepository.findStudyIdByInviteId(inviteId)
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        var study = studyRepository.findAvailableForUpdate(studyId)
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        var invite = inviteRepository.findByIdForUpdate(inviteId)
                .orElseThrow(() -> new BizException(StudyInviteErrorCode.INVALID_INVITE));
        return acceptEmailRecord(userId, study, invite);
    }

    private StudyOut acceptEmailRecord(Long userId, Study study, StudyInvite invite) {
        requireValidEmail(invite, study);
        requireRecipient(invite.getRecipientEmail(), userId);
        if (invite.getUsedAt() != null && (!userId.equals(invite.getUsedByUserId())
                || memberRepository.findByStudy_IdAndUserId(study.getId(), userId).isEmpty())) {
            throw new BizException(StudyInviteErrorCode.INVALID_INVITE);
        }
        return joinStudy(userId, study);
    }

    private void requireValidEmail(StudyInvite invite, Study study) {
        if (invite.getRevokedAt() != null || !invite.getExpiresAt().isAfter(Instant.now())
                || !invite.getIssuedByUserId().equals(study.getLeaderUserId())) {
            throw new BizException(StudyInviteErrorCode.INVALID_INVITE);
        }
    }

    private void requireActiveAccount(Long userId) {
        if (!userAccountAccess.lockAndCheckActive(userId)) {
            throw new BizException(StudyInviteErrorCode.ACCOUNT_REQUIRED);
        }
    }

    private StudyOut joinStudy(Long userId, Study study) {
        var existing = memberRepository.findByStudy_IdAndUserId(study.getId(), userId);

        if (existing.isPresent() && existing.get().getMemberStatus() != StudyMember.Status.ACTIVE) {
            throw new BizException(StudyInviteErrorCode.REJOIN_BLOCKED);
        }
        StudyMember member = existing.orElseGet(() -> memberRepository.save(new StudyMember(study, userId)));
        // 공유 코드로 참여한 경우에도 같은 스터디·수신자의 이메일 초대를 함께 수락 처리한다.
        emailInvites.acceptForMember(study.getId(), userId);
        return StudyOut.from(member);
    }

    private void requireRecipient(String email, Long userId) {
        boolean matches = userLoginQuery
                .findByEmail(email)
                .filter(account -> account.loginAllowed())
                .filter(account -> account.userId().equals(userId))
                .isPresent();

        if (!matches) {
            throw new BizException(StudyInviteErrorCode.TARGET_MISMATCH);
        }
    }

    private void requireValidForStudy(StudyInviteStore.InviteData invite, Study study) {
        boolean expired = !invite.expiresAt().isAfter(Instant.now());

        // 장이 변경되면 이전 장이 발급한 초대는 사용할 수 없도록 한다.
        boolean issuerChanged = !invite.issuedByUserId().equals(study.getLeaderUserId());

        if (expired || issuerChanged) {
            throw new BizException(StudyInviteErrorCode.INVALID_INVITE);
        }
    }
}
