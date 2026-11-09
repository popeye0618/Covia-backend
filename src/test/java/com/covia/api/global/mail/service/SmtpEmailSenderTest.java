package com.covia.api.global.mail.service;

import com.covia.api.global.mail.api.EmailMessage;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessagePreparator;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class SmtpEmailSenderTest {

    @Mock
    private JavaMailSender javaMailSender;

    @Test
    void sendsUtf8HtmlWithConfiguredSenderAndRequestedRecipient() throws Exception {
        var sender = new SmtpEmailSender(javaMailSender, "noreply@example.com");
        var email = new EmailMessage("member@example.com", "회원가입 인증코드", "<p>인증코드: 012345</p>");

        sender.sendEmail(email);

        var preparator = ArgumentCaptor.forClass(MimeMessagePreparator.class);
        verify(javaMailSender).send(preparator.capture());
        var message = new MimeMessage(Session.getInstance(new Properties()));
        preparator.getValue().prepare(message);
        message.saveChanges();

        assertThat(message.getFrom()).containsExactly(new InternetAddress("noreply@example.com"));
        assertThat(message.getAllRecipients()).containsExactly(new InternetAddress(email.to()));
        assertThat(message.getSubject()).isEqualTo(email.subject());
        assertThat(message.getContent()).isEqualTo(email.htmlBody());
        var contentType = new ContentType(message.getContentType());
        assertThat(contentType.getBaseType()).isEqualTo("text/html");
        assertThat(contentType.getParameter("charset")).isEqualToIgnoringCase("UTF-8");
    }

    @Test
    void propagatesMailDeliveryFailureToCaller() {
        var sender = new SmtpEmailSender(javaMailSender, "noreply@example.com");
        var failure = new MailSendException("SMTP unavailable");
        doThrow(failure).when(javaMailSender).send(any(MimeMessagePreparator.class));

        assertThatThrownBy(() -> sender.sendEmail(new EmailMessage("member@example.com", "인증", "<p>012345</p>")))
                .isSameAs(failure);
    }
}
