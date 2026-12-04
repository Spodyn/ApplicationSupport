package com.unifiedsupportinbox.replies.internal;

import com.unifiedsupportinbox.replies.internal.SavedReplyService.SavedReplyCatalog;
import com.unifiedsupportinbox.replies.internal.SavedReplyService.SavedReplyInput;
import com.unifiedsupportinbox.replies.internal.SavedReplyService.SavedReplyView;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/saved-replies")
class SavedReplyController {

    private final SavedReplyService replies;

    SavedReplyController(SavedReplyService replies) {
        this.replies = replies;
    }

    record ArchiveRequest(boolean archived) { }

    @GetMapping
    ResponseEntity<SavedReplyCatalog> list(Authentication actor, @RequestParam(defaultValue = "false") boolean includeArchived) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(replies.list(actor, includeArchived));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    SavedReplyView create(Authentication actor, @RequestBody SavedReplyInput input) {
        return replies.create(actor, input);
    }

    @PutMapping("/{replyId}")
    SavedReplyView update(Authentication actor, @PathVariable UUID replyId, @RequestBody SavedReplyInput input) {
        return replies.update(actor, replyId, input);
    }

    @PutMapping("/{replyId}/archived")
    SavedReplyView archive(Authentication actor, @PathVariable UUID replyId, @RequestBody ArchiveRequest input) {
        return replies.archive(actor, replyId, input.archived());
    }

    @PostMapping("/{replyId}/usage")
    ResponseEntity<Void> recordUse(Authentication actor, @PathVariable UUID replyId) {
        replies.recordUse(actor, replyId);
        return ResponseEntity.noContent().build();
    }
}
