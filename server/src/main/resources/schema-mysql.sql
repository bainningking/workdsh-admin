create table if not exists organizations (
  id varchar(36) primary key,
  name varchar(160) not null
);
create table if not exists members (
  id varchar(36) primary key,
  organization_id varchar(36) not null,
  email varchar(254) not null unique,
  display_name varchar(120) not null,
  role varchar(16) not null,
  password_hash varchar(100) not null,
  must_change_password boolean not null,
  active boolean not null,
  revision integer not null,
 foreign key (organization_id) references organizations(id)
);
create table if not exists auth_sessions (
  token_hash varchar(64) primary key,
  member_id varchar(36) not null,
  expires_at timestamp not null,
 foreign key (member_id) references members(id)
);
create table if not exists audit_events (
  id varchar(36) primary key,
  organization_id varchar(36) not null,
  actor_id varchar(36) not null,
  action varchar(80) not null,
  target_id varchar(36),
  occurred_at timestamp not null,
  occurred_ms bigint,
  seq bigint,
  prev_hash varchar(64),
  hash varchar(64)
);
create table if not exists collaboration_handoffs (
  id varchar(36) primary key,
  organization_id varchar(36) not null,
  sender_id varchar(36) not null,
  recipient_id varchar(36) not null,
  request_key varchar(128) not null,
  summary varchar(2000) not null,
  status varchar(16) not null,
  resolution varchar(2000),
  created_at timestamp not null,
  completed_at timestamp,
  unique(sender_id, request_key),
 foreign key (organization_id) references organizations(id),
 foreign key (sender_id) references members(id),
 foreign key (recipient_id) references members(id)
);
create index collaboration_handoff_inbox on collaboration_handoffs(organization_id,recipient_id,status,created_at);
create table if not exists collaboration_messages (
  id varchar(36) primary key,
  handoff_id varchar(36) not null,
  organization_id varchar(36) not null,
  author_id varchar(36) not null,
  request_key varchar(128) not null,
  content varchar(2000) not null,
  created_at timestamp not null,
  unique(handoff_id,author_id,request_key),
 foreign key (handoff_id) references collaboration_handoffs(id),
 foreign key (organization_id) references organizations(id),
 foreign key (author_id) references members(id)
);
create index collaboration_messages_thread on collaboration_messages(handoff_id,created_at);

create table if not exists collaboration_notifications (
  id varchar(36) primary key,
  organization_id varchar(36) not null,
  recipient_id varchar(36) not null,
  author_id varchar(36) not null,
  handoff_id varchar(36) not null,
  kind varchar(24) not null,
  preview varchar(240) not null,
  created_at timestamp not null,
  read_at timestamp,
 foreign key (organization_id) references organizations(id),
 foreign key (recipient_id) references members(id),
 foreign key (author_id) references members(id),
 foreign key (handoff_id) references collaboration_handoffs(id)
);
create index collaboration_notifications_member on collaboration_notifications(organization_id,recipient_id,read_at,created_at);

create table if not exists collaboration_materials (
  handoff_id varchar(36) primary key,
  payload longtext not null,
 foreign key (handoff_id) references collaboration_handoffs(id)
);

create table if not exists departments (
 id varchar(36) primary key,
 organization_id varchar(36) not null,
 parent_id varchar(36),
 name varchar(64) not null,
 revision integer not null default 1,
 foreign key (organization_id) references organizations(id)
);
create table if not exists member_profiles (
 member_id varchar(36) primary key,
 organization_id varchar(36) not null,
 department_id varchar(36),
 username varchar(64) unique,
 employee_number varchar(64),
 job_title varchar(64),
 foreign key (member_id) references members(id),
 foreign key (organization_id) references organizations(id)
);
create table if not exists organization_policies (
 organization_id varchar(36) primary key,
 directory_scope varchar(24) not null default 'ORGANIZATION',
 sharing_enabled boolean not null default true,
 revision integer not null default 1,
 foreign key (organization_id) references organizations(id)
);

create table if not exists member_secrets (
 organization_id varchar(36) not null,
 member_id varchar(36) not null,
 credential_ref varchar(128) character set ascii collate ascii_bin not null,
 encrypted_value text not null,
 primary key (organization_id,member_id,credential_ref),
 foreign key (organization_id) references organizations(id),
 foreign key (member_id) references members(id)
);

create table if not exists member_secret_records (
 organization_id varchar(36) not null,
 member_id varchar(36) not null,
 record_key varchar(255) character set ascii collate ascii_bin not null,
 revision bigint not null,
 kind varchar(16),
 encrypted_value longtext,
 primary key (organization_id,member_id,record_key),
 foreign key (organization_id) references organizations(id),
 foreign key (member_id) references members(id)
);

create table if not exists server_transport_records (
 record_key varchar(128) primary key,
 revision bigint not null,
 encrypted_value longtext not null
);


create table if not exists organization_model_gateway (organization_id varchar(128) primary key, access_hash varchar(64) not null unique);

create table if not exists organization_model_providers (organization_id varchar(128) primary key, revision bigint not null, providers_json text not null);

create table if not exists organization_model_gateway_keys (organization_id varchar(128) primary key, encrypted_key text not null);

-- Client-submitted Desktop visible text has its own immutable namespace.
create table if not exists member_desktop_body_sessions (
 organization_id varchar(36) not null,
 member_id varchar(36) not null,
 client_session_id varchar(128) character set ascii collate ascii_bin not null,
 device_id varchar(128) character set ascii collate ascii_bin not null,
 server_session_id varchar(128) character set ascii collate ascii_bin not null,
 created_at bigint not null,
 revision bigint not null default 0,
 record_count bigint not null default 0,
 deleted_at bigint not null default 0,
 primary key (organization_id,member_id,client_session_id),
 unique (organization_id,member_id,server_session_id),
 foreign key (organization_id) references organizations(id),
 foreign key (member_id) references members(id)
);
create table if not exists member_desktop_body_records (
 organization_id varchar(36) not null,
 member_id varchar(36) not null,
 client_session_id varchar(128) character set ascii collate ascii_bin not null,
 record_seq bigint not null,
 record_id varchar(128) character set ascii collate ascii_bin not null,
 role varchar(16) not null,
 body_text longtext not null,
 received_at bigint not null,
 primary key (organization_id,member_id,client_session_id,record_seq),
 unique (organization_id,member_id,client_session_id,record_id),
 foreign key (organization_id,member_id,client_session_id) references member_desktop_body_sessions(organization_id,member_id,client_session_id)
);
create table if not exists member_desktop_body_receipts (
 organization_id varchar(36) not null,
 member_id varchar(36) not null,
 client_session_id varchar(128) character set ascii collate ascii_bin not null,
 request_id varchar(128) character set ascii collate ascii_bin not null,
 revision bigint not null,
 payload_hash varchar(64) not null,
 record_count bigint not null,
 primary key (organization_id,member_id,client_session_id,request_id),
 unique (organization_id,member_id,client_session_id,revision),
 foreign key (organization_id,member_id,client_session_id) references member_desktop_body_sessions(organization_id,member_id,client_session_id)
);

create table if not exists resource_assets (
 id varchar(36) primary key,
 organization_id varchar(36) not null,
 kind varchar(16) not null,
 name varchar(128) not null,
 description varchar(512) not null default '',
 version varchar(64) not null,
 manifest_json longtext not null,
 payload_json longtext not null,
 checksum varchar(64) not null,
 status varchar(16) not null default 'DRAFT',
 revision int not null default 1,
 created_by varchar(36),
 submitted_by varchar(36),
 changelog varchar(1024),
 review_note varchar(512),
 reviewed_by varchar(36),
 reviewed_at bigint,
 supersedes varchar(36),
 created_at bigint not null,
 updated_at bigint not null,
 unique (organization_id, kind, name, version),
 foreign key (organization_id) references organizations(id)
);
create table if not exists resource_assignments (
 id varchar(36) primary key,
 organization_id varchar(36) not null,
 asset_id varchar(36) not null,
 subject_type varchar(16) not null,
 subject_id varchar(36) not null,
 policy varchar(16) not null,
 created_by varchar(36),
 created_at bigint not null,
 unique (organization_id, asset_id, subject_type, subject_id),
 foreign key (organization_id) references organizations(id),
 foreign key (asset_id) references resource_assets(id)
);
create table if not exists member_devices (
 id varchar(36) primary key,
 organization_id varchar(36) not null,
 member_id varchar(36) not null,
 device_id varchar(128) character set ascii collate ascii_bin not null,
 platform varchar(32) not null default '',
 client_version varchar(64) not null default '',
 status varchar(16) not null default 'ACTIVE',
 last_seen_at bigint not null,
 created_at bigint not null,
 unique (organization_id, member_id, device_id),
 foreign key (organization_id) references organizations(id),
 foreign key (member_id) references members(id)
);
create table if not exists resource_installations (
 id varchar(36) primary key,
 organization_id varchar(36) not null,
 member_id varchar(36) not null,
 device_id varchar(128) character set ascii collate ascii_bin not null,
 asset_id varchar(36) not null,
 version varchar(64) not null,
 state varchar(24) not null,
 reported_at bigint not null,
 unique (organization_id, device_id, asset_id),
 foreign key (organization_id) references organizations(id)
);


-- Migration for MySQL databases created before the audit chain existed.
alter table audit_events add column occurred_ms bigint null;
alter table audit_events add column seq bigint null;
alter table audit_events add column prev_hash varchar(64) null;
alter table audit_events add column hash varchar(64) null;

create unique index audit_events_org_seq on audit_events(organization_id, seq);

-- Per-organization capability overrides for the fixed roles. Absent rows fall
-- back to the documented defaults, so an upgrade never changes behavior.
create table if not exists organization_role_permissions (
 organization_id varchar(36) not null,
 role varchar(16) not null,
 permission varchar(48) not null,
 allowed boolean not null,
 primary key (organization_id, role, permission),
 foreign key (organization_id) references organizations(id)
);

alter table resource_assets add column submitted_by varchar(36) null;
alter table resource_assets add column changelog varchar(1024) null;
alter table resource_assets add column review_note varchar(512) null;
alter table resource_assets add column reviewed_by varchar(36) null;
alter table resource_assets add column reviewed_at bigint null;
alter table resource_assets add column supersedes varchar(36) null;
