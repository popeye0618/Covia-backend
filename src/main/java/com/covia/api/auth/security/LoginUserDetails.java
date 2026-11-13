package com.covia.api.auth.security;

import com.covia.api.user.api.login.dto.LoginAccount;
import jakarta.annotation.Nullable;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.util.Collection;
import java.util.List;

public class LoginUserDetails implements UserDetails, CredentialsContainer {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Long userId;
    private final String email;
    private final boolean loginAllowed;
    private final List<GrantedAuthority> authorities;

    @Nullable
    private String passwordHash;

    public LoginUserDetails(LoginAccount account) {
        this.userId = account.userId();
        this.email = account.email();
        this.passwordHash = account.passwordHash();
        this.loginAllowed = account.loginAllowed();
        this.authorities = List.of(
                new SimpleGrantedAuthority("ROLE_" + account.role())
        );
    }

    public static String sessionIndex(Long userId) {
        return "user:" + userId;
    }

    public Long getUserId() {
        return userId;
    }

    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public @Nullable String getPassword() {
        return passwordHash;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public boolean isEnabled() {
        return loginAllowed;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public void eraseCredentials() {
        this.passwordHash = null;
    }

}
