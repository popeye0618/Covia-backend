package com.covia.api.user.api.withdrawal;

public interface WithdrawalCallback {

    void validate(WithdrawalContext context);

    void execute(WithdrawalContext context);
}
