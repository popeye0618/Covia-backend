package com.covia.api.study.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import com.covia.api.study.dto.*;
import com.covia.api.study.service.StudyInviteService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class StudyInviteController {

    private final StudyInviteService studyInviteService;

    @GetMapping("/studies/{studyId:[0-9]+}/invites")
    public ResponseEntity<ApiResponse<List<StudyInviteOut>>> sent(
            @AuthenticationPrincipal LoginUserDetails user,
            @PathVariable Long studyId
    ) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studyInviteService.sent(user.getUserId(), studyId));
    }

    @GetMapping("/study-invites/received")
    public ResponseEntity<ApiResponse<List<StudyInviteOut>>> received(
            @AuthenticationPrincipal LoginUserDetails user
    ) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studyInviteService.received(user.getUserId()));
    }

    @PostMapping("/studies/{studyId}/invite-codes")
    public ResponseEntity<ApiResponse<StudyInviteCodeOut>> createCode(
            @AuthenticationPrincipal LoginUserDetails user,
            @PathVariable Long studyId
    ) {
        return ApiResponse.ok(
                CommonSuccessCode.CREATED,
                null,
                studyInviteService.createCode(user.getUserId(), studyId)
        );
    }

    @PostMapping("/studies/{studyId}/email-invites")
    public ResponseEntity<ApiResponse<Void>> sendEmail(
            @AuthenticationPrincipal LoginUserDetails user,
            @PathVariable Long studyId,
            @Valid @RequestBody StudyInviteCreateIn input
    ) {
        studyInviteService.sendEmail(user.getUserId(), studyId, input);

        return ApiResponse.ok(CommonSuccessCode.CREATED);
    }

    @PostMapping("/study-invites/preview")
    public ResponseEntity<ApiResponse<StudyInvitePreviewOut>> preview(
            @Valid @RequestBody StudyInviteCodeIn input
    ) {
        return ApiResponse.ok(
                CommonSuccessCode.OK,
                null,
                studyInviteService.preview(input)
        );
    }

    @PostMapping("/study-invites/email/preview")
    public ResponseEntity<ApiResponse<StudyInvitePreviewOut>> previewEmail(
            @Valid @RequestBody StudyEmailInviteTokenIn input
    ) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studyInviteService.previewEmail(input));
    }

    @PostMapping("/study-invites/email/accept")
    public ResponseEntity<ApiResponse<StudyOut>> acceptEmail(
            @AuthenticationPrincipal LoginUserDetails user,
            @Valid @RequestBody StudyEmailInviteTokenIn input
    ) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studyInviteService.acceptEmail(user.getUserId(), input));
    }

    @PostMapping("/study-invites/{inviteId:[0-9]+}/accept")
    public ResponseEntity<ApiResponse<StudyOut>> acceptReceived(
            @AuthenticationPrincipal LoginUserDetails user,
            @PathVariable Long inviteId
    ) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, studyInviteService.acceptReceived(user.getUserId(), inviteId));
    }

    @PostMapping("/study-invites/join")
    public ResponseEntity<ApiResponse<StudyOut>> join(
            @AuthenticationPrincipal LoginUserDetails user,
            @Valid @RequestBody StudyInviteCodeIn input
    ) {
        return ApiResponse.ok(
                CommonSuccessCode.OK,
                null,
                studyInviteService.join(user.getUserId(), input)
        );
    }
}
