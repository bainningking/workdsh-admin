create table if not exists organization_role_permissions (
  organization_id varchar(36) not null references organizations(id),
  role varchar(16) not null,
  permission varchar(48) not null,
  allowed boolean not null,
  primary key (organization_id, role, permission)
);
