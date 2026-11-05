package com.covia.api.auth.service;

import com.covia.api.auth.dto.SignupIn;
import com.covia.api.user.api.UserRegistration;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SignupService {

    private final UserRegistration userRegistration;
    private final PasswordEncoder passwordEncoder;

    public void signup(SignupIn signupIn) {

        String passwordHash = passwordEncoder.encode(signupIn.password());

        userRegistration.registerEmail(signupIn.email(), passwordHash, signupIn.displayName());
    }
}
