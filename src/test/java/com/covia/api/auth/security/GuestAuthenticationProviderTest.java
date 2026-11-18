package com.covia.api.auth.security;

import com.covia.api.study.api.login.GuestLoginQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class GuestAuthenticationProviderTest {
    private final GuestLoginQuery query = mock(GuestLoginQuery.class);
    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private GuestAuthenticationProvider provider;
    private ProviderManager manager;

    @BeforeEach
    void setUp() {
        provider = new GuestAuthenticationProvider(query, encoder);
        manager = new ProviderManager(provider);
    }

    @Test
    void authenticatesOneStudyAndStoresOnlyGuestIdentityAndRole() {
        when(query.findByStudyIdAndEmail(10L, "guest@example.test"))
                .thenReturn(Optional.of(new GuestLoginQuery.Account(
                        42L, 10L, 100L, encoder.encode(" secret "))));
        var input = GuestAuthenticationToken.unauthenticated(10L, " GUEST@Example.test ", " secret ");

        var result = manager.authenticate(input);

        assertThat(result.isAuthenticated()).isTrue();
        assertThat(result.getPrincipal()).isEqualTo(new GuestPrincipal(42L, 10L, 100L));
        assertThat(result.getName()).isEqualTo("guest:42");
        assertThat(result.getAuthorities()).extracting(authority -> authority.getAuthority())
                .containsExactly("ROLE_GUEST");
        assertThat(result.getCredentials()).isNull();
        assertThat(input.getCredentials()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unknownAccountAndWrongPasswordFailWithoutKeepingCredentials(boolean exists) {
        when(query.findByStudyIdAndEmail(10L, "guest@example.test"))
                .thenReturn(exists
                        ? Optional.of(new GuestLoginQuery.Account(42L, 10L, 100L, encoder.encode("right")))
                        : Optional.empty());
        var input = GuestAuthenticationToken.unauthenticated(10L, "guest@example.test", "wrong");

        assertThatThrownBy(() -> manager.authenticate(input)).isInstanceOf(BadCredentialsException.class);
        assertThat(input.getCredentials()).isNull();
    }

    @Test
    void leavesMemberAuthenticationToTheMemberProvider() {
        assertThat(provider.supports(GuestAuthenticationToken.class)).isTrue();
        assertThat(provider.supports(UsernamePasswordAuthenticationToken.class)).isFalse();
        assertThat(provider.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated("member", "password"))).isNull();
        verifyNoInteractions(query);
    }

    @Test
    void lookupFailureKeepsItsCauseAndRemovesTheSubmittedPassword() {
        var failure = new DataAccessResourceFailureException("DB unavailable");
        when(query.findByStudyIdAndEmail(10L, "guest@example.test")).thenThrow(failure);
        var input = GuestAuthenticationToken.unauthenticated(10L, "guest@example.test", "password");

        assertThatThrownBy(() -> manager.authenticate(input)).isSameAs(failure);
        assertThat(input.getCredentials()).isNull();
    }
}
