package com.covia.api.user.service;

import com.covia.api.user.entity.AuthIdentity;
import com.covia.api.user.entity.User;
import com.covia.api.user.enums.AuthIdentityStatus;
import com.covia.api.user.enums.Provider;
import com.covia.api.user.enums.UserRole;
import com.covia.api.user.enums.UserStatus;
import com.covia.api.user.repository.AuthIdentityRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class UserLoginQueryServiceTest {

    private static final String EMAIL = "member@example.com";

    @Mock
    private AuthIdentityRepository authIdentityRepository;

    @InjectMocks
    private UserLoginQueryService service;

    @Test
    void unknownEmailReturnsAnEmptyAccount() {
        when(authIdentityRepository.findByProviderAndProviderSubject(Provider.EMAIL, EMAIL))
                .thenReturn(Optional.empty());

        assertThat(service.findByEmail(EMAIL)).isEmpty();

        verify(authIdentityRepository).findByProviderAndProviderSubject(Provider.EMAIL, EMAIL);
    }

    @Test
    void queryCopiesTheIdentityAndCredentialsOfTheLinkedUser() {
        User user = User.builder().displayName("회원").build();
        ReflectionTestUtils.setField(user, "id", 42L);
        stubIdentity(user);

        var account = service.findByEmail(EMAIL).orElseThrow();

        assertThat(account.userId()).isEqualTo(42L);
        assertThat(account.email()).isEqualTo(EMAIL);
        assertThat(account.passwordHash()).isEqualTo("{bcrypt}password-hash");
    }

    @ParameterizedTest
    @MethodSource("accountStates")
    void bothUserAndIdentityMustBeActiveRegardlessOfRole(
            UserRole role, UserStatus userStatus, AuthIdentityStatus identityStatus
    ) {
        User user = User.builder().displayName("회원").build();
        ReflectionTestUtils.setField(user, "role", role);
        ReflectionTestUtils.setField(user, "status", userStatus);
        AuthIdentity identity = stubIdentity(user);
        ReflectionTestUtils.setField(identity, "status", identityStatus);

        var account = service.findByEmail(EMAIL).orElseThrow();

        assertThat(account.loginAllowed()).isEqualTo(
                userStatus == UserStatus.ACTIVE && identityStatus == AuthIdentityStatus.ACTIVE);
        assertThat(account.role()).isEqualTo(role.name());
    }

    private static Stream<Arguments> accountStates() {
        return Arrays.stream(UserRole.values()).flatMap(role ->
                Arrays.stream(UserStatus.values()).flatMap(status ->
                        Arrays.stream(AuthIdentityStatus.values()).map(identityStatus ->
                                Arguments.of(role, status, identityStatus))));
    }

    @Test
    void newlyRegisteredMemberIsQueriedAsUser() {
        User user = User.builder().displayName("회원").build();
        stubIdentity(user);

        var account = service.findByEmail(EMAIL).orElseThrow();

        assertThat(account.role()).isEqualTo("USER");
        assertThat(account.loginAllowed()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(UserRole.class)
    void loginQueryReturnsStoredRole(UserRole role) {
        User user = User.builder().displayName("회원").build();
        ReflectionTestUtils.setField(user, "role", role);
        stubIdentity(user);

        var account = service.findByEmail(EMAIL).orElseThrow();

        assertThat(account.role()).isEqualTo(role.name());
        assertThat(account.loginAllowed()).isTrue();
    }

    @Test
    void suspendedAdministratorCannotLogIn() {
        User user = User.builder().displayName("관리자").build();
        ReflectionTestUtils.setField(user, "role", UserRole.ADMIN);
        ReflectionTestUtils.setField(user, "status", UserStatus.SUSPENDED);
        stubIdentity(user);

        var account = service.findByEmail(EMAIL).orElseThrow();

        assertThat(account.role()).isEqualTo("ADMIN");
        assertThat(account.loginAllowed()).isFalse();
    }

    @Test
    void revokedAdministratorIdentityCannotLogIn() {
        User user = User.builder().displayName("관리자").build();
        ReflectionTestUtils.setField(user, "role", UserRole.ADMIN);
        AuthIdentity identity = stubIdentity(user);
        ReflectionTestUtils.setField(identity, "status", AuthIdentityStatus.REVOKED);

        var account = service.findByEmail(EMAIL).orElseThrow();

        assertThat(account.loginAllowed()).isFalse();
    }

    private AuthIdentity stubIdentity(User user) {
        AuthIdentity identity = AuthIdentity.createEmail(EMAIL, "{bcrypt}password-hash");
        user.addAuthIdentity(identity);
        when(authIdentityRepository.findByProviderAndProviderSubject(Provider.EMAIL, EMAIL))
                .thenReturn(Optional.of(identity));
        return identity;
    }
}
