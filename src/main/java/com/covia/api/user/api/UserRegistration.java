package com.covia.api.user.api;

public interface UserRegistration {

    Long registerEmail(String email, String passwordHash, String displayName);
}
