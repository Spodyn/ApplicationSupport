package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.audit.AppLog;
import com.unifiedsupportinbox.messaging.MessageDeliveryChanged;
import com.unifiedsupportinbox.messaging.MessageDeliveryStatus;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Shows in App Logs whether the channel accepted a reply (DEC-LOG-VIEWS-001). Commits together with the delivery state. */
@Component
class MessageDeliveryLog {
    private final AppLog log;
    private final JdbcTemplate jdbc;

    MessageDeliveryLog(AppLog log, JdbcTemplate jdbc) {
        this.log = log;
        this.jdbc = jdbc;
    }

    @EventListener
    void onDeliveryChanged(MessageDeliveryChanged event) {
        boolean sent = event.deliveryStatus() == MessageDeliveryStatus.SENT || event.deliveryStatus() == MessageDeliveryStatus.DELIVERED;
        if (!sent && event.errorCode() == null) return;
        String action = sent ? "MESSAGE_SENT" : event.deliveryStatus() == MessageDeliveryStatus.FAILED ? "MESSAGE_DELIVERY_FAILED" : "MESSAGE_DELIVERY_RETRY";
        UUID author = jdbc.query("SELECT author_user_id FROM messages WHERE id = ?", (rs, row) -> rs.getObject(1, UUID.class), event.messageId())
                .stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
        Map<String, Object> details = new LinkedHashMap<>();
        if (event.nextRetryAt() != null) details.put("nextRetryAt", event.nextRetryAt().toString());
        log.append(new AppLog.Entry(author, action, "MESSAGE", event.messageId(), event.caseId(), !sent, event.errorCode(), null,
                event.correlationId(), details));
    }
}
