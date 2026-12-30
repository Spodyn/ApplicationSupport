-- DEC-PRODUCT-NAME-001: the product is called HDInbox. A name the organization chose itself stays.
ALTER TABLE organization_settings ALTER COLUMN organization_name SET DEFAULT 'HDInbox';
-- Nobody is told to refresh: the realtime hint of this table would leave an event in every new database.
ALTER TABLE organization_settings DISABLE TRIGGER USER;
UPDATE organization_settings SET organization_name = 'HDInbox' WHERE organization_name = 'Unified Support Inbox';
ALTER TABLE organization_settings ENABLE TRIGGER USER;
