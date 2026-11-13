package com.covia.api.auth.service;

import com.covia.api.user.api.UserRegistration;
import com.covia.api.workspace.api.WorkspaceProvisioning;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SignupPersistenceService {

    private final UserRegistration userRegistration;
    private final WorkspaceProvisioning workspaceProvisioning;

    @Transactional
    public Long register(String email, String passwordHash, String displayName) {
        Long userId = userRegistration.registerEmail(email, passwordHash, displayName);

        workspaceProvisioning.createPersonalWorkspace(userId, displayName);

        return userId;
    }
}
