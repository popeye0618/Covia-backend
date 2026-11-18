package com.covia.api.auth.security;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.io.Serial;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class GuestAuthenticationToken extends AbstractAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Long studyId;
    private final Object principal;
    private String password;

    // 인증 요청 객체
    private GuestAuthenticationToken(Long studyId, String email, String password) {
        super(List.of());

        this.studyId = Objects.requireNonNull(studyId);
        this.principal = Objects.requireNonNull(email)
                .strip()
                .toLowerCase(Locale.ROOT);
        this.password = Objects.requireNonNull(password);

        super.setAuthenticated(false);
    }

    // 인증 성공 객체
    private GuestAuthenticationToken(GuestPrincipal principal) {
        super(List.of(new SimpleGrantedAuthority("ROLE_GUEST")));

        this.principal = Objects.requireNonNull(principal);
        this.studyId = principal.studyId();
        this.password = null;

        super.setAuthenticated(true);
    }

    public static GuestAuthenticationToken unauthenticated(Long studyId, String email, String password) {
        return new GuestAuthenticationToken(studyId, email, password);
    }

    static GuestAuthenticationToken authenticated(GuestPrincipal principal) {
        return new GuestAuthenticationToken(principal);
    }

    public Long getStudyId() {
        return studyId;
    }

    @Override
    public Object getPrincipal() {
        return principal;
    }

    @Override
    public String getCredentials() {
        return password;
    }

    @Override
    public void setAuthenticated(boolean authenticated) {
        if (authenticated) {
            throw new IllegalArgumentException("인증 성공 객체는 Provider에서 생성해야 합니다.");
        }

        super.setAuthenticated(false);
    }

    @Override
    public void eraseCredentials() {
        super.eraseCredentials();
        password = null;
    }
}