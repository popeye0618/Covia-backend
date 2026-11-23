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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.study.lifecycle-enabled=false")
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

    @Test
    void leaderCanPatchIndividualFieldsAndClearDescription() throws Exception {
        long id = createId("{\"CREATE_SESSION\":\"LEADER_ONLY\"}");
        update(leader, id, """
                {"title":"  자바  ", "purpose":"  코드 리뷰  ", "description":"  매주 금요일  "}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("자바"))
                .andExpect(jsonPath("$.data.purpose").value("코드 리뷰"))
                .andExpect(jsonPath("$.data.description").value("매주 금요일"))
                .andExpect(jsonPath("$.data.myRole").value("LEADER"))
                .andExpect(jsonPath("$.data.permissions.CREATE_SESSION").value("LEADER_ONLY"));
        update(leader, id, "{\"purpose\":\"격주 코드 리뷰\"}").andExpect(status().isOk());
        read(leader, "/api/studies/" + id).andExpect(jsonPath("$.data.title").value("자바"))
                .andExpect(jsonPath("$.data.purpose").value("격주 코드 리뷰"))
                .andExpect(jsonPath("$.data.description").value("매주 금요일"));
        for (String clear : List.of("null", "\"   \"")) {
            update(leader, id, "{\"description\":\"소개\"}").andExpect(status().isOk());
            update(leader, id, "{\"description\":" + clear + "}").andExpect(status().isOk());
            read(leader, "/api/studies/" + id).andExpect(jsonPath("$.data.description").doesNotExist());
        }
    }

    @Test
    void editAuthorityBelongsOnlyToTheCurrentLeaderOfThisStudy() throws Exception {
        long id = createId("{}");
        String change = "{\"title\":\"새 이름\"}";
        update(other, id, change).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-001"));
        jdbc.update("insert into study_members(study_id,user_id) values (?,?)", id, other);
        update(other, id, change).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-005"));
        jdbc.update("update study_members set member_role='OPERATOR' where study_id=? and user_id=?", id, other);
        update(other, id, change).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-005"));
        jdbc.update("update studies set leader_user_id=? where id=?", other, id);
        update(leader, id, change).andExpect(status().isForbidden());
        read(leader, "/api/studies/" + id).andExpect(jsonPath("$.data.title").value("Java"));
        update(other, id, change).andExpect(status().isOk()).andExpect(jsonPath("$.data.leaderUserId").value(other));
    }

    @Test
    void concurrentPatchesOfDifferentFieldsAreBothPreserved() throws Exception {
        long id = createId("{}");
        var together = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var changes = List.of("{\"title\":\"새 이름\"}", "{\"purpose\":\"새 목적\"}");
            var tasks = changes.stream().<Callable<Void>>map(body -> () -> {
                together.await(5, TimeUnit.SECONDS);
                update(leader, id, body).andExpect(status().isOk());
                return null;
            }).toList();
            for (var result : pool.invokeAll(tasks, 10, TimeUnit.SECONDS)) {
                result.get();
            }
        }
        read(leader, "/api/studies/" + id).andExpect(jsonPath("$.data.title").value("새 이름"))
                .andExpect(jsonPath("$.data.purpose").value("새 목적"));
    }

    @Test
    void patchRequiresAuthenticationCsrfAndActiveAccess() throws Exception {
        long id = createId("{}");
        String change = "{\"title\":\"새 이름\"}";
        mvc.perform(patch("/api/studies/{id}", id).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(change)).andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/studies/{id}", id).with(user(principal(leader))).contentType(MediaType.APPLICATION_JSON)
                .content(change)).andExpect(status().isForbidden());
        update(leader, -1, change).andExpect(status().isNotFound());
        for (String state : List.of("LEFT", "REMOVED")) {
            jdbc.update("update study_members set member_status=? where study_id=? and user_id=?", state, id, leader);
            update(leader, id, change).andExpect(status().isNotFound());
        }
        jdbc.update("update study_members set member_status='ACTIVE' where study_id=? and user_id=?", id, leader);
        jdbc.update("update users set status='SUSPENDED' where id=?", leader);
        update(leader, id, change).andExpect(status().isNotFound());
        jdbc.update("update users set status='ACTIVE' where id=?", leader);
        jdbc.update("update studies set deleted_at=now() where id=?", id);
        update(leader, id, change).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select title from studies where id=?", String.class, id)).isEqualTo("Java");
    }

    @Test
    void invalidPatchIsRejectedInFull() throws Exception {
        long id = createId("{}");
        for (String body : List.of("{}", "null", "[]", "{\"title\":null}", "{\"purpose\":null}",
                "{\"title\":\" \"}", "{\"purpose\":\"\"}", "{\"title\":123}", "{\"description\":true}",
                "{\"title\":\"바뀌면 안 됨\",\"leaderUserId\":1}", "{\"permissions\":{}}", "{\"descriptionProvided\":true}",
                json.writeValueAsString(Map.of("title", "a".repeat(121))),
                json.writeValueAsString(Map.of("purpose", "a".repeat(256))),
                json.writeValueAsString(Map.of("title", "바뀌면 안 됨", "description", "a".repeat(2001))))) {
            update(leader, id, body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COM_ERR-001"));
        }
        read(leader, "/api/studies/" + id).andExpect(jsonPath("$.data.title").value("Java"))
                .andExpect(jsonPath("$.data.purpose").value("서로 코드 리뷰하기"))
                .andExpect(jsonPath("$.data.description").doesNotExist());
    }

    @Test
    void leaderChangesOnlySubmittedPermissionsAndMembersSeeThemOnTheNextRead() throws Exception {
        long a = createId("{\"SET_COMMON_TASK\":\"LEADER_ONLY\"}");
        long b = createId("{}");
        jdbc.update("insert into study_members(study_id,user_id) values (?,?),(?,?)", a, other, b, other);
        String changes = """
                {"permissions":{"CREATE_SESSION":"LEADER_AND_OPERATORS","REMOVE_VIDEO_PARTICIPANT":"LEADER_AND_OPERATORS"}}
                """;
        for (int attempt = 0; attempt < 2; attempt++) {
            updatePermissions(leader, a, changes).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.myRole").value("LEADER"))
                    .andExpect(jsonPath("$.data.allowedActions.length()").value(8))
                    .andExpect(jsonPath("$.data.permissions.SET_COMMON_TASK").value("LEADER_ONLY"))
                    .andExpect(jsonPath("$.data.permissions.EDIT_SESSION").value("ALL_MEMBERS"))
                    .andExpect(jsonPath("$.data.title").value("Java"));
        }
        read(other, "/api/studies/" + a)
                .andExpect(jsonPath("$.data.allowedActions", not(hasItem("CREATE_SESSION"))))
                .andExpect(jsonPath("$.data.allowedActions", hasItem("EDIT_SESSION")));
        read(other, "/api/studies/" + b)
                .andExpect(jsonPath("$.data.allowedActions", hasItem("CREATE_SESSION")));
        jdbc.update("update study_members set member_role='OPERATOR' where study_id=? and user_id=?", a, other);
        read(other, "/api/studies/" + a)
                .andExpect(jsonPath("$.data.allowedActions", hasItem("CREATE_SESSION")))
                .andExpect(jsonPath("$.data.allowedActions", hasItem("REMOVE_VIDEO_PARTICIPANT")))
                .andExpect(jsonPath("$.data.allowedActions", not(hasItem("REMOVE_STUDY_MEMBER"))));
        updatePermissions(leader, a, "{\"permissions\":{\"CREATE_SESSION\":\"LEADER_ONLY\"}}")
                .andExpect(status().isOk());
        read(other, "/api/studies/" + a).andExpect(jsonPath("$.data.allowedActions", not(hasItem("CREATE_SESSION"))));
        updatePermissions(leader, a, "{\"permissions\":{\"CREATE_SESSION\":\"ALL_MEMBERS\"}}")
                .andExpect(status().isOk());
        read(other, "/api/studies/" + a).andExpect(jsonPath("$.data.allowedActions", hasItem("CREATE_SESSION")));
        assertThat(jdbc.queryForObject("select count(*) from study_action_permissions where study_id=?", Long.class, a))
                .isEqualTo(8);
    }

    @Test
    void onlyTheCurrentLeaderCanChangePermissions() throws Exception {
        long id = createId("{}");
        String body = "{\"permissions\":{\"CREATE_SESSION\":\"LEADER_ONLY\"}}";
        updatePermissions(other, id, body).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-001"));
        jdbc.update("insert into study_members(study_id,user_id) values (?,?)", id, other);
        for (String role : List.of("MEMBER", "OPERATOR")) {
            jdbc.update("update study_members set member_role=? where study_id=? and user_id=?", role, id, other);
            updatePermissions(other, id, body).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("STUDY_ERR-005"));
        }
        jdbc.update("update studies set leader_user_id=? where id=?", other, id);
        updatePermissions(leader, id, body).andExpect(status().isForbidden());
        read(other, "/api/studies/" + id).andExpect(jsonPath("$.data.permissions.CREATE_SESSION").value("ALL_MEMBERS"));
        updatePermissions(other, id, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.permissions.CREATE_SESSION").value("LEADER_ONLY"));
    }

    @Test
    void permissionsRequireAuthenticationCsrfAndActiveAccess() throws Exception {
        long id = createId("{}");
        String body = "{\"permissions\":{\"CREATE_SESSION\":\"LEADER_ONLY\"}}";
        mvc.perform(patch("/api/studies/{id}/permissions", id).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/studies/{id}/permissions", id).with(user(principal(leader)))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        updatePermissions(leader, -1, body).andExpect(status().isNotFound());
        for (String state : List.of("LEFT", "REMOVED")) {
            jdbc.update("update study_members set member_status=? where study_id=? and user_id=?", state, id, leader);
            updatePermissions(leader, id, body).andExpect(status().isNotFound());
        }
        jdbc.update("update study_members set member_status='ACTIVE' where study_id=? and user_id=?", id, leader);
        jdbc.update("update users set status='WITHDRAWN' where id=?", leader);
        updatePermissions(leader, id, body).andExpect(status().isNotFound());
        jdbc.update("update users set status='ACTIVE' where id=?", leader);
        jdbc.update("update studies set deleted_at=now() where id=?", id);
        updatePermissions(leader, id, body).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("""
                select allowed_scope from study_action_permissions where study_id=? and action_name='CREATE_SESSION'
                """, String.class, id)).isEqualTo("ALL_MEMBERS");
    }

    @Test
    void invalidPermissionUpdatesAreRejectedAsAWhole() throws Exception {
        long id = createId("{\"END_SESSION\":\"LEADER_ONLY\"}");
        var before = read(leader, "/api/studies/" + id).andReturn().getResponse();
        var original = json.readTree(before.getContentAsByteArray()).at("/data/permissions");
        for (String body : List.of("{}", "{\"permissions\":null}", "{\"permissions\":{}}",
                "{\"permissions\":{\"DELETE_STUDY\":\"ALL_MEMBERS\"}}",
                "{\"permissions\":{\"CREATE_SESSION\":\"UNKNOWN\"}}",
                "{\"permissions\":{\"CREATE_SESSION\":0}}",
                "{\"permissions\":{\"CREATE_SESSION\":\"LEADER_ONLY\"},\"leaderUserId\":1}")) {
            updatePermissions(leader, id, body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COM_ERR-001"));
        }
        for (String invalid : List.of("\"REMOVE_STUDY_MEMBER\":\"ALL_MEMBERS\"",
                "\"REMOVE_VIDEO_PARTICIPANT\":\"ALL_MEMBERS\"", "\"EDIT_SESSION\":null")) {
            updatePermissions(leader, id, "{\"permissions\":{\"CREATE_SESSION\":\"LEADER_ONLY\"," + invalid + "}}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("STUDY_ERR-002"));
        }
        var after = read(leader, "/api/studies/" + id).andReturn().getResponse();
        assertThat(json.readTree(after.getContentAsByteArray()).at("/data/permissions")).isEqualTo(original);
    }

    @Test
    void concurrentPermissionChangesPreserveBothActions() throws Exception {
        long id = createId("{}");
        var together = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var changes = List.of("CREATE_SESSION", "SET_COMMON_TASK");
            var tasks = changes.stream().<Callable<Void>>map(action -> () -> {
                together.await(5, TimeUnit.SECONDS);
                updatePermissions(leader, id, "{\"permissions\":{\"" + action + "\":\"LEADER_ONLY\"}}")
                        .andExpect(status().isOk());
                return null;
            }).toList();
            for (var result : pool.invokeAll(tasks, 10, TimeUnit.SECONDS)) {
                result.get();
            }
        }
        read(leader, "/api/studies/" + id).andExpect(jsonPath("$.data.permissions.CREATE_SESSION").value("LEADER_ONLY"))
                .andExpect(jsonPath("$.data.permissions.SET_COMMON_TASK").value("LEADER_ONLY"))
                .andExpect(jsonPath("$.data.permissions.EDIT_SESSION").value("ALL_MEMBERS"));
    }

    @Test
    void disabledLifecycleRoutesStillEnforceClosureOnExistingApis() throws Exception {
        long id = createId("{}");
        mvc.perform(post("/api/studies/{id}/close", id).with(user(principal(leader))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedLeaderVersion\":0}"))
                .andExpect(status().isNotFound());
        // 같은 DB를 사용하는 다른 서버에서 종료한 경우다.
        jdbc.update("update studies set closed_at=now(6) where id=?", id);
        read(leader, "/api/studies/" + id).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CLOSED"));
        update(leader, id, "{\"title\":\"변경\"}").andExpect(status().isConflict());
        updatePermissions(leader, id, "{\"permissions\":{\"CREATE_SESSION\":\"ALL_MEMBERS\"}}")
                .andExpect(status().isConflict());
    }

    private ResultActions updatePermissions(long userId, long id, String body) throws Exception {
        return mvc.perform(patch("/api/studies/{id}/permissions", id).with(user(principal(userId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions update(long userId, long id, String body) throws Exception {
        return mvc.perform(patch("/api/studies/{id}", id).with(user(principal(userId))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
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
