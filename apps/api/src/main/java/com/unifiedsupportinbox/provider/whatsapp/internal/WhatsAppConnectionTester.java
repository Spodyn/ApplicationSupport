package com.unifiedsupportinbox.provider.whatsapp.internal;

import com.unifiedsupportinbox.integration.IntegrationConnectionTester;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import java.util.Arrays;
import org.springframework.stereotype.Component;

/** The generic "Test connection" action for a WhatsApp number: the stored token must still read the number. */
@Component
class WhatsAppConnectionTester implements IntegrationConnectionTester {

    private final WhatsAppNumberRepository numbers;
    private final WhatsAppSecrets secrets;
    private final WhatsAppGraphClient graph;

    WhatsAppConnectionTester(WhatsAppNumberRepository numbers, WhatsAppSecrets secrets, WhatsAppGraphClient graph) {
        this.numbers = numbers;
        this.secrets = secrets;
        this.graph = graph;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.WHATSAPP;
    }

    @Override
    public Result test(Request request) {
        var number = numbers.find(request.integrationId()).orElse(null);
        if (number == null) return new Result(Outcome.UNAVAILABLE, "WHATSAPP_NUMBER_REMOVED");
        byte[] token = secrets.resolve(number.secretRef(), WhatsAppSecrets.ACCESS_TOKEN_NAME).orElse(null);
        if (token == null) return new Result(Outcome.UNAUTHORIZED, "WHATSAPP_TOKEN_MISSING");
        try {
            WhatsAppGraphClient.Response response = graph.phoneNumber(token, number.phoneNumberId());
            if (response.ok()) return Result.success();
            if (response.status() == 408) return Result.timeout();
            if (response.status() == 401 || Integer.valueOf(190).equals(response.errorCode())) {
                return new Result(Outcome.UNAUTHORIZED, "WHATSAPP_TOKEN_INVALID");
            }
            if (response.status() == 400 || response.status() == 403 || response.status() == 404) {
                return new Result(Outcome.UNAUTHORIZED, "WHATSAPP_NUMBER_NOT_ACCESSIBLE");
            }
            return Result.unavailable();
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }
}
