package com.example.EasyApply.Controllers;

import com.example.EasyApply.Services.UserAccountService;
import com.example.EasyApply.admin.AdminAccess;
import com.example.EasyApply.auth.GmailCredentialService;
import com.example.EasyApply.domain.AppUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/easyapply/auth")
public class AuthController {

    private final UserAccountService userAccountService;
    private final GmailCredentialService gmailCredentialService;
    private final AdminAccess adminAccess;

    public AuthController(UserAccountService userAccountService, GmailCredentialService gmailCredentialService,
                          AdminAccess adminAccess) {
        this.userAccountService = userAccountService;
        this.gmailCredentialService = gmailCredentialService;
        this.adminAccess = adminAccess;
    }

    /** Public: tells the app whether the browser is signed in, and whether Gmail sending is connected. */
    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal OAuth2User principal) {
        if (principal == null) {
            return Map.of("authenticated", false);
        }
        AppUser user = userAccountService.resolve(principal);
        userAccountService.recordVisit(user);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authenticated", true);
        body.put("id", user.getId());
        body.put("name", user.getName());
        body.put("email", user.getEmail());
        body.put("picture", user.getPicture());
        body.put("createdAt", user.getCreatedAt());
        body.put("gmailConnected", gmailCredentialService.isConnected(user));
        if (user.isSuspended()) {
            body.put("suspended", true);
        }
        if (adminAccess.isAdmin(user)) {
            body.put("admin", true); // shows the admin area; every admin request is checked again on the server
        }
        return body;
    }
}
