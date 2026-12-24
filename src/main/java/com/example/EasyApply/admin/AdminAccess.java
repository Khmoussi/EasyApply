package com.example.EasyApply.admin;

import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Who may use the admin area: the accounts whose Google address is listed in {@code EASYAPPLY_ADMIN_EMAILS}.
 *
 * <p>The list lives in the server's environment on purpose: nobody can become an admin from inside the app, and
 * removing an address takes effect with the next restart, whatever sessions are still open. The address compared is
 * the one Google verified at sign-in, looked up by the account's permanent Google id.
 */
@Component
public class AdminAccess {

    private static final Logger log = LoggerFactory.getLogger(AdminAccess.class);

    private final AppUserRepository users;
    private final Set<String> emails;

    public AdminAccess(AppUserRepository users, @Value("${easyapply.admin.emails:}") String configured) {
        this.users = users;
        Set<String> parsed = new TreeSet<>();
        Arrays.stream(configured.split("[,;\\s]+"))
                .map(email -> email.trim().toLowerCase(Locale.ROOT))
                .filter(email -> !email.isEmpty())
                .forEach(parsed::add);
        this.emails = Set.copyOf(parsed);
        if (emails.isEmpty()) {
            log.info("No admins configured: set EASYAPPLY_ADMIN_EMAILS to open the admin area.");
        } else {
            log.info("Admin area open to {} account(s)", emails.size());
        }
    }

    public boolean isAdmin(AppUser user) {
        return user != null && !user.isSuspended() && isAdminEmail(user.getEmail());
    }

    /** For the security filter: loads the account behind the session, so changes apply to open sessions too. */
    public boolean isAdmin(Authentication authentication) {
        if (emails.isEmpty() || authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof OAuth2User principal)) {
            return false;
        }
        return users.findByGoogleSub(principal.getName()).filter(this::isAdmin).isPresent();
    }

    public boolean isAdminEmail(String email) {
        return email != null && emails.contains(email.trim().toLowerCase(Locale.ROOT));
    }

    /** The configured addresses, sorted. */
    public List<String> emails() {
        return emails.stream().sorted().toList();
    }
}
