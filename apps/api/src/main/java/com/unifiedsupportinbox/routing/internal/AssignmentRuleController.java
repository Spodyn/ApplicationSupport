package com.unifiedsupportinbox.routing.internal;

import com.unifiedsupportinbox.routing.internal.AssignmentRuleAdminService.Catalog;
import com.unifiedsupportinbox.routing.internal.AssignmentRuleAdminService.RuleInput;
import com.unifiedsupportinbox.routing.internal.AssignmentRuleAdminService.RuleView;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/assignment-rules")
class AssignmentRuleController {

    private final AssignmentRuleAdminService rules;

    AssignmentRuleController(AssignmentRuleAdminService rules) {
        this.rules = rules;
    }

    record ReorderRequest(List<UUID> ruleIds) { }

    @GetMapping
    ResponseEntity<Catalog> list(Authentication actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rules.catalog(actor));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    RuleView create(Authentication actor, @RequestBody RuleInput input) {
        return rules.create(actor, input);
    }

    @PutMapping("/{ruleId}")
    RuleView update(Authentication actor, @PathVariable UUID ruleId, @RequestBody RuleInput input) {
        return rules.update(actor, ruleId, input);
    }

    @DeleteMapping("/{ruleId}")
    ResponseEntity<Void> delete(Authentication actor, @PathVariable UUID ruleId) {
        rules.delete(actor, ruleId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/order")
    Catalog reorder(Authentication actor, @RequestBody ReorderRequest input) {
        return rules.reorder(actor, input == null ? null : input.ruleIds());
    }
}
