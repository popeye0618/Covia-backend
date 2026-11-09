package com.covia.api.global.mail.api;

public record EmailMessage(
        String to,
        String subject,
        String htmlBody
) {
}
