package com.reboot.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reboot.identity.model.AuthProvider;
import com.reboot.identity.model.Role;
import com.reboot.identity.model.User;
import com.reboot.identity.repository.PasswordResetTokenRepository;
import com.reboot.identity.repository.RefreshSessionRepository;
import com.reboot.identity.repository.RoleRepository;
import com.reboot.identity.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class IdentityServiceIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PasswordResetTokenRepository resetTokens;
    @Autowired private RefreshSessionRepository sessions;
    @Autowired private PasswordEncoder passwords;

    private User profile;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:identity-it;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT="
                        + "CREATE DOMAIN IF NOT EXISTS auth_provider_enum AS VARCHAR(50)\\;"
                        + "CREATE DOMAIN IF NOT EXISTS user_status_enum AS VARCHAR(50)\\;"
                        + "CREATE DOMAIN IF NOT EXISTS client_type_enum AS VARCHAR(50)");
        registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        registry.add("spring.flyway.enabled", () -> "false");
        registry.add("jwt.secret", () -> "integration-test-secret-longer-than-thirty-two-bytes");
    }

    @BeforeEach
    void setUpDatabase() {
        resetTokens.deleteAll();
        sessions.deleteAll();
        users.deleteAll();
        roles.deleteAll();

        Role role = new Role();
        role.setName("USER");
        role.setDescription("Test user");
        profile = new User();
        profile.setUsername("qa-user");
        profile.setEmail("qa-user@example.test");
        profile.setFullName("QA User");
        profile.setAuthProvider(AuthProvider.LOCAL);
        profile.setPasswordHash(passwords.encode("qa-password"));
        profile.getRoles().add(roles.save(role));
        profile = users.save(profile);
    }

    @Test
    void localCredentialsStillAuthorizeTheExistingProfile() throws Exception {
        mvc.perform(get("/api/v1/identity/me").header("Authorization", "Bearer " + login()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(profile.getId().toString()))
                .andExpect(jsonPath("$.data.roles[0]").value("USER"));
    }

    @Test
    void rejectsTheRetiredDirectoryProvider() throws Exception {
        mvc.perform(post("/api/v1/identity/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"qa-user","password":"qa-password",
                                 "clientType":"WEB","authProvider":"ACTIVE_DIRECTORY"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void protectsCurrentProfileAndAdminRoutes() throws Exception {
        mvc.perform(get("/api/v1/identity/me")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.requestId").isNotEmpty());
        mvc.perform(get("/api/v1/identity/users/" + UUID.randomUUID())
                        .header("Authorization", "Bearer " + login()))
                .andExpect(status().isForbidden());
    }

    private String login() throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/identity/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"qa-user","password":"qa-password","clientType":"WEB"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("data").path("accessToken").asText();
    }
}
