package com.unifiedsupportinbox.provider.whatsapp.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** DEC-WHATSAPP-CHANNEL-001: one Integration is one WhatsApp Business phone number. */
@Repository
class WhatsAppNumberRepository {

    private final JdbcClient jdbc;

    WhatsAppNumberRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record WhatsAppNumber(UUID integrationId, String phoneNumberId, String displayPhoneNumber, UUID defaultCustomerId,
            String displayName, String status, String secretRef, Instant connectedAt, String businessAccountId, boolean webhookRegistered) {}

    Optional<WhatsAppNumber> find(UUID integrationId) {
        return select("WHERE w.integration_id = :id").param("id", integrationId).query(this::map).optional();
    }

    Optional<WhatsAppNumber> findByPhoneNumberId(String phoneNumberId) {
        return select("WHERE w.phone_number_id = :phone").param("phone", phoneNumberId).query(this::map).optional();
    }

    List<WhatsAppNumber> enabled() {
        return select("WHERE i.status = 'ENABLED'").query(this::map).list();
    }

    boolean phoneNumberTaken(String phoneNumberId, UUID except) {
        return jdbc.sql("SELECT count(*) FROM whatsapp_numbers WHERE phone_number_id = :phone AND (CAST(:except AS uuid) IS NULL OR integration_id <> :except)")
                .param("phone", phoneNumberId).param("except", except).query(Long.class).single() > 0;
    }

    void insert(UUID integrationId, String phoneNumberId, String displayPhoneNumber, UUID defaultCustomerId) {
        jdbc.sql("""
                INSERT INTO whatsapp_numbers (integration_id, phone_number_id, display_phone_number, default_customer_id)
                VALUES (:id, :phone, :display, :customer)
                """).param("id", integrationId).param("phone", phoneNumberId).param("display", displayPhoneNumber)
                .param("customer", defaultCustomerId).update();
    }

    void update(UUID integrationId, String displayPhoneNumber, UUID defaultCustomerId) {
        jdbc.sql("""
                UPDATE whatsapp_numbers SET display_phone_number = :display, default_customer_id = :customer, updated_at = now()
                WHERE integration_id = :id
                """).param("id", integrationId).param("display", displayPhoneNumber).param("customer", defaultCustomerId).update();
    }

    void businessAccount(UUID integrationId, String businessAccountId) {
        jdbc.sql("UPDATE whatsapp_numbers SET business_account_id = :account WHERE integration_id = :id")
                .param("account", businessAccountId).param("id", integrationId).update();
    }

    void webhookRegistered(UUID integrationId, boolean registered) {
        jdbc.sql("UPDATE whatsapp_numbers SET webhook_registered = :registered WHERE integration_id = :id")
                .param("registered", registered).param("id", integrationId).update();
    }

    private JdbcClient.StatementSpec select(String where) {
        return jdbc.sql("""
                SELECT w.integration_id, w.phone_number_id, w.display_phone_number, w.default_customer_id, w.created_at,
                       w.business_account_id, w.webhook_registered,
                       i.display_name, i.status, i.secret_ref
                FROM whatsapp_numbers w JOIN integrations i ON i.id = w.integration_id
                """ + where);
    }

    private WhatsAppNumber map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new WhatsAppNumber(rs.getObject("integration_id", UUID.class), rs.getString("phone_number_id"),
                rs.getString("display_phone_number"), rs.getObject("default_customer_id", UUID.class),
                rs.getString("display_name"), rs.getString("status"), rs.getString("secret_ref"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getString("business_account_id"), rs.getBoolean("webhook_registered"));
    }
}
