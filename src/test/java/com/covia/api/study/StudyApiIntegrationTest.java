package com.covia.api.study;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
class StudyApiIntegrationTest {
    @Autowired WebApplicationContext context;
    @Autowired UserRegistration registration;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @MockitoSpyBean StudyMemberRepository members;
    private MockMvc mvc;
    private long leader;
    private long other;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        leader = register();
        other = register();
    }

    @AfterEach
    void cleanup() {
        for (var id : List.of(leader, other)) {
            jdbc.update("delete from studies where created_by_user_id=?", id);
        }
        for (var id : List.of(leader, other)) {
            jdbc.update("delete from auth_identities where user_id=?", id);
            jdbc.update("delete from users where id=?", id);
        }
    }

    @Test
    void newAccountStartsEmptyAndCreatesAnIndependentStudy() throws Exception {
        read(leader, "/api/studies").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        read(leader, "/api/workspace").andExpect(status().isNotFound());
        mvc.perform(get("/api/studies")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/studies").with(user(principal(leader)))).andExpect(status().isForbidden());

        long id = createId("{}");
        var result = read(leader, "/api/studies/" + id).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.myRole").value("LEADER"))
                .andExpect(jsonPath("$.data.leaderUserId").value(leader))
                .andExpect(jsonPath("$.data.title").value("Java"))
                .andExpect(jsonPath("$.data.purpose").value("서로 코드 리뷰하기"))
                .andExpect(jsonPath("$.data.allowedActions.length()").value(8))
                .andExpect(jsonPath("$.data.workspaceId").doesNotExist())
                .andExpect(jsonPath("$.data.operationMode").doesNotExist())
                .andExpect(jsonPath("$.data.archivedAt").doesNotExist())
                .andExpect(jsonPath("$.data.retentionExpiresAt").doesNotExist()).andReturn();
        var settings = json.readTree(result.getResponse().getContentAsByteArray()).at("/data/permissions");
        assertThat(settings.size()).isEqualTo(8);
        for (var key : List.of("CREATE_SESSION", "EDIT_SESSION", "START_SESSION", "END_SESSION",
                "SET_COMMON_TASK", "ASSIGN_PERSONAL_TASK")) {
            assertThat(settings.get(key).asString()).isEqualTo("ALL_MEMBERS");
        }
        assertThat(settings.get("REMOVE_STUDY_MEMBER").asString()).isEqualTo("LEADER_ONLY");
        assertThat(settings.get("REMOVE_VIDEO_PARTICIPANT").asString()).isEqualTo("LEADER_ONLY");
        assertThat(jdbc.queryForObject("select count(*) from study_members where study_id=?", Long.class, id)).isOne();
        read(other, "/api/studies").andExpect(jsonPath("$.data").isEmpty());
        read(other, "/api/studies/" + id).andExpect(status().isNotFound());
    }

    @Test
    void derivesActionsFromTheMembershipAndPolicyOfEachStudy() throws Exception {
        long a = createId("""
                {"CREATE_SESSION":"LEADER_AND_OPERATORS","REMOVE_VIDEO_PARTICIPANT":"LEADER_AND_OPERATORS"}
                """);
        long b = createId("{}");
        jdbc.update("insert into study_members(study_id,user_id,member_role) values (?,?,'OPERATOR'),(?,?,'MEMBER')",
                a, other, b, other);
        read(other, "/api/studies/" + a).andExpect(jsonPath("$.data.myRole").value("OPERATOR"))
                .andExpect(jsonPath("$.data.allowedActions", hasItem("CREATE_SESSION")))
                .andExpect(jsonPath("$.data.allowedActions", hasItem("REMOVE_VIDEO_PARTICIPANT")))
                .andExpect(jsonPath("$.data.allowedActions", not(hasItem("REMOVE_STUDY_MEMBER"))));
        jdbc.update("update study_members set member_role='MEMBER' where study_id=? and user_id=?", a, other);
        read(other, "/api/studies/" + a).andExpect(jsonPath("$.data.allowedActions", not(hasItem("CREATE_SESSION"))))
                .andExpect(jsonPath("$.data.allowedActions", hasItem("EDIT_SESSION")));
        read(other, "/api/studies/" + b).andExpect(jsonPath("$.data.allowedActions", hasItem("CREATE_SESSION")));
        jdbc.update("update study_members set member_status='REMOVED' where study_id=? and user_id=?", a, other);
        read(other, "/api/studies/" + a).andExpect(status().isNotFound());
        read(other, "/api/studies").andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(b));
        jdbc.update("update users set status='WITHDRAWN' where id=?", other);
        read(other, "/api/studies/" + b).andExpect(status().isNotFound());
        read(other, "/api/studies").andExpect(jsonPath("$.data").isEmpty());
        create(other, "{\"title\":\"X\",\"purpose\":\"Y\"}").andExpect(status().isForbidden());
    }

    @Test
    void rejectsInvalidPermissionsMissingPurposeAndClientAssignedAuthority() throws Exception {
        for (String policy : List.of("{\"REMOVE_STUDY_MEMBER\":\"ALL_MEMBERS\"}",
                "{\"REMOVE_VIDEO_PARTICIPANT\":\"ALL_MEMBERS\"}", "{\"EDIT_PERMISSIONS\":\"ALL_MEMBERS\"}",
                "{\"CREATE_SESSION\":null}", "{\"CREATE_SESSION\":0}", "{\"CREATE_SESSION\":\"BAD\"}")) {
            create(leader, body(policy)).andExpect(status().isBadRequest());
        }
        for (String field : List.of("\"leaderUserId\":99", "\"workspaceId\":42", "\"operationMode\":\"LEADER_LED\"")) {
            create(leader, "{\"title\":\"A\",\"purpose\":\"B\"," + field + "}").andExpect(status().isBadRequest());
        }
        create(leader, "{\"title\":\"A\",\"purpose\":\"   \"}").andExpect(status().isBadRequest());
        read(leader, "/api/studies").andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void rollsBackStudyAndMembershipWhenThePermissionInsertFailsAtFlush() throws Exception {
        doAnswer(call -> {
            StudyMember member = call.getArgument(0);
            jdbc.update("""
                    insert into study_action_permissions(study_id,action_name,allowed_scope)
                    values (?,'CREATE_SESSION','ALL_MEMBERS')
                    """, member.getStudy().getId());
            return call.callRealMethod();
        }).when(members).save(any(StudyMember.class));
        create(leader, body("{}")).andExpect(status().isInternalServerError());
        assertThat(jdbc.queryForObject("select count(*) from studies where created_by_user_id=?", Long.class, leader)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from study_members where user_id=?", Long.class, leader)).isZero();
    }

    @Test
    void archiveRoutesAreRemoved() throws Exception {
        read(leader, "/api/studies/archives").andExpect(status().isNotFound());
        read(leader, "/api/studies/archives/1").andExpect(status().isNotFound());
    }

    private long register() {
        return registration.registerEmail(UUID.randomUUID() + "@example.test", "test-hash", "테스트");
    }

    private LoginUserDetails principal(long id) {
        return new LoginUserDetails(new LoginAccount(id, "test@example.test", null, "USER", true));
    }

    private ResultActions read(long userId, String path) throws Exception {
        return mvc.perform(get(path).with(user(principal(userId))));
    }

    private ResultActions create(long userId, String body) throws Exception {
        return mvc.perform(post("/api/studies").with(user(principal(userId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String body(String permissions) {
        return "{\"title\":\" Java \",\"purpose\":\"서로 코드 리뷰하기\",\"permissions\":" + permissions + "}";
    }

    private long createId(String permissions) throws Exception {
        var response = create(leader, body(permissions)).andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).at("/data/id").asLong();
    }
}
