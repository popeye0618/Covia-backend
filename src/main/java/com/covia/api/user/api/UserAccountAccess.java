package com.covia.api.user.api;

public interface UserAccountAccess {

    boolean lockAndCheckActive(Long userId);
}
