-- Tamper-evident audit chain: position, previous hash and this event's hash.
alter table audit_events add column if not exists occurred_ms bigint;
alter table audit_events add column if not exists seq bigint;
alter table audit_events add column if not exists prev_hash varchar(64);
alter table audit_events add column if not exists hash varchar(64);
create unique index if not exists audit_events_org_seq on audit_events(organization_id, seq);
