package com.covia.api.user.api.login;

import com.covia.api.user.api.login.dto.LoginAccount;

import java.util.Optional;

public interface UserLoginQuery {

    Optional<LoginAccount> findByEmail(String email);
}