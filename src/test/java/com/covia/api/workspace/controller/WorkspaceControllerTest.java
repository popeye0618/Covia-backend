package com.covia.api.workspace.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.support.AuthWebTestConfig;
import com.covia.api.user.api.login.UserLoginQuery;
import com.covia.api.user.api.login.dto.LoginAccount;
import com.covia.api.workspace.entity.Workspace;
import com.covia.api.workspace.entity.WorkspaceMember;
import com.covia.api.workspace.enums.WorkspaceMemberStatus;
import com.covia.api.workspace.repository.WorkspaceMemberRepository;
import com.covia.api.workspace.repository.WorkspaceRepository;
import com.covia.api.workspace.service.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig({AuthWebTestConfig.class, WorkspaceController.class, WorkspaceService.class})
class WorkspaceControllerTest {

    private static final Long USER_ID = 42L;

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private UserLoginQuery userLoginQuery;

    @MockitoBean
    private WorkspaceMemberRepository memberRepository;

    @MockitoBean
    private WorkspaceRepository workspaceRepository;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void anonymousRequestCannotQueryWorkspaces() throws Exception {
        mvc.perform(get("/api/workspace"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(memberRepository, workspaceRepository);
    }

    @Test
    void queryUsesAuthenticatedUserAndReportsOwnershipForEachWorkspace() throws Exception {
        Workspace personal = Workspace.createPersonal(USER_ID, "내 공간");
        Workspace organization = Workspace.createOrganization(7L, "조직 공간");
        ReflectionTestUtils.setField(personal, "id", 10L);
        ReflectionTestUtils.setField(organization, "id", 20L);
        when(memberRepository.findAllWithWorkspace(USER_ID, WorkspaceMemberStatus.ACTIVE))
                .thenReturn(List.of(
                        WorkspaceMember.join(personal, USER_ID),
                        WorkspaceMember.join(organization, USER_ID)
                ));

        mvc.perform(get("/api/workspace")
                        .param("userId", "999")
                        .with(user(principal())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(10))
                .andExpect(jsonPath("$.data[0].workspaceType").value("PERSONAL"))
                .andExpect(jsonPath("$.data[0].isOwner").value(true))
                .andExpect(jsonPath("$.data[1].id").value(20))
                .andExpect(jsonPath("$.data[1].workspaceType").value("ORGANIZATION"))
                .andExpect(jsonPath("$.data[1].isOwner").value(false));

        verify(memberRepository).findAllWithWorkspace(USER_ID, WorkspaceMemberStatus.ACTIVE);
    }

    @Test
    void userWithoutMembershipsReceivesEmptyList() throws Exception {
        when(memberRepository.findAllWithWorkspace(USER_ID, WorkspaceMemberStatus.ACTIVE))
                .thenReturn(List.of());

        mvc.perform(get("/api/workspace").with(user(principal())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
    }

    private LoginUserDetails principal() {
        return new LoginUserDetails(new LoginAccount(
                USER_ID, "member@example.com", null, "USER", true
        ));
    }
}
