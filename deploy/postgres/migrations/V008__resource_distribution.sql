-- Skills, experts and connectors owned by the organization, plus scope assignments
-- and the device/installation reporting that proves distribution actually landed.
create table if not exists resource_assets (
  id varchar(36) primary key,
  organization_id varchar(36) not null references organizations(id),
  kind varchar(16) not null,
  name varchar(128) not null,
  description varchar(512) not null default '',
  version varchar(64) not null,
  manifest_json text not null,
  payload_json text not null,
  checksum varchar(64) not null,
  status varchar(16) not null default 'DRAFT',
  revision integer not null default 1,
  created_by varchar(36),
  created_at bigint not null,
  updated_at bigint not null,
  unique (organization_id, kind, name, version)
);
create table if not exists resource_assignments (
  id varchar(36) primary key,
  organization_id varchar(36) not null references organizations(id),
  asset_id varchar(36) not null references resource_assets(id),
  subject_type varchar(16) not null,
  subject_id varchar(36) not null,
  policy varchar(16) not null,
  created_by varchar(36),
  created_at bigint not null,
  unique (organization_id, asset_id, subject_type, subject_id)
);
create table if not exists member_devices (
  id varchar(36) primary key,
  organization_id varchar(36) not null references organizations(id),
  member_id varchar(36) not null references members(id),
  device_id varchar(128) not null,
  platform varchar(32) not null default '',
  client_version varchar(64) not null default '',
  status varchar(16) not null default 'ACTIVE',
  last_seen_at bigint not null,
  created_at bigint not null,
  unique (organization_id, member_id, device_id)
);
create table if not exists resource_installations (
  id varchar(36) primary key,
  organization_id varchar(36) not null references organizations(id),
  member_id varchar(36) not null,
  device_id varchar(128) not null,
  asset_id varchar(36) not null,
  version varchar(64) not null,
  state varchar(24) not null,
  reported_at bigint not null,
  unique (organization_id, device_id, asset_id)
);
