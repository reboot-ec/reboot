-- Provision the role catalogue only. Administrative grants remain explicit.
INSERT INTO roles (name, description)
SELECT 'USER', 'Standard REBOOT account'
WHERE NOT EXISTS (SELECT 1 FROM roles WHERE name IN ('USER', 'ROLE_USER'));

INSERT INTO roles (name, description)
SELECT 'ADMIN', 'REBOOT administrator'
WHERE NOT EXISTS (SELECT 1 FROM roles WHERE name IN ('ADMIN', 'ROLE_ADMIN'));
