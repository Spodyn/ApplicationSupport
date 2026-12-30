package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/messages/{messageId}/reactions")
class MessageReactionController {

    private final MessageReactionService reactions;

    MessageReactionController(MessageReactionService reactions) {
        this.reactions = reactions;
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void react(@PathVariable UUID messageId, @RequestBody Input input, Authentication authentication) {
        if (input == null || input.active() == null) throw ApiProblemException.validationFailed("A reaction and its state are required.");
        reactions.react(messageId, actor(authentication), input.emoji(), input.active());
    }

    private static UUID actor(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) throw ApiProblemException.authenticationRequired();
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException invalid) {
            throw ApiProblemException.authenticationRequired();
        }
    }

    record Input(String emoji, Boolean active) {}
}
