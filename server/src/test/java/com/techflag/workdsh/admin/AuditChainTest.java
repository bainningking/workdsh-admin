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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:audit-chain;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "workdsh.bootstrap.admin-email=admin@audit-chain.test",
        "workdsh.bootstrap.admin-password=AuditChainFixture123!"})
@AutoConfigureMockMvc
class AuditChainTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired AuthService auth;
    @Autowired AuditService audit;

    private String token() throws Exception {
        var body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin@audit-chain.test\",\"password\":\"AuditChainFixture123!\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.token");
    }

    @Test
    void chainVerifiesAndDetectsTampering() throws Exception {
        var actor = auth.actor("Bearer " + token());
        audit.record(actor, "test.first", "target-1");
        audit.record(actor, "test.second", "target-2");
        audit.record(actor, "test.third", "target-3");

        mvc.perform(get("/api/admin/audit/verify").header("Authorization", "Bearer " + token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.brokenAt").value(org.hamcrest.Matchers.nullValue()));

        // Rows are contiguous and each links to its predecessor.
        var rows = db.query("select seq,prev_hash,hash from audit_events where organization_id=? order by seq",
                (rs, n) -> new String[]{String.valueOf(rs.getLong("seq")), rs.getString("prev_hash"), rs.getString("hash")},
                actor.organizationId());
        for (int i = 1; i < rows.size(); i++) {
            org.junit.jupiter.api.Assertions.assertEquals(rows.get(i - 1)[2], rows.get(i)[1],
                    "event " + i + " must link to the previous hash");
        }

        // Editing one recorded action breaks verification from that position on.
        String edited = db.queryForObject("select id from audit_events where action='test.second' and organization_id=?",
                String.class, actor.organizationId());
        db.update("update audit_events set action='test.tampered' where id=?", edited);
        mvc.perform(get("/api/admin/audit/verify").header("Authorization", "Bearer " + token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.brokenAt").isNumber());
    }

    @Test
    void listFiltersAndExportsCsv() throws Exception {
        var actor = auth.actor("Bearer " + token());
        audit.record(actor, "test.export-one", "target-a");
        audit.record(actor, "test.export-two", "target-b");

        mvc.perform(get("/api/admin/audit").param("action", "test.export-two")
                        .header("Authorization", "Bearer " + token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].action").value("test.export-two"))
                .andExpect(jsonPath("$[0].seq").isNumber())
                .andExpect(jsonPath("$[0].hash").isString());

        mvc.perform(get("/api/admin/audit/export").header("Authorization", "Bearer " + token()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("seq,occurredAt,actor,actorName,action,targetId,hash")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("test.export-one")));

        // Members never reach the audit surface.
        mvc.perform(get("/api/admin/audit/verify")).andExpect(status().isUnauthorized());
    }
}
