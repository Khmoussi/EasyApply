package com.example.EasyApply.account;

import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Size;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

@RestController
@RequestMapping("/easyapply/account")
public class AccountController {

    private final AccountService accountService;
    private final RateLimiter rateLimiter;
    private final ObjectMapper objectMapper;

    public AccountController(AccountService accountService, RateLimiter rateLimiter, ObjectMapper objectMapper) {
        this.accountService = accountService;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    /** The user types their email address to confirm; the account is deleted and the browser signed out. */
    public record DeleteAccountRequest(@Size(max = 320) String confirmEmail) {
    }

    @PostMapping("/delete")
    public ResponseEntity<Void> delete(@CurrentUser(allowSuspended = true) AppUser user, @RequestBody DeleteAccountRequest body,
                                       HttpServletRequest request, HttpServletResponse response) {
        rateLimiter.check("account-delete", user.getId(), 5, Duration.ofHours(1));
        String confirm = body == null || body.confirmEmail() == null ? "" : body.confirmEmail().trim();
        if (!confirm.equalsIgnoreCase(user.getEmail())) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "Type the email address of your account to confirm the deletion.");
        }
        accountService.deleteAccount(user);
        new SecurityContextLogoutHandler().logout(request, response, SecurityContextHolder.getContext().getAuthentication());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@CurrentUser(allowSuspended = true) AppUser user) throws JsonProcessingException {
        rateLimiter.check("account-export", user.getId(), 10, Duration.ofHours(1));
        byte[] json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(accountService.exportData(user));
        String filename = "easyapply-data-" + LocalDate.now(ZoneOffset.UTC) + ".json";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_JSON)
                .body(json);
    }
}
