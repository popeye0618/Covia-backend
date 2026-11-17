package com.covia.api.user.api.withdrawal;

import java.time.LocalDateTime;

public record WithdrawalContext(Long userId, LocalDateTime withdrawnAt) {
}
