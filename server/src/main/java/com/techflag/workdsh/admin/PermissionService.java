package com.techflag.workdsh.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Capability matrix for the fixed roles.
 *
 * <p>Roles stay OWNER / ADMIN / MEMBER, but what an ADMIN or MEMBER may do is
 * configurable per organization. Rows are sparse overrides: no row means the
 * documented default, so upgrading an existing organization never silently
 * widens or narrows access. OWNER is always allowed everything and cannot be
 * configured, which keeps one role able to restore the matrix.
 */
@Service
public class PermissionService {
    public static final String MEMBER_MANAGE = "member.manage";
    public static final String DEPARTMENT_MANAGE = "department.manage";
    public static final String RESOURCE_MANAGE = "resource.manage";
    public static final String AUDIT_VIEW = "audit.view";
    public static final String SESSION_VIEW = "session.view";
    public static final String POLICY_MANAGE = "policy.manage";

    public static final List<String> PERMISSIONS = List.of(
            MEMBER_MANAGE, DEPARTMENT_MANAGE, RESOURCE_MANAGE, AUDIT_VIEW, SESSION_VIEW, POLICY_MANAGE);

    public static final List<String> CONFIGURABLE_ROLES = List.of("ADMIN", "MEMBER");

    private static final Map<String, Set<String>> DEFAULTS = Map.of(
            "ADMIN", Set.of(MEMBER_MANAGE, DEPARTMENT_MANAGE, RESOURCE_MANAGE, AUDIT_VIEW, SESSION_VIEW),
            "MEMBER", Set.of());

    private final JdbcTemplate db;

    public PermissionService(JdbcTemplate db) { this.db = db; }

    public record Row(String permission, boolean owner, boolean admin, boolean member) {}

    public boolean allowed(String organizationId, String role, String permission) {
        if (!PERMISSIONS.contains(permission)) return false;
        if ("OWNER".equals(role)) return true;
        if (!DEFAULTS.containsKey(role)) return false;
        var override = db.query("select allowed from organization_role_permissions where organization_id=? and role=? and permission=?",
                        (rs, n) -> rs.getBoolean("allowed"), organizationId, role, permission)
                .stream().findFirst();
        return override.orElseGet(() -> DEFAULTS.get(role).contains(permission));
    }

    public List<Row> matrix(String organizationId) {
        var rows = new ArrayList<Row>();
        for (var permission : PERMISSIONS) {
            rows.add(new Row(permission, true, allowed(organizationId, "ADMIN", permission),
                    allowed(organizationId, "MEMBER", permission)));
        }
        return rows;
    }

    /** Full replacement of the sparse overrides; OWNER can always restore defaults. */
    public List<Row> update(String organizationId, List<Entry> entries) {
        for (var entry : entries) {
            if (!CONFIGURABLE_ROLES.contains(entry.role())) throw new IllegalArgumentException("只能配置管理员与普通成员的权限");
            if (!PERMISSIONS.contains(entry.permission())) throw new IllegalArgumentException("未知权限：" + entry.permission());
        }
        var normalized = new LinkedHashMap<String, Boolean>();
        for (var entry : entries) normalized.put(entry.role() + "|" + entry.permission(), entry.allowed());
        db.update("delete from organization_role_permissions where organization_id=?", organizationId);
        for (var item : normalized.entrySet()) {
            var parts = item.getKey().split("\\|", 2);
            db.update("insert into organization_role_permissions(organization_id,role,permission,allowed) values(?,?,?,?)",
                    organizationId, parts[0], parts[1], item.getValue());
        }
        return matrix(organizationId);
    }

    public record Entry(String role, String permission, boolean allowed) {}
}
