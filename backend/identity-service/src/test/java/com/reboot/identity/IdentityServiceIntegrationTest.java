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
import org.junit.jupiter.api.Tag;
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
    @Tag("functional")
    void registersLocalUserAndRejectsDuplicateNormalizedEmail() throws Exception {
        String registration = """
                {"username":"%s","email":"%s",
                 "fullName":"New User","password":"new-user-password","accountCategory":"INDIVIDUAL"}
                """;
        mvc.perform(post("/api/v1/identity/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration.formatted("new-user", "New-User@example.test")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andExpect(jsonPath("$.data.email").value("new-user@example.test"))
                .andExpect(jsonPath("$.data.username").value("new-user"))
                .andExpect(jsonPath("$.data.roles[0]").value("USER"))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist());

        mvc.perform(post("/api/v1/identity/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration.formatted("other-user", "new-user@example.test")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDENTITY_CONFLICT"));
    }

    @Test
    @Tag("functional")
    void rejectsWrongPasswordWithoutIssuingTokens() throws Exception {
        mvc.perform(post("/api/v1/identity/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"qa-user","password":"wrong-password"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    @Tag("functional")
    void rejectsInvalidRegistrationAndIncompleteLogin() throws Exception {
        mvc.perform(post("/api/v1/identity/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"new-user","email":"invalid","fullName":"New User",
                                 "password":"new-user-password","accountCategory":"INDIVIDUAL"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/v1/identity/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"qa-user"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    @Tag("functional")
    void localCredentialsStillAuthorizeTheExistingProfile() throws Exception {
        mvc.perform(get("/api/v1/identity/me").header("Authorization", "Bearer " + login()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(profile.getId().toString()))
                .andExpect(jsonPath("$.data.roles[0]").value("USER"));
    }

    @Test
    @Tag("functional")
    void rejectsOidcOnLocalLogin() throws Exception {
        mvc.perform(post("/api/v1/identity/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"qa-user","password":"qa-password",
                                 "clientType":"WEB","authProvider":"OIDC"}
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", ",\"accountCategory\":\"ADMIN\""})
    @Tag("functional")
    void rejectsMissingOrInvalidCategoryWithoutCreatingUser(String field) throws Exception {
        long before = users.count();
        mvc.perform(post("/api/v1/identity/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"new-user","email":"new@example.test",
                                 "fullName":"New User","password":"new-user-password"%s}
                                """.formatted(field)))
                .andExpect(status().isBadRequest());
        org.junit.jupiter.api.Assertions.assertEquals(before, users.count());
    }

    @Test
    @Tag("functional")
    void legacyAccountRequiresReviewedClassification() throws Exception {
        String bearer = "Bearer " + login();
        mvc.perform(post("/api/v1/me/account-category").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"accountCategory":"ORGANIZATIONAL"}
                                """))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/identity/me").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.classificationStatus").value("PENDING"))
                .andExpect(jsonPath("$.data.accountCategory").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.firstSelectionEligible").value(false));
    }

    @Test
    @Tag("functional")
    void localUserCannotImpersonateInvitationVerifier() throws Exception {
        mvc.perform(post("/api/v1/internal/invitation-eligibility")
                        .header("Authorization", "Bearer " + login())
                        .header("X-Service-Name", "organization-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("targetUserId", profile.getId()))))
                .andExpect(status().isUnauthorized());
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
