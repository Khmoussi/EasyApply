package com.example.EasyApply.Controllers;

import com.example.EasyApply.Data.ContactDto;
import com.example.EasyApply.Services.ContactLibraryService;
import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.campaign.CampaignService;
import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/easyapply/contacts")
public class ContactsController {

    private final ContactLibraryService contactLibraryService;
    private final CampaignService campaignService;
    private final RateLimiter rateLimiter;

    public ContactsController(ContactLibraryService contactLibraryService, CampaignService campaignService, RateLimiter rateLimiter) {
        this.contactLibraryService = contactLibraryService;
        this.campaignService = campaignService;
        this.rateLimiter = rateLimiter;
    }

    /** The user's library: contacts found by their own searches. */
    @GetMapping
    public PageResponse<ContactDto> myContacts(
            @CurrentUser AppUser user,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String location,
            @RequestParam(defaultValue = "false") boolean neverContacted,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        return contactLibraryService.listMine(user, keyword, location, neverContacted, page, size);
    }

    /** Shared directory built from everyone's scrapes: search by keyword × location without new provider calls. */
    @GetMapping("/directory")
    public PageResponse<ContactDto> directory(
            @CurrentUser AppUser user,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String location,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        rateLimiter.check("directory", user.getId(), 120, Duration.ofMinutes(10));
        return contactLibraryService.searchDirectory(keyword, location, page, size);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@CurrentUser AppUser user, @PathVariable Long id) {
        contactLibraryService.deleteMine(user, List.of(id));
        return ResponseEntity.noContent().build();
    }

    public record DeleteRequest(List<Long> ids) {
    }

    @PostMapping("/delete")
    public Map<String, Object> deleteMany(@CurrentUser AppUser user, @RequestBody DeleteRequest request) {
        List<Long> ids = request == null || request.ids() == null ? List.of() : request.ids().stream().limit(1000).toList();
        return Map.of("deleted", contactLibraryService.deleteMine(user, ids));
    }

    @GetMapping("/export.csv")
    public void export(@CurrentUser AppUser user, HttpServletResponse response) throws IOException {
        rateLimiter.check("contacts-export", user.getId(), 30, Duration.ofHours(1));
        response.setContentType("text/csv; charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename("easyapply-contacts-" + LocalDate.now() + ".csv").build().toString());
        Writer writer = new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8);
        contactLibraryService.exportCsv(user, writer);
    }

    public record LastSentRequest(List<String> emails) {
    }

    /** When each address was last emailed by this user, to warn before contacting a company twice. */
    @PostMapping("/last-sent")
    public Map<String, Object> lastSent(@CurrentUser AppUser user, @RequestBody LastSentRequest request) {
        Map<String, Instant> lastSent = campaignService.lastSent(user, request == null || request.emails() == null ? List.of() : request.emails());
        return Map.of("lastSent", lastSent);
    }
}
