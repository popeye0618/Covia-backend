package com.covia.api.auth.service;

import com.covia.api.auth.enums.VerificationResult;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.repository.SignupVerificationStore;
import com.covia.api.global.error.BizException;
import com.covia.api.global.error.CommonErrorCode;
import com.covia.api.global.mail.api.EmailMessage;
import com.covia.api.global.mail.api.EmailSender;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.security.SecureRandom;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class SignupVerificationService {

    private static final String EMAIL_SUBJECT = "[Covia] 회원가입 이메일 인증코드";

    private final TemplateEngine templateEngine;
    private final EmailSender emailSender;
    private final SignupVerificationStore verificationStore;
    private final SecureRandom secureRandom = new SecureRandom();

    public void requestCode(String sessionId, String email) {
        if (verificationStore.isVerified(sessionId, email)) {
            throw new BizException(AuthErrorCode.EMAIL_ALREADY_AUTHENTICATED);
        }

        if (!verificationStore.tryStartCooldown(email)) {
            throw new BizException(AuthErrorCode.RESEND_COOLDOWN);
        }

        String verificationCode = generateCode();

        boolean saved = verificationStore.saveCode(sessionId, email, verificationCode);

        if (!saved) {
            throw new BizException(AuthErrorCode.EMAIL_ALREADY_AUTHENTICATED);
        }

        sendVerificationEmail(email, verificationCode, Math.toIntExact(SignupVerificationStore.CODE_TTL.toMinutes()));
    }

    public void verifyCode(String sessionId, String email, String inputCode) {
        VerificationResult result = verificationStore.verifyCode(sessionId, email, inputCode);

        switch (result) {
            case VERIFIED -> { return; }
            case EXPIRED -> throw new BizException(AuthErrorCode.CODE_EXPIRED);
            case MISMATCH -> throw new BizException(AuthErrorCode.CODE_MISMATCH);
            case TOO_MANY_ATTEMPTS -> throw new BizException(AuthErrorCode.TOO_MANY_ATTEMPTS);
            default -> throw new BizException(CommonErrorCode.INTERNAL_ERROR, "처리하지 않은 인증 결과입니다.");
        }
    }

    public void requireVerified(String sessionId, String email) {
        if (!verificationStore.isVerified(sessionId, email)) {
            throw new BizException(AuthErrorCode.EMAIL_NOT_AUTHENTICATED);
        }
    }

    public void clearVerified(String sessionId, String email) {
        verificationStore.deleteVerified(sessionId, email);
    }

    private void sendVerificationEmail(String email, String verificationCode, int expiresInMinutes) {
        Context context = new Context();
        context.setVariable("verificationCode", verificationCode);
        context.setVariable("expiresInMinutes", expiresInMinutes);

        String htmlBody = templateEngine.process("mail/signup-verification", context);

        emailSender.sendEmail(new EmailMessage(email, EMAIL_SUBJECT, htmlBody));
    }

    private String generateCode() {
        int number = secureRandom.nextInt(1_000_000);

        return String.format(Locale.ROOT, "%06d", number);
    }
}
