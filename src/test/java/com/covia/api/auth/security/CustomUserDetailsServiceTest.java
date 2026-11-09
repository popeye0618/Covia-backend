package com.covia.api.auth.security;

import com.covia.api.user.api.login.UserLoginQuery;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CustomUserDetailsServiceTest {

    @Mock
    private UserLoginQuery query;

    @InjectMocks
    private CustomUserDetailsService service;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mapsAccountIdentityCredentialsRoleAndLoginEligibility(boolean loginAllowed) {
        var account = new LoginAccount(42L, "member@example.com", "{bcrypt}hash", "ADMIN", loginAllowed);
        when(query.findByEmail("member@example.com")).thenReturn(Optional.of(account));

        var details = (LoginUserDetails) service.loadUserByUsername("member@example.com");

        assertThat(details.getUserId()).isEqualTo(42L);
        assertThat(details.getUsername()).isEqualTo("member@example.com");
        assertThat(details.getPassword()).isEqualTo("{bcrypt}hash");
        assertThat(details.isEnabled()).isEqualTo(loginAllowed);
        assertThat(details.getAuthorities()).extracting(authority -> authority.getAuthority())
                .containsExactly("ROLE_ADMIN");
        verify(query).findByEmail("member@example.com");
    }

    @Test
    void missingAccountIsReportedToTheAuthenticationProvider() {
        when(query.findByEmail("missing@example.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.loadUserByUsername("missing@example.com"))
                .isInstanceOf(UsernameNotFoundException.class);
    }
}
