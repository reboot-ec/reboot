ALTER TABLE users DROP CONSTRAINT chk_ad_password;
ALTER TABLE users ADD CONSTRAINT chk_auth_provider_password CHECK (
    (auth_provider = 'LOCAL' AND password_hash IS NOT NULL) OR
    (auth_provider IN ('ACTIVE_DIRECTORY', 'OIDC') AND password_hash IS NULL)
);
