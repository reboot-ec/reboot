\set ON_ERROR_STOP on

SELECT 'CREATE ROLE publication_user LOGIN'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'publication_user')
\gexec

-- RDS administrators cannot set superuser, replication or bypass attributes.
-- Refuse to reuse a privileged role instead of changing its password.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'publication_user'
             AND (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)) THEN
    RAISE EXCEPTION 'Unexpected privileged application role';
  END IF;
END $$;
ALTER ROLE publication_user LOGIN NOINHERIT;

\password publication_user

REVOKE CONNECT ON DATABASE postgres FROM PUBLIC;
GRANT CONNECT ON DATABASE postgres TO pub_admin;
REVOKE CONNECT ON DATABASE template1 FROM PUBLIC;
GRANT CONNECT ON DATABASE template1 TO pub_admin;

REVOKE ALL ON DATABASE publication_db FROM PUBLIC;
GRANT CONNECT ON DATABASE publication_db TO publication_user;
\connect publication_db

REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO publication_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO publication_user;
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO publication_user;

ALTER DEFAULT PRIVILEGES FOR ROLE pub_admin IN SCHEMA public
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO publication_user;
ALTER DEFAULT PRIVILEGES FOR ROLE pub_admin IN SCHEMA public
  GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO publication_user;
