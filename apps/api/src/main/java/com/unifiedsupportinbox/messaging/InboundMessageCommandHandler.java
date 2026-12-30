package com.unifiedsupportinbox.messaging;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import java.time.Instant;
import java.util.UUID;

/**
 * Provider-neutral boundary between inbound provider adapters and the Case/Message domain.
 *
 * <p>Provider adapters own authentication and payload normalization. Downstream business logic
 * owns case grouping, message persistence, unread/SLA semantics and workflow effects.</p>
 */
@FunctionalInterface
public interface InboundMessageCommandHandler {

    Result handle(Command command);

    enum Mutation {
        CREATE,
        EDIT,
        DELETE
    }

    record Result(
            UUID messageId,
            UUID caseId,
            boolean created) {
    }

    record Command(
            UUID inboundEventId,
            UUID integrationId,
            UUID channelId,
            IntegrationProvider provider,
            String externalEventId,
            String externalChannelId,
            String externalMessageId,
            String externalThreadKey,
            String authorExternalId,
            String body,
            Mutation mutation,
            Instant providerOccurredAt,
            String correlationId,
            String authorName,
            MessageBodyFormat bodyFormat) {
        public Command {
            bodyFormat = bodyFormat == null ? MessageBodyFormat.PLAIN_TEXT : bodyFormat;
        }

        public Command(UUID inboundEventId, UUID integrationId, UUID channelId, IntegrationProvider provider,
                String externalEventId, String externalChannelId, String externalMessageId, String externalThreadKey,
                String authorExternalId, String body, Mutation mutation, Instant providerOccurredAt, String correlationId,
                String authorName) {
            this(inboundEventId, integrationId, channelId, provider, externalEventId, externalChannelId,
                    externalMessageId, externalThreadKey, authorExternalId, body, mutation, providerOccurredAt,
                    correlationId, authorName, MessageBodyFormat.PLAIN_TEXT);
        }

        /** The same command with a formatted body. */
        public Command withBody(RichText.Body formatted) {
            return new Command(inboundEventId, integrationId, channelId, provider, externalEventId, externalChannelId,
                    externalMessageId, externalThreadKey, authorExternalId, formatted.text(), mutation, providerOccurredAt,
                    correlationId, authorName, formatted.format());
        }

        public Command(UUID inboundEventId, UUID integrationId, UUID channelId, IntegrationProvider provider,
                String externalEventId, String externalChannelId, String externalMessageId, String externalThreadKey,
                String authorExternalId, String body, Mutation mutation, Instant providerOccurredAt, String correlationId) {
            this(inboundEventId, integrationId, channelId, provider, externalEventId, externalChannelId,
                    externalMessageId, externalThreadKey, authorExternalId, body, mutation, providerOccurredAt,
                    correlationId, null);
        }
    }
}
