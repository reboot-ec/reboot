package com.reboot.repair;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import java.util.List;
import java.util.Set;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(RepairController.class)
@Import({RepairSecurity.class, RepairService.class})
class RepairControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean JwtDecoder decoder;
    @MockBean Directory directory;
    @MockBean DeviceClient device;
    @MockBean RepairRepository repository;
    @MockBean Signals signals;

    private final UUID id = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID shop = UUID.randomUUID();
    private static final String ROOT = "/api/v1/repairs";

    @Test
    void oidcRejectsExpiredWrongIssuerAudienceAndLocalFallbackT01() throws Exception {
        var pair = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).generate();
        String issuer = "https://issuer.test";
        String secret = UUID.randomUUID().toString();
        var security = new RepairSecurity();
        var oidc = security.jwtDecoder(secret,true,issuer,"repair",
                java.util.Base64.getEncoder().encodeToString(pair.toRSAPublicKey().getEncoded()));
        var local = security.jwtDecoder(secret,false,"","","");
        var now = Instant.now();
        for (String mode : List.of("valid","issuer","audience","expired","local")) {
            var claims = new com.nimbusds.jwt.JWTClaimsSet.Builder()
                    .issuer(mode.equals("issuer") ? "https://other.test" : issuer)
                    .audience(mode.equals("audience") ? "other" : "repair")
                    .subject(owner.toString()).issueTime(java.util.Date.from(now.minusSeconds(180)))
                    .expirationTime(java.util.Date.from(now.plusSeconds(mode.equals("expired") ? -120 : 120))).build();
            boolean hs = mode.equals("local");
            var signed = new com.nimbusds.jwt.SignedJWT(new com.nimbusds.jose.JWSHeader(
                    hs ? JWSAlgorithm.HS256 : JWSAlgorithm.RS256),claims);
            if (hs) signed.sign(new com.nimbusds.jose.crypto.MACSigner(secret));
            else signed.sign(new com.nimbusds.jose.crypto.RSASSASigner(pair));
            var raw = signed.serialize();
            if (hs) org.junit.jupiter.api.Assertions.assertEquals(owner.toString(),local.decode(raw).getSubject());
            doAnswer(call -> oidc.decode(raw)).when(decoder).decode(raw);
            if (mode.equals("valid")) {
                var actor = new RepairAccess.Actor(owner,"INDIVIDUAL","VERIFIED",null);
                when(directory.profile(any())).thenReturn(actor);
                when(directory.scoped(any(),eq(actor),isNull())).thenReturn(actor);
                mvc.perform(get(ROOT+"?side=REQUESTER").header("Authorization","Bearer "+raw))
                        .andExpect(status().isOk());
            } else {
                mvc.perform(get(ROOT+"?side=REQUESTER").header("Authorization","Bearer "+raw))
                        .andExpect(status().isUnauthorized());
            }
        }
        verify(directory,times(1)).profile(any());
    }

    @ParameterizedTest
    @ValueSource(strings={"list","detail","history","quote","start","complete","accept","reject","confirm","cancel"})
    void wrongAccountOnEveryScopedRouteT15(String route) throws Exception {
        boolean providerRoute = Set.of("quote","start","complete").contains(route);
        var token = Jwt.withTokenValue("test").header("alg","HS256").subject(owner.toString()).build();
        when(decoder.decode("test")).thenReturn(token);
        var actor = new RepairAccess.Actor(owner,providerRoute ? "INDIVIDUAL" : "ORGANIZATIONAL","VERIFIED",null);
        when(directory.profile(token)).thenReturn(actor);
        when(directory.scoped(eq(token),eq(actor),any())).thenCallRealMethod();
        var request = switch (route) {
            case "list" -> get(ROOT+"?side=REQUESTER");
            case "detail" -> get(ROOT+"/"+id);
            case "history" -> get(ROOT+"/"+id+"/history");
            default -> post(ROOT+"/"+id+"/"+route+(providerRoute ? "?organizationId="+shop : ""))
                    .contentType("application/json").content("{\"version\":1}");
        };
        mvc.perform(request.header("Authorization","Bearer test")).andExpect(status().isForbidden());
        verifyNoInteractions(repository,device);
    }

    @Test
    void creationReplayLocationAndSanitizedFailureT17() throws Exception {
        var row = fixture(false);
        var key = UUID.randomUUID();
        var input = new Api.Create(row.binding().deviceId(),shop,"Screen");
        var pending = new RepairRepository.Intent(row.binding(),input,"PENDING");
        var committed = new RepairRepository.Intent(row.binding(),input,"CREATED");
        when(repository.find(owner,key)).thenReturn(null,committed);
        when(repository.begin(owner,key,input)).thenReturn(new RepairRepository.Attempt(pending,true));
        when(repository.current(id)).thenReturn(pending);
        when(device.acquire(row.binding(),"test")).thenReturn(new RepairCreation.Reservation(row.binding(),"ACTIVE"));
        when(repository.finish(pending,row.repair())).thenReturn(true);
        for (int expected : new int[]{201,200}) {
            mvc.perform(post(ROOT).header("Authorization","Bearer test").header("Idempotency-Key",key)
                    .contentType("application/json").content(new ObjectMapper()
                            .writeValueAsString(input)))
                    .andExpect(status().is(expected)).andExpect(header().string("Location",ROOT+"/"+id))
                    .andExpect(jsonPath("$.data.id").value(id.toString()));
        }
        verify(repository,times(1)).finish(pending,row.repair());
        when(repository.get(id)).thenThrow(new IllegalStateException("private diagnostic"));
        mvc.perform(get(ROOT+"/"+id).header("Authorization","Bearer test"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.error.message").value("INTERNAL ERROR"));
    }

    @ParameterizedTest
    @CsvSource({"quote,REQUESTED,QUOTED","accept,QUOTED,ACCEPTED",
            "reject,QUOTED,REJECTED","start,ACCEPTED,IN_PROGRESS","complete,IN_PROGRESS,COMPLETED",
            "confirm,COMPLETED,CLOSED","cancel,REQUESTED,CANCELLED"})
    void successfulActionMappingT06(String route, Repair.Status from, Repair.Status to) throws Exception {
        boolean provider = Set.of("quote","start","complete").contains(route);
        var sample = fixture(provider);
        var quote = new Repair.Quote(UUID.randomUUID(),"Cable","2.00","USD");
        var now = sample.created();
        long version = switch (from) {
            case REQUESTED -> 1;
            case QUOTED -> 2;
            case ACCEPTED -> 3;
            case IN_PROGRESS -> 4;
            case COMPLETED -> 5;
            default -> throw new AssertionError();
        };
        var before = new RepairRepository.Snapshot(sample.binding(),shop,"Screen",
                new Repair(from,version,version==1 ? null : quote),now,now,version==1 ? null : now);
        var after = new RepairRepository.Snapshot(sample.binding(),shop,"Screen",
                new Repair(to,version+1,route.equals("cancel") ? null : quote),now,now,now);
        Api.Change command = switch (route) {
            case "quote" -> new Api.Offer(version,"Cable","2.00","USD");
            case "accept","reject" -> new Api.Decision(version,quote.id());
            default -> new Api.Version(version);
        };
        when(repository.get(id)).thenReturn(before);
        when(repository.update(eq(before),any(),eq(RepairAccess.Action.valueOf(route.toUpperCase(java.util.Locale.ROOT))),
                eq(command))).thenReturn(after);
        mvc.perform(post(ROOT+"/"+id+"/"+route+(provider ? "?organizationId="+shop : ""))
                .header("Authorization","Bearer test").contentType("application/json")
                .content(new ObjectMapper().writeValueAsString(command)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(to.name()))
                .andExpect(jsonPath("$.data.version").value((int)version+1));
    }

    private RepairRepository.Snapshot fixture(boolean provider) {
        var token = Jwt.withTokenValue("test").header("alg","HS256").subject(owner.toString()).build();
        when(decoder.decode("test")).thenReturn(token);
        var member = provider ? new RepairAccess.Membership(shop,"ADMIN") : null;
        var actor = new RepairAccess.Actor(provider ? UUID.randomUUID() : owner,
                provider ? "ORGANIZATIONAL" : "INDIVIDUAL", "VERIFIED", member);
        when(directory.profile(token)).thenReturn(actor);
        when(directory.scoped(token, actor, provider ? shop : null)).thenReturn(actor);
        var binding = new RepairCreation.Binding(UUID.randomUUID(), UUID.randomUUID(),"REPAIR",id,owner,"repair");
        var now = Instant.now();
        var row = new RepairRepository.Snapshot(binding, shop, "Screen",
                new Repair(Repair.Status.REQUESTED,1,null), now, now, null);
        when(repository.get(id)).thenReturn(row);
        when(device.lookup(binding)).thenReturn(new RepairCreation.Reservation(binding,"ACTIVE"));
        return row;
    }

    @Test
    void invalidBearerT01() throws Exception {
        when(decoder.decode("invalid")).thenThrow(new org.springframework.security.oauth2.jwt.BadJwtException("invalid"));
        mvc.perform(get(ROOT).header("Authorization","Bearer invalid"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        verifyNoInteractions(directory, repository, device);
    }

    @ParameterizedTest
    @ValueSource(strings={"quote","start","complete","accept","reject","confirm","cancel"})
    void mutationRouteAndVersionT05(String action) throws Exception {
        boolean provider = Set.of("quote","start","complete").contains(action);
        fixture(provider);
        String suffix = provider ? "?organizationId=" + shop : "";
        String fields = switch (action) {
            case "accept","reject" -> ",\"quoteId\":\"" + UUID.randomUUID() + "\"";
            case "quote" -> ",\"amount\":\"12.00\",\"currency\":\"USD\",\"work\":\"Test\"";
            default -> "";
        };
        for (int version : new int[]{0,2}) {
            mvc.perform(post(ROOT + "/" + id + "/" + action + suffix).header("Authorization","Bearer test")
                    .contentType("application/json").content("{\"version\":" + version + fields + "}"))
                    .andExpect(status().is(version == 0 ? 422 : 409))
                    .andExpect(jsonPath("$.error.code").value(version == 0 ? "VALIDATION_FAILED" : "VERSION_CONFLICT"));
        }
        verify(repository, never()).update(any(),any(),any(),any());
    }

    @ParameterizedTest
    @ValueSource(strings={"/bad","?side=REQUESTER&limit=0","?side=REQUESTER&limit=21",
            "?side=REQUESTER&side=PROVIDER","?side=REQUESTER&cursor=invalid","?unknown=true"})
    void invalidQueriesT08(String suffix) throws Exception {
        fixture(false);
        mvc.perform(get(ROOT + suffix).header("Authorization","Bearer test"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));
    }

    @Test
    void verifiedReadsAndUnavailablePageT08() throws Exception {
        var row = fixture(false);
        when(repository.history(id,0,1,11)).thenReturn(List.of(
                new Api.History(1,null,Repair.Status.REQUESTED,"REQUESTER",row.created())));
        when(repository.list(owner,false,null,null,null,11)).thenReturn(List.of(row));
        mvc.perform(get(ROOT+"/"+id).header("Authorization","Bearer test"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.problem").value("Screen"));
        mvc.perform(get(ROOT+"/"+id+"/history").header("Authorization","Bearer test"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].version").value(1));
        mvc.perform(get(ROOT+"?side=REQUESTER").header("Authorization","Bearer test"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(id.toString()))
                .andExpect(jsonPath("$.data.items[0].problem").doesNotExist())
                .andExpect(jsonPath("$.data.total").doesNotExist());
        when(device.lookup(row.binding())).thenThrow(Dependencies.unavailable());
        mvc.perform(get(ROOT+"?side=REQUESTER").header("Authorization","Bearer test"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void missingKeyUnknownFieldAndMissingCaseT17() throws Exception {
        fixture(false);
        mvc.perform(post(ROOT).header("Authorization","Bearer test").contentType("application/json")
                .content("{\"deviceId\":\""+id+"\",\"providerOrganizationId\":\""+shop+"\",\"problem\":\"x\"}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post(ROOT).header("Authorization","Bearer test").contentType("application/json")
                .content("{\"owner\":true}")).andExpect(status().isBadRequest());
        when(repository.get(id)).thenThrow(new RepairException("NOT_FOUND"));
        mvc.perform(get(ROOT+"/"+id).header("Authorization","Bearer test")).andExpect(status().isNotFound());
    }

    @Test
    void missingCredentialsT01() throws Exception {
        mvc.perform(get("/api/v1/repairs").header("X-Request-Id", "test-1"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.requestId").value("test-1"));
        verifyNoInteractions(repository);
    }

    @Test
    void organizationalAccountCannotCreateT15() throws Exception {
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject("subject").build();
        when(decoder.decode("test")).thenReturn(jwt);
        when(directory.profile(jwt)).thenReturn(new RepairAccess.Actor(UUID.randomUUID(),
                "ORGANIZATIONAL", "VERIFIED", null));
        mvc.perform(post("/api/v1/repairs").header("Authorization", "Bearer test")
                .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json")
                .content("""
                    {"deviceId":"%s","providerOrganizationId":"%s","problem":"Screen"}
                    """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verifyNoInteractions(repository, device);
    }

    @Test
    void invalidEvidenceFailsClosedT11() throws Exception {
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject("subject").build();
        when(decoder.decode("test")).thenReturn(jwt);
        when(directory.profile(jwt)).thenThrow(new RepairException("DEPENDENCY_UNAVAILABLE"));
        mvc.perform(get("/api/v1/repairs").param("side","REQUESTER").header("Authorization","Bearer test"))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(repository, device);
    }
}
