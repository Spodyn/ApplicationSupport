package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import com.unifiedsupportinbox.provider.email.internal.ImapGateway.Fetched;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Durably accepts one fetched e-mail: discovers its sender as a channel (mapped to the mailbox's default
 * Customer on first contact) and stores the normalized message as an inbound event in one transaction.
 */
@Service
class EmailInboundIntake {

    static final String PROVIDER = "EMAIL";
    private final InboundEventStore events;
    private final ChannelDiscovery channels;
    private final ObjectMapper json;

    EmailInboundIntake(InboundEventStore events, ChannelDiscovery channels, ObjectMapper json) {
        this.events = events;
        this.channels = channels;
        this.json = json;
    }

    @Transactional
    void accept(Mailbox mailbox, long uidValidity, Fetched fetched) {
        var email = fetched.email();
        String name = email.senderName() == null ? email.senderAddress()
                : EmailParser.clean(email.senderName() + " <" + email.senderAddress() + ">", 255);
        channels.upsert(new DiscoveredChannel(mailbox.integrationId(), email.senderAddress(), name,
                ChannelGroupingStrategy.EMAIL_THREAD, true, fetched.receivedAt(),
                "{\"emailSender\":true}", mailbox.defaultCustomerId()));

        ObjectNode payload = json.createObjectNode()
                .put("emailMessage", email.messageKey())
                .put("sender", email.senderAddress())
                .put("senderName", email.senderName())
                .put("subject", email.subject())
                .put("text", email.text())
                .put("receivedAt", fetched.receivedAt().toString())
                .put("uidValidity", uidValidity)
                .put("uid", fetched.uid());
        ArrayNode references = payload.putArray("references");
        email.referenceKeys().forEach(references::add);
        ArrayNode attachments = payload.putArray("attachments");
        email.attachments().forEach(part -> attachments.addObject()
                .put("part", part.partPath())
                .put("name", part.filename())
                .put("type", part.contentType())
                .put("size", part.sizeBytes()));
        events.persistAuthenticated(PROVIDER, mailbox.integrationId(), email.messageKey(), payload.toString(),
                UUID.randomUUID().toString());
    }
}
