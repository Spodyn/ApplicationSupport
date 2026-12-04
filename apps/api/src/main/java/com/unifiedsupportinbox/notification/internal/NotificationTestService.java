package com.unifiedsupportinbox.notification.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.notification.NotificationDeliveryGateway;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DEC-SCREEN-REVIEW-P2-001 (#46): sends one synthetic test alert to a configured destination so an administrator can
 * check the target before a real SLA alert. The provider call runs outside any database transaction and the
 * message carries no Case data. The result is reported as-is, including an unavailable provider adapter.
 */
@Service
class NotificationTestService {

    static final String TEST_EVENT = "TEST_ALERT";
    private static final String MANAGE_NOTIFICATIONS = "manage_notifications";

    private final NotificationRepository notifications;
    private final NotificationDeliveryGateway gateway;
    private final AuditEventStore auditEvents;
    private final TransactionTemplate transactions;

    NotificationTestService(NotificationRepository notifications, NotificationDeliveryGateway gateway,
            AuditEventStore auditEvents, PlatformTransactionManager transactionManager) {
        this.notifications = notifications;
        this.gateway = gateway;
        this.auditEvents = auditEvents;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    TestResult send(Authentication actor, UUID destinationId) {
        boolean allowed = actor != null && actor.isAuthenticated() && actor.getAuthorities().stream()
                .anyMatch(authority -> MANAGE_NOTIFICATIONS.equals(authority.getAuthority()));
        if (!allowed) throw ApiProblemException.accessDenied();
        DestinationRecord destination = notifications.findDestination(destinationId)
                .orElseThrow(() -> ApiProblemException.notFound("Notification destination was not found."));
        UUID attempt = UUID.randomUUID();
        NotificationDeliveryGateway.DeliveryResult result = gateway.deliver(new NotificationDeliveryGateway.DeliveryCommand(
                attempt, "notification-test:" + attempt, destination.id(), destination.provider(), destination.integrationId(),
                destination.targetRef(), TEST_EVENT, "INFO", "{\"test\":true}", "notification-test-" + attempt));
        boolean sent = result.outcome() == NotificationDeliveryGateway.Outcome.SENT;
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("provider", destination.provider().name());
        snapshot.put("targetRef", destination.targetRef());
        snapshot.put("outcome", result.outcome().name());
        if (result.errorCode() != null) snapshot.put("errorCode", result.errorCode());
        transactions.executeWithoutResult(status -> auditEvents.append(AuditActors.type(actor), AuditActors.userId(actor),
                "NOTIFICATION_DESTINATION_TESTED", "NOTIFICATION_DESTINATION", destination.id(), null, snapshot));
        return new TestResult(sent, sent ? null : result.errorCode());
    }

    record TestResult(boolean sent, String errorCode) {
    }
}
