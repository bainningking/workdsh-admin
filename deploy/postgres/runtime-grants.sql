-- Run as the schema/database maintenance owner after schema initialization.
-- Create sfwork_app with a deployment-managed password before this script.
-- Deliberately excludes CREATE, ownership and role/database administration.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO sfwork_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO sfwork_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO sfwork_app;

-- Schema history is maintenance-owned; runtime cannot alter migration evidence.
REVOKE INSERT, UPDATE, DELETE ON public.sfwork_schema_history FROM sfwork_app;
