-- Marketplace submissions: authorship, changelog, review decision and the
-- superseded version link.
alter table resource_assets add column if not exists submitted_by varchar(36);
alter table resource_assets add column if not exists changelog varchar(1024);
alter table resource_assets add column if not exists review_note varchar(512);
alter table resource_assets add column if not exists reviewed_by varchar(36);
alter table resource_assets add column if not exists reviewed_at bigint;
alter table resource_assets add column if not exists supersedes varchar(36);
