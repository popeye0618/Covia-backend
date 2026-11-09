package com.covia.api.auth.service;

import com.covia.api.auth.enums.VerificationResult;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.repository.SignupVerificationStore;
import com.covia.api.global.error.BizException;
import com.covia.api.global.mail.api.EmailMessage;
import com.covia.api.global.mail.api.EmailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mail.MailSendException;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SignupVerificationServiceTest {

    private static final String SESSION = "signup-session";
    private static final String EMAIL = "member@example.com";

    @Mock
    private SignupVerificationStore store;

    @Mock
    private EmailSender emailSender;

    private SignupVerificationService service;

    @BeforeEach
    void setUp() {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        var templateEngine = new SpringTemplateEngine();
        templateEngine.setTemplateResolver(resolver);
        service = new SignupVerificationService(templateEngine, emailSender, store);
    }

    @Test
    void requestCodeSendsTheStoredSixDigitCodeUsingTheActualMailTemplate() {
        allowCodeRequest();

        service.requestCode(SESSION, EMAIL);

        var code = ArgumentCaptor.forClass(String.class);
        var message = ArgumentCaptor.forClass(EmailMessage.class);
        var order = inOrder(store, emailSender);
        order.verify(store).isVerified(SESSION, EMAIL);
        order.verify(store).tryStartCooldown(EMAIL);
        order.verify(store).saveCode(eq(SESSION), eq(EMAIL), code.capture());
        order.verify(emailSender).sendEmail(message.capture());

        assertThat(code.getValue()).matches("[0-9]{6}");
        assertThat(message.getValue().to()).isEqualTo(EMAIL);
        assertThat(message.getValue().subject()).isEqualTo("[Covia] 회원가입 이메일 인증코드");
        assertThat(message.getValue().htmlBody())
                .contains(">" + code.getValue() + "</p>", ">5</strong>분", "이메일을 인증해주세요")
                .doesNotContain("${verificationCode}", "${expiresInMinutes}", "th:text");
    }

    @Test
    void alreadyVerifiedEmailDoesNotStartCooldownOrSendAnotherCode() {
        when(store.isVerified(SESSION, EMAIL)).thenReturn(true);

        assertThatThrownBy(() -> service.requestCode(SESSION, EMAIL))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(AuthErrorCode.EMAIL_ALREADY_AUTHENTICATED));

        verify(store).isVerified(SESSION, EMAIL);
        verifyNoMoreInteractions(store);
        verifyNoInteractions(emailSender);
    }

    @Test
    void cooldownRejectsRequestBeforeSavingOrSendingCode() {
        when(store.tryStartCooldown(EMAIL)).thenReturn(false);

        assertThatThrownBy(() -> service.requestCode(SESSION, EMAIL))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(AuthErrorCode.RESEND_COOLDOWN));

        verify(store, never()).saveCode(anyString(), anyString(), anyString());
        verifyNoInteractions(emailSender);
    }

    @Test
    void verificationCompletedDuringRequestPreventsSendingAnUnstoredCode() {
        when(store.tryStartCooldown(EMAIL)).thenReturn(true);
        when(store.saveCode(eq(SESSION), eq(EMAIL), anyString())).thenReturn(false);

        assertThatThrownBy(() -> service.requestCode(SESSION, EMAIL))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(AuthErrorCode.EMAIL_ALREADY_AUTHENTICATED));

        verifyNoInteractions(emailSender);
    }

    @Test
    void storageFailureDoesNotSendAnUnverifiableCode() {
        when(store.tryStartCooldown(EMAIL)).thenReturn(true);
        var failure = new DataAccessResourceFailureException("Redis unavailable");
        when(store.saveCode(eq(SESSION), eq(EMAIL), anyString())).thenThrow(failure);

        assertThatThrownBy(() -> service.requestCode(SESSION, EMAIL)).isSameAs(failure);

        verifyNoInteractions(emailSender);
    }

    @Test
    void mailDeliveryFailureIsNotReportedAsSuccess() {
        allowCodeRequest();
        var failure = new MailSendException("SMTP unavailable");
        doThrow(failure).when(emailSender).sendEmail(org.mockito.ArgumentMatchers.any());

        assertThatThrownBy(() -> service.requestCode(SESSION, EMAIL)).isSameAs(failure);
    }

    @Test
    void matchingCodeCompletesVerification() {
        when(store.verifyCode(SESSION, EMAIL, "012345")).thenReturn(VerificationResult.VERIFIED);

        assertThatCode(() -> service.verifyCode(SESSION, EMAIL, "012345")).doesNotThrowAnyException();

        verify(store).verifyCode(SESSION, EMAIL, "012345");
        verifyNoInteractions(emailSender);
    }

    @ParameterizedTest
    @CsvSource({
            "EXPIRED, CODE_EXPIRED",
            "MISMATCH, CODE_MISMATCH",
            "TOO_MANY_ATTEMPTS, TOO_MANY_ATTEMPTS"
    })
    void verificationFailuresExposeTheCorrespondingBusinessError(
            VerificationResult result, AuthErrorCode expectedError
    ) {
        when(store.verifyCode(SESSION, EMAIL, "012345")).thenReturn(result);

        assertThatThrownBy(() -> service.verifyCode(SESSION, EMAIL, "012345"))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(expectedError));

        verifyNoInteractions(emailSender);
    }

    @Test
    void verifiedSessionAndEmailCanProceedToSignup() {
        when(store.isVerified(SESSION, EMAIL)).thenReturn(true);

        assertThatCode(() -> service.requireVerified(SESSION, EMAIL)).doesNotThrowAnyException();

        verify(store).isVerified(SESSION, EMAIL);
    }

    @Test
    void missingOrExpiredVerificationPreventsSignup() {
        when(store.isVerified(SESSION, EMAIL)).thenReturn(false);

        assertThatThrownBy(() -> service.requireVerified(SESSION, EMAIL))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(AuthErrorCode.EMAIL_NOT_AUTHENTICATED));
    }

    @Test
    void successfulSignupClearsOnlyItsSessionAndEmail() {
        service.clearVerified(SESSION, EMAIL);

        verify(store).deleteVerified(SESSION, EMAIL);
        verifyNoMoreInteractions(store);
    }

    private void allowCodeRequest() {
        when(store.tryStartCooldown(EMAIL)).thenReturn(true);
        when(store.saveCode(eq(SESSION), eq(EMAIL), anyString())).thenReturn(true);
    }
}
