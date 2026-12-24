package com.covia.api.study.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.security.GuestPrincipal;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.dto.StudyMemberOut;
import com.covia.api.study.dto.StudyMemberRoleUpdateIn;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.dto.StudyPermissionsUpdateIn;
import com.covia.api.study.dto.StudyRemovedMemberOut;
import com.covia.api.study.dto.StudyUpdateIn;
import com.covia.api.study.service.StudyService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studies")
public class StudyController {
    private final StudyService studies;

    @PostMapping
    public ResponseEntity<ApiResponse<StudyOut>> create(@AuthenticationPrincipal LoginUserDetails user,
                                                        @Valid @RequestBody StudyCreateIn input) {
        return ApiResponse.ok(CommonSuccessCode.CREATED, null, studies.create(user.getUserId(), input));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<StudyOut>>> list(@AuthenticationPrincipal LoginUserDetails user) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studies.list(user.getUserId()));
    }

    @GetMapping("/{studyId:[0-9]+}")
    public ResponseEntity<ApiResponse<StudyOut>> detail(@AuthenticationPrincipal Object principal,
                                                        @PathVariable Long studyId) {
        StudyOut result;
        if (principal instanceof LoginUserDetails user) {
            result = studies.detail(user.getUserId(), studyId);
        } else if (principal instanceof GuestPrincipal guest) {
            result = studies.detailForGuest(guest.guestId(), guest.studyId(), guest.memberId(), studyId);
        } else {
            throw new IllegalStateException("지원하지 않는 인증 주체입니다.");
        }
        return ApiResponse.ok(CommonSuccessCode.OK, null, result);
    }

    @GetMapping("/{studyId:[0-9]+}/members")
    public ResponseEntity<ApiResponse<List<StudyMemberOut>>> listMembers(
            @AuthenticationPrincipal LoginUserDetails user,
            @PathVariable Long studyId
    ) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studies.listMembers(user.getUserId(), studyId));
    }

    @PatchMapping("/{studyId:[0-9]+}/members/{userId:[0-9]+}/role")
    public ResponseEntity<ApiResponse<StudyMemberOut>> updateMemberRole(
            @AuthenticationPrincipal LoginUserDetails caller,
            @PathVariable Long studyId,
            @PathVariable Long userId,
            @Valid @RequestBody StudyMemberRoleUpdateIn input
    ) {
        var member = studies.updateMemberRole(caller.getUserId(), studyId, userId, input.role());
        return ApiResponse.ok(CommonSuccessCode.OK, null, member);
    }

    @DeleteMapping("/{studyId:[0-9]+}/members/{userId:[0-9]+}")
    public ResponseEntity<ApiResponse<Void>> removeMember(
            @AuthenticationPrincipal LoginUserDetails caller,
            @PathVariable Long studyId,
            @PathVariable Long userId
    ) {
        studies.removeMember(caller.getUserId(), studyId, userId);
        return ApiResponse.ok();
    }

    @GetMapping("/{studyId:[0-9]+}/removed-members")
    public ResponseEntity<ApiResponse<List<StudyRemovedMemberOut>>> listRemovedMembers(
            @AuthenticationPrincipal LoginUserDetails caller,
            @PathVariable Long studyId
    ) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studies.listRemovedMembers(caller.getUserId(), studyId));
    }

    @DeleteMapping("/{studyId:[0-9]+}/removed-members/{userId:[0-9]+}")
    public ResponseEntity<ApiResponse<Void>> releaseRemovedMember(
            @AuthenticationPrincipal LoginUserDetails caller,
            @PathVariable Long studyId,
            @PathVariable Long userId
    ) {
        studies.releaseRemovedMember(caller.getUserId(), studyId, userId);
        return ApiResponse.ok();
    }

    @PatchMapping("/{studyId:[0-9]+}")
    public ResponseEntity<ApiResponse<StudyOut>> update(@AuthenticationPrincipal LoginUserDetails user,
                                                        @PathVariable Long studyId,
                                                        @Valid @RequestBody StudyUpdateIn input) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studies.update(user.getUserId(), studyId, input));
    }

    @PatchMapping("/{studyId:[0-9]+}/permissions")
    public ResponseEntity<ApiResponse<StudyOut>> updatePermissions(@AuthenticationPrincipal LoginUserDetails user,
                                                                 @PathVariable Long studyId,
                                                                 @Valid @RequestBody StudyPermissionsUpdateIn input) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studies.updatePermissions(user.getUserId(), studyId, input));
    }
}
