-- Recover only confirmed single documents whose message, delivery ledger and attachment agree.
INSERT INTO message_mutation_targets(message_id, provider_message_ref, conversation_id, context_type, credential_ref)
SELECT m.id, p.external_message_id::text, c.external_conversation_id, 'telegram-account-document', i.secret_ref
FROM telegram_account_delivery_parts p
JOIN messages m ON m.id = p.message_id
JOIN cases c ON c.id = m.case_id
JOIN integrations i ON i.id = c.integration_id
JOIN attachments a ON a.message_id = m.id AND a.id::text = p.part_key
WHERE i.provider = 'TELEGRAM' AND i.workspace_external_id = 'tdlib-account'
  AND m.kind = 'SUPPORT' AND NOT m.inbound AND m.deleted_at IS NULL
  AND m.delivery_status IN ('SENT', 'DELIVERED') AND COALESCE(btrim(m.body), '') = ''
  AND p.external_message_id::text = m.external_message_id
  AND p.external_message_id::text = a.provider_file_id
  AND NOT EXISTS (
    SELECT 1 FROM telegram_account_delivery_parts other
    WHERE other.message_id = m.id AND other.part_key <> p.part_key
  )
  AND NOT EXISTS (
    SELECT 1 FROM attachments other
    WHERE other.message_id = m.id AND other.id <> a.id
  )
ON CONFLICT (message_id) DO NOTHING;
