package com.example.EasyApply.admin;

import com.example.EasyApply.admin.AdminDtos.CampaignPage;
import com.example.EasyApply.admin.AdminDtos.CampaignRow;
import com.example.EasyApply.admin.AdminDtos.CancelSubscriptionRequest;
import com.example.EasyApply.admin.AdminDtos.DeleteUserRequest;
import com.example.EasyApply.admin.AdminDtos.ExtendTrialRequest;
import com.example.EasyApply.admin.AdminDtos.GivePlanRequest;
import com.example.EasyApply.admin.AdminDtos.Overview;
import com.example.EasyApply.admin.AdminDtos.SuspendRequest;
import com.example.EasyApply.admin.AdminDtos.UserDetail;
import com.example.EasyApply.admin.AdminDtos.UserPage;
import com.example.EasyApply.admin.AdminUserService.UserQuery;
import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.domain.AppUser;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * The admin area. {@code SecurityConfig} lets only the accounts of {@link AdminAccess} reach these paths. Every
 * change to an account answers with the account as it is afterwards.
 */
@RestController
@RequestMapping("/easyapply/admin")
public class AdminController {

    private final AdminOverviewService overviewService;
    private final AdminUserService userService;
    private final AdminCampaignService campaignService;
    private final AdminActivityLog activityLog;

    public AdminController(AdminOverviewService overviewService, AdminUserService userService,
                           AdminCampaignService campaignService, AdminActivityLog activityLog) {
        this.overviewService = overviewService;
        this.userService = userService;
        this.campaignService = campaignService;
        this.activityLog = activityLog;
    }

    @GetMapping("/overview")
    public Overview overview(@RequestParam(defaultValue = "30") int days, @RequestParam(defaultValue = "UTC") String tz) {
        return overviewService.overview(days <= 7 ? 7 : days <= 30 ? 30 : 90, zone(tz));
    }

    // ---------------------------------------------------------------- users

    @GetMapping("/users")
    public UserPage users(
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String segment,
            @RequestParam(required = false) String plan,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        return userService.list(new UserQuery(query, segment, plan, sort, page, size));
    }

    @GetMapping("/users/{id}")
    public UserDetail user(@PathVariable long id) {
        return userService.get(id);
    }

    /** Gives Starter or Pro for free. */
    @PutMapping("/users/{id}/plan")
    public UserDetail givePlan(@CurrentUser AppUser admin, @PathVariable long id, @Valid @RequestBody GivePlanRequest body) {
        return userService.givePlan(admin, id, body);
    }

    @DeleteMapping("/users/{id}/plan")
    public UserDetail removePlan(@CurrentUser AppUser admin, @PathVariable long id) {
        return userService.removePlan(admin, id);
    }

    @PostMapping("/users/{id}/trial")
    public UserDetail extendTrial(@CurrentUser AppUser admin, @PathVariable long id, @Valid @RequestBody ExtendTrialRequest body) {
        return userService.extendTrial(admin, id, body.days());
    }

    @PostMapping("/users/{id}/subscription/cancel")
    public UserDetail cancelSubscription(@CurrentUser AppUser admin, @PathVariable long id,
                                         @Valid @RequestBody CancelSubscriptionRequest body) {
        return userService.cancelSubscription(admin, id, body.when());
    }

    @PostMapping("/users/{id}/subscription/keep")
    public UserDetail keepSubscription(@CurrentUser AppUser admin, @PathVariable long id) {
        return userService.keepSubscription(admin, id);
    }

    @PostMapping("/users/{id}/usage/reset")
    public UserDetail resetUsage(@CurrentUser AppUser admin, @PathVariable long id) {
        return userService.resetUsage(admin, id);
    }

    @PostMapping("/users/{id}/suspend")
    public UserDetail suspend(@CurrentUser AppUser admin, @PathVariable long id, @Valid @RequestBody SuspendRequest body) {
        return userService.suspend(admin, id, body.reason());
    }

    @PostMapping("/users/{id}/restore")
    public UserDetail restore(@CurrentUser AppUser admin, @PathVariable long id) {
        return userService.restore(admin, id);
    }

    @PostMapping("/users/{id}/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@CurrentUser AppUser admin, @PathVariable long id, @Valid @RequestBody DeleteUserRequest body) {
        userService.delete(admin, id, body.confirmEmail());
    }

    // ---------------------------------------------------------------- campaigns and activity

    @GetMapping("/campaigns")
    public CampaignPage campaigns(
            @RequestParam(required = false) String segment,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        return campaignService.list(segment, userId, page, size);
    }

    @PostMapping("/campaigns/{id}/stop")
    public CampaignRow stopCampaign(@CurrentUser AppUser admin, @PathVariable long id) {
        return campaignService.stop(admin, id);
    }

    @GetMapping("/activity")
    public PageResponse<AdminActivityLog.Entry> activity(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        return activityLog.page(userId, PageResponse.safePage(page), PageResponse.safeSize(size, 30, 100));
    }

    private static ZoneId zone(String tz) {
        try {
            return ZoneId.of(tz);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }
}
