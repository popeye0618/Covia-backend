package com.covia.api.auth.security;

import com.covia.api.study.api.login.GuestLoginQuery;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class GuestAuthenticationProvider implements AuthenticationProvider {

    private final GuestLoginQuery query;
    private final PasswordEncoder passwordEncoder;
    private final String dummyPasswordHash;

    public GuestAuthenticationProvider(GuestLoginQuery query, PasswordEncoder passwordEncoder) {
        this.query = query;
        this.passwordEncoder = passwordEncoder;
        this.dummyPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        if (!(authentication instanceof GuestAuthenticationToken token)) {
            return null;
        }

        try {
            if (token.isAuthenticated() || !(token.getPrincipal() instanceof String email) || token.getCredentials() == null) {
                throw new BadCredentialsException("게스트 로그인 정보를 확인해주세요.");
            }

            var account = query.findByStudyIdAndEmail(token.getStudyId(), email);

            String hash = account
                    .map(GuestLoginQuery.Account::passwordHash)
                    .orElse(dummyPasswordHash);

            boolean matches = passwordEncoder.matches(
                    token.getCredentials(),
                    hash
            );

            if (account.isEmpty() || !matches) {
                throw new BadCredentialsException("게스트 로그인 정보를 확인해주세요.");
            }

            var found = account.orElseThrow();

            return GuestAuthenticationToken.authenticated(
                    new GuestPrincipal(
                            found.guestId(),
                            found.studyId(),
                            found.memberId()
                    )
            );
        } finally {
            token.eraseCredentials();
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return GuestAuthenticationToken.class.equals(authentication);
    }
}
