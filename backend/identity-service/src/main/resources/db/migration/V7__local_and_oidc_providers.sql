-- Never silently reassign an external identity or discard a role mapping.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM users WHERE auth_provider::text NOT IN ('LOCAL', 'OIDC'))
       OR EXISTS (SELECT 1 FROM ad_group_role_mappings) THEN
        RAISE EXCEPTION 'Migrate legacy identities and role mappings before upgrading';
    END IF;
END $$;

DROP TABLE ad_group_role_mappings;
ALTER TABLE users DROP CONSTRAINT chk_auth_provider_password;
ALTER TABLE users ALTER COLUMN auth_provider DROP DEFAULT;
ALTER TYPE auth_provider_enum RENAME TO legacy_provider_enum;
CREATE TYPE auth_provider_enum AS ENUM ('LOCAL', 'OIDC');
ALTER TABLE users ALTER COLUMN auth_provider TYPE auth_provider_enum
    USING auth_provider::text::auth_provider_enum;
ALTER TABLE users ALTER COLUMN auth_provider SET DEFAULT 'LOCAL';
DROP TYPE legacy_provider_enum;
ALTER TABLE users ADD CONSTRAINT chk_auth_provider_password CHECK (
    (auth_provider = 'LOCAL' AND password_hash IS NOT NULL) OR
    (auth_provider = 'OIDC' AND password_hash IS NULL)
);
