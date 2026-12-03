package com.unifiedsupportinbox.mail.internal;

import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/mail")
class MailAdminController {

    private final MailSettingsService service;

    MailAdminController(MailSettingsService service) {
        this.service = service;
    }

    @GetMapping("/settings")
    MailSettingsService.SettingsView settings(Authentication actor) {
        return service.get(actor);
    }

    @PutMapping("/settings")
    MailSettingsService.SettingsView updateSettings(@RequestBody MailSettingsService.SettingsInput input, Authentication actor) {
        return service.update(actor, input);
    }

    @PostMapping("/test")
    MailSettingsService.TestResult test(@RequestBody(required = false) TestRequest input, Authentication actor) {
        return service.test(actor, input == null ? null : input.recipient());
    }

    @GetMapping("/notification-rules")
    List<MailSettingsService.RuleView> rules(Authentication actor) {
        return service.listRules(actor);
    }

    @PutMapping("/notification-rules")
    List<MailSettingsService.RuleView> replaceRules(@RequestBody List<MailSettingsService.RuleInput> input, Authentication actor) {
        return service.replaceRules(actor, input);
    }

    @GetMapping("/deliveries")
    List<MailSettingsService.DeliveryView> deliveries(Authentication actor) {
        return service.deliveries(actor);
    }

    record TestRequest(String recipient) {
    }
}
