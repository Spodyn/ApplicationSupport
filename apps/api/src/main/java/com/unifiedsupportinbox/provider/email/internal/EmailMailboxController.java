package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.provider.email.internal.EmailMailboxService.MailboxInput;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxService.MailboxView;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxService.TestResult;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Support mailbox (IMAP/SMTP) administration. ADMIN role with manage_integrations only. */
@RestController
@RequestMapping("/api/v1/admin/integrations")
class EmailMailboxController {

    private final EmailMailboxService service;

    EmailMailboxController(EmailMailboxService service) {
        this.service = service;
    }

    @PostMapping("/email")
    ResponseEntity<MailboxView> create(Authentication actor, @RequestBody MailboxInput input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(actor, input));
    }

    @GetMapping("/{integrationId}/email-mailbox")
    ResponseEntity<MailboxView> get(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.view(actor, integrationId));
    }

    @PutMapping("/{integrationId}/email-mailbox")
    ResponseEntity<MailboxView> update(Authentication actor, @PathVariable UUID integrationId, @RequestBody MailboxInput input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(actor, integrationId, input));
    }

    @PostMapping("/{integrationId}/email-mailbox/test")
    ResponseEntity<TestResult> test(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.test(actor, integrationId));
    }
}
