package com.covia.api.auth.security;

import com.covia.api.user.api.login.UserLoginQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CustomUserDetailsService implements UserDetailsService {

    private final UserLoginQuery userLoginQuery;

    @Override
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        return userLoginQuery.findByEmail(email)
                .map(LoginUserDetails::new)
                .orElseThrow(() -> new UsernameNotFoundException("회원을 찾을 수 없습니다."));
    }
}
