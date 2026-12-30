package com.unifiedsupportinbox.platform.internal;

import com.unifiedsupportinbox.identity.StepUpVerification;
import com.unifiedsupportinbox.mail.PlatformMail;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Mail of the owner's console (DEC-PLATFORM-MAIL-001). Authority {@code platform_operator} is required by the security
 * chain. Whoever controls this server reads the codes that delete a company, so a change needs a fresh code.
 */
@RestController
@RequestMapping("/api/v1/platform/mail")
class PlatformMailController {
    private final PlatformMail mail;
    private final StepUpVerification stepUp;

    PlatformMailController(PlatformMail mail, StepUpVerification stepUp) {
        this.mail = mail;
        this.stepUp = stepUp;
    }

    @GetMapping("/settings")
    PlatformMail.Settings settings() {
        return mail.settings();
    }

    @PutMapping("/settings")
    PlatformMail.Settings updateSettings(@RequestBody PlatformMail.SettingsInput input,
            @RequestHeader(name = "X-Two-Factor-Code", required = false) String code, Authentication authentication) {
        UUID actor = PlatformController.actor(authentication);
        stepUp.require(actor, code);
        return mail.update(actor, input);
    }

    @PostMapping("/test")
    PlatformMail.TestResult test(@RequestBody(required = false) TestRequest input, Authentication authentication) {
        return mail.test(PlatformController.actor(authentication), input == null ? null : input.recipient());
    }

    record TestRequest(String recipient) {
    }
}
