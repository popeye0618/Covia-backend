package com.covia.api.user.api;

import java.time.LocalDateTime;

public interface UserWithdrawal {

    String lockActiveEmailPasswordHash(Long userId);

    void withdraw(Long userId, LocalDateTime withdrawnAt);

    boolean isActiveForUpdate(Long userId);
}
