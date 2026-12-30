package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.PlatformMail;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** DEC-SHARED-MAIL-001: the server agent hands over the owner's mail server; its token is checked before this runs. */
@RestController
class ProvidedMailController {
    private final MailSettingsService mail;

    ProvidedMailController(MailSettingsService mail) {
        this.mail = mail;
    }

    @PostMapping("/api/v1/provisioning/mail")
    ResponseEntity<Accepted> accept(@Valid @RequestBody Server input) {
        mail.accept(new PlatformMail.ProvidedServer(input.version(), input.enabled(), input.host(), input.port(), input.security(),
                input.username(), input.password(), input.fromAddress(), input.fromName(), input.replyTo()));
        return ResponseEntity.ok(new Accepted(input.version()));
    }

    record Server(@NotBlank @Size(max = 64) String version, boolean enabled, String host, Integer port, String security, String username,
            String password, String fromAddress, String fromName, String replyTo) { }
    record Accepted(String version) { }
}
