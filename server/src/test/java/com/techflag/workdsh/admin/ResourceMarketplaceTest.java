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
        "spring.datasource.url=jdbc:h2:mem:marketplace;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "workdsh.bootstrap.admin-email=owner@market.test",
        "workdsh.bootstrap.admin-password=MarketOwner123!"})
@AutoConfigureMockMvc
class ResourceMarketplaceTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired AuthService auth;

    private String login(String email, String password) throws Exception {
        var body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(body, "$.token");
    }

    private String owner() throws Exception { return login("owner@market.test", "MarketOwner123!"); }

    private String member(String owner, String email) throws Exception {
        mvc.perform(post("/api/admin/members").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"displayName\":\"" + email + "\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated());
        db.update("update members set password_hash=?,must_change_password=false where email=?",
                auth.encode("MarketMember123!"), email);
        return login(email, "MarketMember123!");
    }

    private String body(String kind, String name, String version, String changelog, int revision) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("kind", kind);
        body.put("name", name);
        body.put("description", "团队周报模板");
        body.put("version", version);
        body.put("changelog", changelog);
        body.put("manifest", "{\"entry\":\"SKILL.md\"}");
        body.put("payload", "{\"files\":{\"SKILL.md\":\"# " + name + " " + version + "\"}}");
        body.put("expectedRevision", revision);
        return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body);
    }

    @Test
    void membersSubmitAndOnlyReviewersDecideWhatIsPublished() throws Exception {
        String owner = owner();
        String author = member(owner, "author@market.test");
        String other = member(owner, "other@market.test");

        // Author creates a draft, then submits it for review.
        var created = mvc.perform(post("/api/member/resources/submissions").header("Authorization", "Bearer " + author)
                        .contentType(MediaType.APPLICATION_JSON).content(body("SKILL", "市场周报", "1.0.0", "首版", 0)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.submittedBy").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String v1 = com.jayway.jsonpath.JsonPath.read(created, "$.id");

        mvc.perform(post("/api/member/resources/submissions/" + v1 + "/submit").header("Authorization", "Bearer " + author))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUBMITTED"));

        // A member cannot review, and another member cannot edit someone else's submission.
        mvc.perform(get("/api/admin/resources/reviews").header("Authorization", "Bearer " + author))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/resources/reviews/" + v1 + "/approve").header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"));
        mvc.perform(put("/api/member/resources/submissions/" + v1).header("Authorization", "Bearer " + other)
                        .contentType(MediaType.APPLICATION_JSON).content(body("SKILL", "市场周报", "1.0.0", "篡改", 1)))
                .andExpect(status().isForbidden());

        // Submission is visible to the author and the review queue is empty afterwards.
        mvc.perform(get("/api/member/resources/submissions").header("Authorization", "Bearer " + author))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("PUBLISHED"));
        mvc.perform(get("/api/admin/resources/reviews").header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        // A rejected version stays editable and can be resubmitted.
        var second = mvc.perform(post("/api/member/resources/submissions").header("Authorization", "Bearer " + author)
                        .contentType(MediaType.APPLICATION_JSON).content(body("SKILL", "市场周报", "2.0.0", "第二版", 0)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String v2 = com.jayway.jsonpath.JsonPath.read(second, "$.id");
        mvc.perform(post("/api/member/resources/submissions/" + v2 + "/submit").header("Authorization", "Bearer " + author))
                .andExpect(status().isOk());
        mvc.perform(post("/api/admin/resources/reviews/" + v2 + "/reject").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"请补充示例\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.reviewNote").value("请补充示例"));
        mvc.perform(post("/api/member/resources/submissions/" + v2 + "/submit").header("Authorization", "Bearer " + author))
                .andExpect(status().isOk());
        mvc.perform(post("/api/admin/resources/reviews/" + v2 + "/approve").header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.supersedes").value(v1));

        // Version 1 is retired and the history endpoint lists both versions.
        mvc.perform(get("/api/admin/resources/assets/" + v2 + "/versions").header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].version").value("2.0.0"))
                .andExpect(jsonPath("$[1].status").value("RETIRED"));

        // Only the approved version is assignable and delivered to members.
        mvc.perform(put("/api/admin/resources/assignments").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetId\":\"" + v1 + "\",\"subjectType\":\"ORGANIZATION\",\"subjectId\":\"\",\"policy\":\"REQUIRED\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/resources/assignments").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetId\":\"" + v2 + "\",\"subjectType\":\"ORGANIZATION\",\"subjectId\":\"\",\"policy\":\"REQUIRED\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/member/resources").header("Authorization", "Bearer " + author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assets[0].name").value("市场周报"))
                .andExpect(jsonPath("$.assets[0].version").value("2.0.0"));

        // Every step is auditable.
        mvc.perform(get("/api/admin/audit").header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.action=='resource.submission.submitted')]").exists())
                .andExpect(jsonPath("$[?(@.action=='resource.submission.approved')]").exists())
                .andExpect(jsonPath("$[?(@.action=='resource.submission.rejected')]").exists());
    }
}
