package com.covia.api.studysession.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.studysession.dto.MaterialLinkCreateIn;
import com.covia.api.studysession.dto.MaterialLinkUpdateIn;
import com.covia.api.studysession.service.MaterialFileService;
import com.covia.api.studysession.service.MaterialService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studies/{studyId}/sessions/{sessionId}/materials")
public class MaterialController {
    private final MaterialService records;
    private final MaterialFileService files;

    @PostMapping("/links")
    public ResponseEntity<ApiResponse<Void>> link(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody MaterialLinkCreateIn input) {
        records.link(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PutMapping("/{id}/link")
    public ResponseEntity<ApiResponse<Void>> editLink(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @Valid @RequestBody MaterialLinkUpdateIn input) {
        records.editLink(caller.getUserId(), studyId, sessionId, id, input);
        return ApiResponse.ok();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> remove(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @RequestParam long version) {
        records.remove(caller.getUserId(), studyId, sessionId, id, version);
        return ApiResponse.ok();
    }

    @PostMapping(value = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<Void>> upload(@AuthenticationPrincipal LoginUserDetails caller,
            @PathVariable long studyId, @PathVariable long sessionId, @RequestParam(required = false) Long taskId,
            @RequestPart("file") MultipartFile file) {
        files.upload(caller.getUserId(), studyId, sessionId, taskId, null, null, file);
        return ApiResponse.ok();
    }

    @PutMapping(value = "/{id}/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<Void>> replace(@AuthenticationPrincipal LoginUserDetails caller,
            @PathVariable long studyId, @PathVariable long sessionId, @PathVariable long id,
            @RequestParam long version, @RequestPart("file") MultipartFile file) {
        files.upload(caller.getUserId(), studyId, sessionId, null, id, version, file);
        return ApiResponse.ok();
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<InputStreamResource> download(@AuthenticationPrincipal LoginUserDetails caller,
            @PathVariable long studyId, @PathVariable long sessionId, @PathVariable long id) {
        var file = files.download(caller.getUserId(), studyId, sessionId, id);
        var disposition = ContentDisposition.attachment().filename(file.title(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentLength(file.sizeBytes()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new InputStreamResource(file.content()));
    }
}
