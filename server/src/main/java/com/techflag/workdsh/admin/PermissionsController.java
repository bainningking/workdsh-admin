package com.techflag.workdsh.admin;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Reads and edits the organization capability matrix. Only OWNER may change it. */
@RestController
@RequestMapping("/api/admin/permissions")
public class PermissionsController {
    private final AuthService auth;
    private final PermissionService permissions;
    private final AuditService audit;

    public PermissionsController(AuthService auth, PermissionService permissions, AuditService audit) {
        this.auth = auth; this.permissions = permissions; this.audit = audit;
    }

    public record Matrix(List<PermissionService.Row> rows, List<String> permissions) {}
    public record Update(List<PermissionService.Entry> entries, int expectedRevision) {}

    @GetMapping
    public Matrix read(@RequestHeader(value = "Authorization", required = false) String bearer) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        auth.requireAdmin(actor);
        return new Matrix(permissions.matrix(actor.organizationId()), PermissionService.PERMISSIONS);
    }

    @PutMapping
    @Transactional
    public Matrix update(@RequestHeader(value = "Authorization", required = false) String bearer,
                         @RequestBody Update update) {
        var actor = auth.actor(bearer);
        auth.requireReady(actor);
        if (!actor.role().equals("OWNER")) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有组织所有者可以修改权限矩阵");
        try {
            var rows = permissions.update(actor.organizationId(), update.entries());
            audit.record(actor, "organization.permissions.updated", actor.organizationId());
            return new Matrix(rows, PermissionService.PERMISSIONS);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
