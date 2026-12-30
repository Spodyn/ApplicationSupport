-- DEC-ROLES-001: Superadmin, Admin, User and Custom. Administrators hold every permission of their company; only a
-- custom account has individually chosen ones.
ALTER TABLE users DROP CONSTRAINT ck_users_role;
ALTER TABLE users ADD CONSTRAINT ck_users_role CHECK (role IN ('USER', 'CUSTOM', 'ADMIN', 'SUPERADMIN'));

-- An administrator limited to some permissions, without user management, becomes a custom account.
UPDATE users u SET role = 'CUSTOM'
WHERE u.role = 'ADMIN'
  AND NOT EXISTS (SELECT 1 FROM platform_operators o WHERE o.user_id = u.id)
  AND EXISTS (SELECT 1 FROM user_permissions p WHERE p.user_id = u.id)
  AND NOT EXISTS (SELECT 1 FROM user_permissions p WHERE p.user_id = u.id AND p.permission_code = 'manage_users');

UPDATE users SET role = 'SUPERADMIN' WHERE id IN (SELECT user_id FROM platform_operators);

INSERT INTO user_permissions (user_id, permission_code)
SELECT u.id, p.code FROM users u CROSS JOIN permissions p WHERE u.role IN ('ADMIN', 'SUPERADMIN')
ON CONFLICT (user_id, permission_code) DO NOTHING;
