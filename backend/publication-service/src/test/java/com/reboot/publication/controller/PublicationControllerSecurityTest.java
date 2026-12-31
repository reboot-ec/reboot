package com.reboot.publication.controller;

import com.reboot.publication.config.PublicationSecurityErrorHandler;
import com.reboot.publication.config.SecurityConfig;
import com.reboot.publication.config.PublicationPrincipal;
import com.reboot.publication.dto.PageResponse;
import com.reboot.publication.dto.PublicationCreateRequest;
import com.reboot.publication.dto.PublicationResponse;
import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.model.PublicationStatus;
import com.reboot.publication.model.PublicationType;
import com.reboot.publication.service.PublicationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.lang.reflect.Method;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@WebMvcTest(PublicationController.class)
@Import({SecurityConfig.class, PublicationSecurityErrorHandler.class})
class PublicationControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private com.reboot.publication.service.PublicationAccessClient access;

    @MockBean
    private PublicationService publicationService;

    @Test
    void allowsPreflightWithoutBearer() throws Exception {
        mockMvc.perform(options("/api/v1/publications/" + UUID.randomUUID())
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "PATCH")
                        .header("Access-Control-Request-Headers", "Authorization, Content-Type, X-Request-Id"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Methods", "GET,POST,PATCH,OPTIONS"))
                .andExpect(header().string("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Request-Id"));
    }

    @Test
    void rejectsUnlistedOrigin() throws Exception {
        mockMvc.perform(options("/api/v1/publications")
                        .header("Origin", "https://unlisted.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void allowedOriginStillRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/publications").header("Origin", "http://localhost:3000"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"))
                .andExpect(header().string("Access-Control-Expose-Headers", "X-Request-Id"));
    }

    @Test
    void permitsAnonymousAccessOnlyToPublicListings() throws Exception {
        when(publicationService.listPublic(isNull(), isNull(), isNull(), eq(0), eq(20)))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/v1/publications"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.meta.requestId").isNotEmpty());

        mockMvc.perform(post("/api/v1/publications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"publicationType\":\"SALE\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/publications/mine"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void declaresOpenApiErrorResponsesAndBearerRequirementForWriteOperations() throws Exception {
        Method create = PublicationController.class.getMethod(
                "create", PublicationPrincipal.class, com.reboot.publication.dto.PublicationCreateRequest.class);
        var responses = create.getAnnotation(io.swagger.v3.oas.annotations.responses.ApiResponses.class);

        assertThat(responses).isNotNull();
        assertThat(responses.value())
                .extracting(io.swagger.v3.oas.annotations.responses.ApiResponse::responseCode)
                .contains("201", "401", "403", "409", "422", "503");
        assertThat(create.getAnnotation(io.swagger.v3.oas.annotations.security.SecurityRequirement.class))
                .isNotNull();
    }

    @Test
    void returnsFilteredPublicPageInStandardResponseEnvelope() throws Exception {
        UUID publicationId = UUID.randomUUID();
        var page = new PageResponse<>(List.of(response(publicationId)), 1, 2, 3, 2);
        when(publicationService.listPublic(PublicationType.SALE, "Phones", "Bogota", 1, 2))
                .thenReturn(page);

        mockMvc.perform(get("/api/v1/publications")
                        .queryParam("type", "SALE")
                        .queryParam("category", "Phones")
                        .queryParam("location", "Bogota")
                        .queryParam("page", "1")
                        .queryParam("pageSize", "2"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.meta.requestId").isNotEmpty())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.items[0].id").value(publicationId.toString()))
                .andExpect(jsonPath("$.data.items[0].status").value("PUBLISHED"));

        verify(publicationService).listPublic(PublicationType.SALE, "Phones", "Bogota", 1, 2);
    }

    @Test
    void usesAuthenticatedActorAndFiltersForMineInsteadOfClientSuppliedOwner() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID forgedOwnerId = UUID.randomUUID();
        UUID publicationId = UUID.randomUUID();
        when(publicationService.listMine(actorId, null, PublicationStatus.DRAFT, PublicationType.SALE, 2, 5))
                .thenReturn(new PageResponse<>(List.of(response(publicationId)), 2, 5, 11, 3));

        mockMvc.perform(get("/api/v1/publications/mine")
                        .queryParam("status", "DRAFT")
                        .queryParam("type", "SALE")
                        .queryParam("page", "2")
                        .queryParam("pageSize", "5")
                        .queryParam("ownerUserId", forgedOwnerId.toString())
                        .with(authentication(authenticatedAs(actorId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(publicationId.toString()))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(11))
                .andExpect(jsonPath("$.meta.requestId").isNotEmpty());

        verify(publicationService).listMine(actorId, null, PublicationStatus.DRAFT, PublicationType.SALE, 2, 5);
        verify(publicationService, never()).listMine(eq(forgedOwnerId), any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void ignoresClientSuppliedOwnerFieldsWhenCreating() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID forgedOwnerId = UUID.randomUUID();
        UUID publicationId = UUID.randomUUID();
        when(publicationService.create(eq(actorId), any(PublicationCreateRequest.class)))
                .thenReturn(response(publicationId));

        mockMvc.perform(post("/api/v1/publications")
                        .with(authentication(authenticatedAs(actorId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "publicationType":"SALE",
                                  "ownerUserId":"%s",
                                  "ownerOrganizationId":"%s"
                                }
                                """.formatted(forgedOwnerId, UUID.randomUUID())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(publicationId.toString()))
                .andExpect(jsonPath("$.meta.requestId").isNotEmpty());

        ArgumentCaptor<PublicationCreateRequest> request = ArgumentCaptor.forClass(PublicationCreateRequest.class);
        verify(publicationService).create(eq(actorId), request.capture());
        assertThat(request.getValue().organizationId()).isNull();
    }

    @Test
    void rejectsInvalidPaginationWithStandardValidationError() throws Exception {
        mockMvc.perform(get("/api/v1/publications").queryParam("page", "-1"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.details").isArray())
                .andExpect(jsonPath("$.error.requestId").isNotEmpty());
        mockMvc.perform(get("/api/v1/publications").queryParam("pageSize", "101"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.requestId").isNotEmpty());

        verify(publicationService, never()).listPublic(any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void mapsPrivatePublicationAccessToNotFoundForAnonymousCaller() throws Exception {
        UUID publicationId = UUID.randomUUID();
        when(publicationService.get(publicationId, null)).thenThrow(new PublicationApiException(
                HttpStatus.NOT_FOUND, "NOT_FOUND", "The publication was not found."));

        mockMvc.perform(get("/api/v1/publications/{publicationId}", publicationId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.error.requestId").isNotEmpty());

        verify(publicationService).get(publicationId, null);
    }

    private static UsernamePasswordAuthenticationToken authenticatedAs(UUID actorId) {
        return new UsernamePasswordAuthenticationToken(new PublicationPrincipal(actorId, "INDIVIDUAL"), "test", List.of());
    }

    private static PublicationResponse response(UUID id) {
        OffsetDateTime timestamp = OffsetDateTime.parse("2026-01-01T00:00:00Z");
        return new PublicationResponse(id, null, PublicationType.SALE, PublicationStatus.PUBLISHED,
                "Test publication", null, "Phones", "WORKING", "Bogota",
                new BigDecimal("25.00"), "USD", false, false, 0, timestamp, timestamp);
    }
}
