package com.example.EasyApply.profile;

import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** The user's saved CV, attached to campaigns without uploading it every time. */
@RestController
@RequestMapping("/easyapply/profile")
public class ProfileController {

    private final ProfileService profileService;
    private final RateLimiter rateLimiter;

    public ProfileController(ProfileService profileService, RateLimiter rateLimiter) {
        this.profileService = profileService;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping
    public Map<String, Object> profile(@CurrentUser AppUser user) {
        Map<String, Object> body = new HashMap<>();
        body.put("cv", profileService.cvMeta(user).map(ProfileService::toJson).orElse(null));
        return body;
    }

    @PutMapping(value = "/cv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> uploadCv(@CurrentUser AppUser user, @RequestPart("file") MultipartFile file) {
        rateLimiter.check("cv-upload", user.getId(), 20, Duration.ofHours(1));
        return ProfileService.toJson(profileService.saveCv(user, file));
    }

    @GetMapping("/cv")
    public ResponseEntity<byte[]> downloadCv(@CurrentUser AppUser user) {
        UserDocument doc = profileService.loadCv(user).orElseThrow(() -> ApiException.notFound("No CV saved yet."));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(doc.getContentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(doc.getFilename(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(doc.getContent());
    }

    @DeleteMapping("/cv")
    public ResponseEntity<Void> deleteCv(@CurrentUser AppUser user) {
        profileService.deleteCv(user);
        return ResponseEntity.noContent().build();
    }
}
