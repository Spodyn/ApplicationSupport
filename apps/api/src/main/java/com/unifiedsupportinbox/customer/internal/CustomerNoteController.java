package com.unifiedsupportinbox.customer.internal;

import com.unifiedsupportinbox.customer.internal.CustomerNoteService.CustomerNoteInput;
import com.unifiedsupportinbox.customer.internal.CustomerNoteService.CustomerNoteView;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers/{customerId}/note")
class CustomerNoteController {

    private final CustomerNoteService notes;

    CustomerNoteController(CustomerNoteService notes) {
        this.notes = notes;
    }

    @GetMapping
    ResponseEntity<CustomerNoteView> get(@PathVariable UUID customerId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(notes.get(customerId));
    }

    @PutMapping
    CustomerNoteView update(Authentication actor, @PathVariable UUID customerId, @RequestBody CustomerNoteInput input) {
        return notes.update(actor, customerId, input);
    }
}
