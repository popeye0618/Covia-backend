package com.covia.api.study.controller;

import com.covia.api.auth.security.GuestPrincipal;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.service.GuestSessionRevocationService;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import com.covia.api.study.dto.StudyLeaderTransferIn;
import com.covia.api.study.dto.StudyLeaderVersionIn;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.service.StudyService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studies/{studyId:[0-9]+}")
@ConditionalOnProperty(name = "app.study.lifecycle-enabled", havingValue = "true")
public class StudyLifecycleController {
    private final StudyService studies;
    private final GuestSessionRevocationService guestSessions;

    @PatchMapping("/leader")
    public ResponseEntity<ApiResponse<StudyOut>> transfer(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable Long studyId,
            @Valid @RequestBody StudyLeaderTransferIn input
    ) {
        var result = studies.transferLeadership(caller.getUserId(), studyId,
                input.newLeaderUserId(), input.expectedLeaderVersion());
        return ApiResponse.ok(CommonSuccessCode.OK, null, result);
    }

    @PostMapping("/close")
    public ResponseEntity<ApiResponse<StudyOut>> close(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable Long studyId,
            @Valid @RequestBody StudyLeaderVersionIn input
    ) {
        var result = studies.close(caller.getUserId(), studyId, input.expectedLeaderVersion());
        return ApiResponse.ok(CommonSuccessCode.OK, null, result);
    }

    @DeleteMapping("/members/me")
    public ResponseEntity<ApiResponse<Void>> leave(
            @AuthenticationPrincipal Object principal, @PathVariable Long studyId, HttpServletRequest request
    ) {
        if (principal instanceof LoginUserDetails user) {
            studies.leave(user.getUserId(), studyId);
        } else if (principal instanceof GuestPrincipal guest) {
            studies.leaveAsGuest(guest.guestId(), guest.studyId(), guest.memberId(), studyId);
            guestSessions.revoke(guest, request);
        } else {
            throw new IllegalStateException("지원하지 않는 인증 주체입니다.");
        }
        return ApiResponse.ok();
    }
}
