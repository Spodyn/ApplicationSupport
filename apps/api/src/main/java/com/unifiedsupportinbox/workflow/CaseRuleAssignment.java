package com.unifiedsupportinbox.workflow;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * DEC-ROUTING-RULES-001: the workflow entry point routing uses to give a just-created Case an owner. It applies the
 * administrative ASSIGN semantics inside the caller's transaction and is audited as a SYSTEM action.
 */
@Component
public class CaseRuleAssignment {

    private final CaseAdministrationService administration;

    CaseRuleAssignment(CaseAdministrationService administration) {
        this.administration = administration;
    }

    /** True when the Case was assigned; false when it was no longer unclaimed or the user is not eligible. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean assign(UUID caseId, UUID targetUserId, UUID ruleId, String correlationId) {
        return administration.assignByRule(caseId, targetUserId, ruleId, correlationId);
    }
}
