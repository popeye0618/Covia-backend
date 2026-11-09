package com.covia.api.auth.security;

import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorityAuthorizationManager;

import static org.assertj.core.api.Assertions.assertThat;

class LoginUserDetailsTest {

    @Test
    void erasingCredentialsPreservesIdentityAndRole() {
        var details = new LoginUserDetails(new LoginAccount(
                42L, "member@example.com", "{bcrypt}password-hash", "USER", true));

        details.eraseCredentials();
        details.eraseCredentials();

        assertThat(details.getPassword()).isNull();
        assertThat(details.getUserId()).isEqualTo(42L);
        assertThat(details.getUsername()).isEqualTo("member@example.com");
        assertThat(details.isEnabled()).isTrue();
        assertThat(details.getAuthorities()).extracting(authority -> authority.getAuthority())
                .containsExactly("ROLE_USER");
    }

    @ParameterizedTest
    @CsvSource({"USER, false", "ADMIN, true"})
    void onlyAdministratorRolePassesAdminAuthorization(String role, boolean adminAllowed) {
        LoginAccount account = new LoginAccount(
                1L, "member@example.com", "{bcrypt}password-hash", role, true
        );
        LoginUserDetails details = new LoginUserDetails(account);
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                details, null, details.getAuthorities()
        );
        var authorizationManager = AuthorityAuthorizationManager.<Object>hasRole("ADMIN");

        var decision = authorizationManager.authorize(() -> authentication, new Object());

        assertThat(details.getAuthorities())
                .extracting(authority -> authority.getAuthority())
                .containsExactly("ROLE_" + role);
        assertThat(decision).isNotNull();
        assertThat(decision.isGranted()).isEqualTo(adminAllowed);
    }
}
