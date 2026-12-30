-- DEC-PLATFORM-MAIL-001: row 1 is the company's own mail, row 2 the mail of the owner's console.
ALTER TABLE mail_settings DROP CONSTRAINT chk_mail_settings_singleton;
ALTER TABLE mail_settings ADD CONSTRAINT chk_mail_settings_scope CHECK (id IN (1, 2));
INSERT INTO mail_settings (id) VALUES (2);

ALTER TABLE mail_deliveries DROP CONSTRAINT chk_mail_deliveries_category;
ALTER TABLE mail_deliveries ADD CONSTRAINT chk_mail_deliveries_category
    CHECK (category IN ('ACCOUNT', 'NOTIFICATION', 'PLATFORM'));
ALTER TABLE mail_deliveries DROP CONSTRAINT chk_mail_deliveries_terminal_payload;
ALTER TABLE mail_deliveries ADD CONSTRAINT chk_mail_deliveries_terminal_payload
    CHECK (category = 'NOTIFICATION' OR status IN ('PENDING', 'SENDING') OR payload_ciphertext IS NULL);
