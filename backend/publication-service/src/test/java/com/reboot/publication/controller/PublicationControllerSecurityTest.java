package com.reboot.publication.controller;

import com.reboot.publication.config.PublicationSecurityErrorHandler;
import com.reboot.publication.config.SecurityConfig;
import com.reboot.publication.config.PublicationPrincipal;
import com.reboot.publication.dto.PageResponse;
import com.reboot.publication.service.PublicationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
}
