package com.unifiedsupportinbox.integration.internal;

import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.integration.IntegrationConnectionTestView;
import com.unifiedsupportinbox.integration.SupportAccountOAuth;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestParam;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.IntegrationView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/integrations")
class IntegrationAdminController {

    private final IntegrationService integrations;
    private final SupportAccountService supportAccounts;
    private final SenderModeService senderModes;
    private final String publicBaseUrl;

    IntegrationAdminController(IntegrationService integrations, SupportAccountService supportAccounts,
            SenderModeService senderModes, UsiConfigurationProperties configuration) {
        this.integrations = integrations;
        this.senderModes = senderModes;
        this.supportAccounts = supportAccounts;
        this.publicBaseUrl = configuration.publicBaseUrl().toString();
    }

    record SupportAccountAuthorizeView(String authorizeUrl) {
    }

    @GetMapping
    List<IntegrationView> list(Authentication actor) {
        return integrations.list(actor);
    }

    /** The sender proposed when the next Slack or Teams connection is added. */
    @GetMapping("/sender-mode/{provider}")
    SenderModeService.SenderDefaultView nextConnectionSender(@PathVariable String provider, Authentication actor) {
        return senderModes.nextConnection(actor, provider);
    }

    @PutMapping("/sender-mode/{provider}")
    SenderModeService.SenderDefaultView chooseNextConnectionSender(@PathVariable String provider,
            @Valid @RequestBody SenderModePlanRequest input, Authentication actor) {
        return senderModes.chooseForNextConnection(actor, provider, input.mode());
    }

    @GetMapping("/{integrationId}/sender-mode")
    SenderModeView senderMode(@PathVariable UUID integrationId, Authentication actor) {
        return senderModes.get(actor, integrationId);
    }

    @PutMapping("/{integrationId}/sender-mode")
    SenderModeView changeSenderMode(@PathVariable UUID integrationId,
            @Valid @RequestBody SenderModeChangeRequest input, Authentication actor) {
        return senderModes.change(actor, integrationId, input.mode(), input.version());
    }

    @PutMapping("/{integrationId}/sender-mode/plan")
    SenderModeView planSenderMode(@PathVariable UUID integrationId,
            @Valid @RequestBody SenderModePlanRequest input, Authentication actor) {
        return senderModes.plan(actor, integrationId, input.mode());
    }

    record SenderModePlanRequest(
            @NotNull @jakarta.validation.constraints.Pattern(regexp = "BOT|SUPPORT_ACCOUNT") String mode) {
    }

    record SenderModeChangeRequest(
            @NotNull @jakarta.validation.constraints.Pattern(regexp = "BOT|SUPPORT_ACCOUNT") String mode,
            @NotNull Long version) {
    }

    @PostMapping("/{integrationId}/support-account/oauth/start")
    ResponseEntity<SupportAccountAuthorizeView> startSupportAccount(
            @PathVariable UUID integrationId, Authentication actor, HttpSession session) {
        String authorizeUrl = supportAccounts.start(actor, session, integrationId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SupportAccountAuthorizeView(authorizeUrl));
    }

    /** The provider sends the administrator's browser back here; the outcome travels as a redirect, never as a secret. */
    @GetMapping("/sender-mode/{provider}/support-account/oauth/callback")
    ResponseEntity<Void> supportAccountCallback(
            @PathVariable String provider, Authentication actor, HttpSession session,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error) {
        String connection = SupportAccountService.pendingConnection(session, provider).map(id -> "&integration=" + id).orElse("");
        SupportAccountOAuth.Outcome outcome = supportAccounts.callback(actor, session, provider, code, state, error);
        String base = publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl;
        String target = base + "/settings?tab=integrations&senderMode=" + provider + connection + "&supportAccount="
                + (outcome == SupportAccountOAuth.Outcome.CONNECTED ? "connected" : "error&reason=" + outcome.name());
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, target)
                .cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/{integrationId}/support-account")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.NO_CONTENT)
    void disconnectSupportAccount(@PathVariable UUID integrationId, Authentication actor) {
        supportAccounts.disconnect(actor, integrationId);
    }

    @GetMapping("/{integrationId}")
    IntegrationView get(@PathVariable UUID integrationId, Authentication actor) {
        return integrations.get(actor, integrationId);
    }

    @PostMapping
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CREATED)
    IntegrationView create(
            @Valid @RequestBody IntegrationConfigurationRequest input,
            Authentication actor) {
        return integrations.create(actor, input.toInput());
    }

    @PutMapping("/{integrationId}")
    IntegrationView update(
            @PathVariable UUID integrationId,
            @Valid @RequestBody IntegrationConfigurationRequest input,
            Authentication actor) {
        return integrations.update(actor, integrationId, input.toInput());
    }

    @PatchMapping("/{integrationId}/status")
    IntegrationView setStatus(
            @PathVariable UUID integrationId,
            @Valid @RequestBody IntegrationStatusRequest input,
            Authentication actor) {
        return integrations.setStatus(actor, integrationId, input.status());
    }

    @PostMapping("/{integrationId}/test")
    IntegrationConnectionTestView testConnection(@PathVariable UUID integrationId, Authentication actor) {
        return integrations.testConnection(actor, integrationId);
    }

    record IntegrationConfigurationRequest(
            @NotNull com.unifiedsupportinbox.integration.IntegrationProvider provider,
            @NotBlank @Size(max = 160) String displayName,
            @NotBlank @Size(max = 255) String workspaceExternalId,
            @NotBlank @Size(max = 255) String workspaceName,
            @NotBlank @Size(max = 512) String secretRef) {
        IntegrationService.IntegrationConfigurationInput toInput() {
            return new IntegrationService.IntegrationConfigurationInput(
                    provider, displayName, workspaceExternalId, workspaceName, secretRef);
        }
    }

    record IntegrationStatusRequest(
            @NotNull com.unifiedsupportinbox.integration.IntegrationStatus status) {
    }
}
