package com.unifiedsupportinbox.identity;

import java.util.UUID;

/** Asks a signed-in person for a fresh authenticator code before a dangerous operation. */
public interface StepUpVerification {

    /** Fails unless the code is current, unused and belongs to this person; attempts are limited. */
    void require(UUID userId, String code);
}
