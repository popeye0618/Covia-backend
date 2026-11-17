package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.global.mail.api.EmailMessage;
import com.covia.api.global.mail.api.EmailSender;
import com.covia.api.study.dto.StudyInviteCreateIn;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.error.StudyInviteErrorCode;
import com.covia.api.study.repository.StudyInviteStore;
import com.covia.api.study.repository.StudyInviteRepository;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.user.api.UserAccountAccess;
import com.covia.api.user.api.login.UserLoginQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mail.MailSendException;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.time.Instant;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StudyInviteEmailTest {

    private static final Long USER_ID = 11L;
    private static final Long STUDY_ID = 22L;
    private static final String EMAIL = "invitee@example.com";
    private static final String TOKEN = "a".repeat(43);
    private static final Instant EXPIRES_AT = Instant.parse("2026-11-17T09:00:00Z");
    private static final String STUDY_TITLE = "<script>alert(1)</script> & Java";

    @Mock private StudyService studyService;
    @Mock private StudyRepository studyRepository;
    @Mock private StudyMemberRepository memberRepository;
    @Mock private StudyInviteStore store;
    @Mock private UserAccountAccess accounts;
    @Mock private UserLoginQuery loginUsers;
    @Mock private EmailSender emailSender;
    @Mock private StudyInviteRepository inviteRepository;
    @Mock private StudyEmailInviteService emailInvites;

    private StudyInviteService service;

    @BeforeEach
    void setUp() {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);

        service = new StudyInviteService(studyService, studyRepository, memberRepository,
                store, accounts, loginUsers, emailSender, engine, inviteRepository, emailInvites);
        ReflectionTestUtils.setField(service, "invitePageUrl", "http://localhost:3000/invite");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3000/invite", "https://covia.example/invite"})
    void sendsActualTemplateWithEscapedTitleAndConfiguredConfirmationLink(String pageUrl) {
        allowInvitation();
        ReflectionTestUtils.setField(service, "invitePageUrl", pageUrl);

        service.sendEmail(USER_ID, STUDY_ID, new StudyInviteCreateIn(EMAIL));

        var message = ArgumentCaptor.forClass(EmailMessage.class);
        var order = inOrder(emailInvites, emailSender);
        order.verify(emailInvites).issue(USER_ID, STUDY_ID, EMAIL);
        order.verify(emailSender).sendEmail(message.capture());

        assertThat(message.getValue().to()).isEqualTo(EMAIL);
        assertThat(message.getValue().subject()).isEqualTo("[Covia] 스터디 초대가 도착했습니다");
        assertThat(message.getValue().htmlBody())
                .contains("href=\"" + pageUrl + "#token=" + TOKEN + "\"",
                        "&lt;script&gt;alert(1)&lt;/script&gt; &amp; Java",
                        ">24</strong>시간", "2026-11-17 18:00", "한국시간",
                        "초대 확인하기", "참여 여부를 선택해주세요")
                .doesNotContain("<script>", "${studyTitle}", "${inviteUrl}",
                        "#code=", "초대코드:", "${expiresInHours}", "${expiresAtText}", "th:text", "th:href",
                        "/api/study-invites/join");
        verifyNoInteractions(store, studyService, studyRepository, memberRepository, accounts, loginUsers, inviteRepository);
    }

    @Test
    void missingIssueAuthorityDoesNotSendEmail() {
        when(emailInvites.issue(USER_ID, STUDY_ID, EMAIL))
                .thenThrow(new BizException(StudyInviteErrorCode.INVITER_REQUIRED));

        assertThatThrownBy(() -> service.sendEmail(USER_ID, STUDY_ID, new StudyInviteCreateIn(EMAIL)))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(StudyInviteErrorCode.INVITER_REQUIRED));

        verifyNoInteractions(store, emailSender);
    }

    @Test
    void inaccessibleStudyCannotIssueOrSendEmailInvites() {
        var failure = new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        when(emailInvites.issue(USER_ID, STUDY_ID, EMAIL)).thenThrow(failure);

        assertThatThrownBy(() -> service.sendEmail(USER_ID, STUDY_ID, new StudyInviteCreateIn(EMAIL)))
                .isSameAs(failure);

        verifyNoInteractions(store, emailSender);
    }

    @Test
    void storageFailureDoesNotSendAnUnverifiableInvitation() {
        var failure = new DataAccessResourceFailureException("MySQL unavailable");
        when(emailInvites.issue(USER_ID, STUDY_ID, EMAIL)).thenThrow(failure);

        assertThatThrownBy(() -> service.sendEmail(USER_ID, STUDY_ID, new StudyInviteCreateIn(EMAIL)))
                .isSameAs(failure);

        verifyNoInteractions(store, emailSender);
    }

    @Test
    void mailDeliveryFailureIsNotReportedAsSuccess() {
        allowInvitation();
        var failure = new MailSendException("SMTP unavailable");
        doThrow(failure).when(emailSender).sendEmail(any(EmailMessage.class));

        assertThatThrownBy(() -> service.sendEmail(USER_ID, STUDY_ID, new StudyInviteCreateIn(EMAIL)))
                .isSameAs(failure);
        verify(emailInvites).cancelFailedDelivery(33L);
        verifyNoInteractions(store);
    }

    @Test
    void cancellationFailureKeepsTheOriginalDeliveryFailure() {
        allowInvitation();
        var failure = new MailSendException("SMTP unavailable");
        var cleanupFailure = new DataAccessResourceFailureException("MySQL unavailable");
        doThrow(failure).when(emailSender).sendEmail(any(EmailMessage.class));
        doThrow(cleanupFailure).when(emailInvites).cancelFailedDelivery(33L);

        assertThatThrownBy(() -> service.sendEmail(USER_ID, STUDY_ID, new StudyInviteCreateIn(EMAIL)))
                .isSameAs(failure);
        assertThat(failure.getSuppressed()).containsExactly(cleanupFailure);
        verifyNoInteractions(store);
    }

    private void allowInvitation() {
        when(emailInvites.issue(USER_ID, STUDY_ID, EMAIL)).thenReturn(
                new StudyEmailInviteService.IssuedEmailInvite(33L, STUDY_ID, STUDY_TITLE, EMAIL,
                        TOKEN, EXPIRES_AT.minus(Duration.ofHours(24)), EXPIRES_AT));
    }
}
