package com.covia.api.workspace.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import com.covia.api.workspace.dto.WorkspaceListItemOut;
import com.covia.api.workspace.service.WorkspaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/workspace")
public class WorkspaceController {

    private final WorkspaceService workspaceService;

    @GetMapping
    public ResponseEntity<ApiResponse<List<WorkspaceListItemOut>>> getMyWorkspaces(
            @AuthenticationPrincipal LoginUserDetails principal
    ) {
        List<WorkspaceListItemOut> data = workspaceService.getMyWorkspaces(principal.getUserId());

        return ApiResponse.ok(CommonSuccessCode.OK, null, data);
    }
}
