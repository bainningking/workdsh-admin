package com.techflag.workdsh.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:permissions;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "workdsh.bootstrap.admin-email=owner@permissions.test",
        "workdsh.bootstrap.admin-password=PermissionOwner123!"})
@AutoConfigureMockMvc
class PermissionMatrixTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired AuthService auth;

    private String login(String email, String password) throws Exception {
        var body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.token");
    }

    private String owner() throws Exception {
        return login("owner@permissions.test", "PermissionOwner123!");
    }

    /** Create a member through the API, then make it usable without the first-login password step. */
    private String seed(String ownerToken, String email, String role) throws Exception {
        mvc.perform(post("/api/admin/members").header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"displayName\":\"" + email + "\",\"role\":\"" + role + "\"}"))
                .andExpect(status().isCreated());
        db.update("update members set password_hash=?,must_change_password=false where email=?",
                auth.encode("PermissionMember123!"), email);
        return login(email, "PermissionMember123!");
    }

    @Test
    void matrixDefaultsGovernCapabilitiesAndOwnerControlsThem() throws Exception {
        String owner = owner();
        String admin = seed(owner, "admin@permissions.test", "ADMIN");
        String member = seed(owner, "member@permissions.test", "MEMBER");

        // Defaults: ADMIN manages members and resources, MEMBER may not read the admin surface.
        mvc.perform(get("/api/admin/members").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/resources/assets").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/members").header("Authorization", "Bearer " + member))
                .andExpect(status().isForbidden());

        // Owner revokes member.manage from ADMIN only.
        mvc.perform(put("/api/admin/permissions").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedRevision\":0,\"entries\":[{\"role\":\"ADMIN\",\"permission\":\"member.manage\",\"allowed\":false}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].admin").value(false));

        mvc.perform(get("/api/admin/members").header("Authorization", "Bearer " + admin))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("member.manage")));
        // The rest of the ADMIN capability set is untouched.
        mvc.perform(get("/api/admin/resources/assets").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());

        // Owner may grant a single read capability to MEMBER without granting anything else.
        mvc.perform(put("/api/admin/permissions").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedRevision\":0,\"entries\":[{\"role\":\"MEMBER\",\"permission\":\"audit.view\",\"allowed\":true}]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/audit").header("Authorization", "Bearer " + member))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/members").header("Authorization", "Bearer " + member))
                .andExpect(status().isForbidden());

        // Only OWNER edits the matrix; unknown permissions are rejected.
        mvc.perform(put("/api/admin/permissions").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"entries\":[]}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/permissions").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entries\":[{\"role\":\"ADMIN\",\"permission\":\"root.everything\",\"allowed\":true}]}"))
                .andExpect(status().isBadRequest());
    }
}
