package com.reboot.donation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.Optional;
import static com.reboot.donation.Donation.Status.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static com.reboot.donation.DonationService.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(DonationController.class)
@Import({DonationSecurity.class,DonationService.class,LocalCommit.class})
class DonationControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean JwtDecoder decoder;
    @MockBean Directory directory;
    @MockBean DeviceClient device;
    @MockBean PublicationClient publication;
    @MockBean DonationStore store;
    @MockBean DonationQueries queries;
    private static final String ROOT = "/api/v1/donations";
    private final Actor actor = new Actor(UUID.randomUUID(),UUID.randomUUID());

    @BeforeEach
    void profile() {
        when(decoder.decode("fixture")).thenReturn(Jwt.withTokenValue("fixture").header("alg","HS256")
                .subject(actor.userId().toString()).build());
        when(directory.actor(actor.organizationId())).thenReturn(actor);
        when(directory.profile(actor.userId())).thenReturn(new Profile("ACTIVE","VERIFIED","ORGANIZATIONAL",true));
        when(directory.membership(actor)).thenReturn(new Membership("INSTITUTION","ACTIVE","ACTIVE","ADMIN"));
    }

    @Test
    void anonymousRequestsReturnCorrelatedUnauthorized() throws Exception {
        mvc.perform(get(ROOT).header("X-Request-Id","test-74")).andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Request-Id","test-74"))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.requestId").value("test-74"));
        verifyNoInteractions(store);
    }

    @Test
    void missingKeyAndInjectedOwnerAreRejectedBeforeWrites() throws Exception {
        String body = "{\"publicationId\":\""+UUID.randomUUID()+"\",\"purpose\":\"Lab\"}";
        mvc.perform(post(ROOT).header("Authorization","Bearer fixture")
                .param("organizationId",actor.organizationId().toString()).contentType("application/json").content(body))
                .andExpect(status().isBadRequest());
        mvc.perform(post(ROOT).header("Authorization","Bearer fixture").header("Idempotency-Key",UUID.randomUUID())
                .param("organizationId",actor.organizationId().toString()).contentType("application/json")
                .content(body.replace("}",",\"ownerId\":\"spoof\"}"))).andExpect(status().isBadRequest());
        verifyNoInteractions(store);
    }

    @Test
    void memberWithGlobalPrivilegesCannotConfirmReceipt() throws Exception {
        when(directory.membership(actor)).thenReturn(new Membership("INSTITUTION","ACTIVE","ACTIVE","MEMBER"));
        mvc.perform(post(ROOT+"/{id}/confirm-receipt",UUID.randomUUID()).header("Authorization","Bearer fixture")
                .header("Idempotency-Key",UUID.randomUUID()).param("organizationId",actor.organizationId().toString())
                .contentType("application/json").content("{\"expectedVersion\":3}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verifyNoInteractions(store,device,publication);
    }

    @Test
    void invalidPurposeCannotReachProviders() throws Exception {
        mvc.perform(post(ROOT).header("Authorization","Bearer fixture").header("Idempotency-Key",UUID.randomUUID())
                .param("organizationId",actor.organizationId().toString()).contentType("application/json")
                .content("{\"publicationId\":\""+UUID.randomUUID()+"\",\"purpose\":\"    \"}"))
                .andExpect(status().isUnprocessableEntity());
        verifyNoInteractions(store,device,publication);
    }

    private final Actor donor = new Actor(UUID.randomUUID(),null);
    private final UUID id = UUID.randomUUID();
    private final Donation.Listing listing = new Donation.Listing(UUID.randomUUID(),UUID.randomUUID(),donor.userId(),1,1);

    private Donation row(Donation.Status state,long version) {
        return new Donation(id,listing,actor.organizationId(),actor.userId(),"Lab",state,version);
    }

    private DonationQueries.Detail detail(Donation d,String pending) {
        return new DonationQueries.Detail(id,d.status(),d.version(),pending,listing.deviceId(),listing.publicationId(),
                donor.userId(),actor.organizationId(),actor.userId(),"Lab",null,null);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder write(
            String path, boolean scoped, String body) {
        var request = post(ROOT+path).header("Authorization","Bearer fixture").header("X-Request-Id","http-75")
                .header("Idempotency-Key",UUID.randomUUID()).contentType("application/json").content(body);
        if (scoped) request.param("organizationId",actor.organizationId().toString());
        return request;
    }

    private void prepare(Donation.Status state,int version) {
        when(directory.actor(null)).thenReturn(donor);
        when(directory.profile(donor.userId())).thenReturn(new Profile("ACTIVE","VERIFIED","INDIVIDUAL",false));
        when(directory.activeInstitution(actor.organizationId())).thenReturn(true);
        when(store.find(id)).thenReturn(row(state,version));
        when(publication.eligibleDonation(listing.publicationId())).thenReturn(Optional.of(listing));
        when(device.eligible(listing)).thenReturn(true);
        when(device.active(any())).thenReturn(true);
        when(publication.held(any())).thenReturn(true);
        when(store.begin(eq(id),any())).thenReturn(true);
        if (state!=REQUESTED) {
            var a = new Attempt(UUID.randomUUID(),UUID.randomUUID(),listing,actor.organizationId());
            when(store.operation(listing.deviceId())).thenReturn(Optional.of(new Operation(a,Phase.ACTIVE,null)));
            when(publication.closed(a)).thenReturn(Optional.of(new Closure(a,java.time.Instant.now())));
            when(device.transfer(any(),eq(actor))).thenAnswer(call ->
                    Optional.of(new Proof(call.getArgument(0),"COMMITTED",1,2,java.time.Instant.now())));
        }
    }

    @Test
    void creationAndReplayReturnScopedLocation() throws Exception {
        prepare(REQUESTED,1);
        var request = write("",true,"{\"publicationId\":\""+listing.publicationId()+"\",\"purpose\":\"Lab\"}");
        var result = mvc.perform(request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("REQUESTED"))
                .andExpect(jsonPath("$.meta.requestId").value("http-75")).andReturn();
        var capture = org.mockito.ArgumentCaptor.forClass(Donation.class);
        verify(store).save(capture.capture());
        String location = ROOT+"/"+capture.getValue().id()+"?organizationId="+actor.organizationId();
        org.junit.jupiter.api.Assertions.assertEquals(location,result.getResponse().getHeader("Location"));
        when(store.creation(eq(actor),any(),any())).thenReturn(Optional.of(capture.getValue()));
        mvc.perform(request).andExpect(status().isOk()).andExpect(header().string("Location",location));
        verify(store,times(1)).append(any());
    }

    @ParameterizedTest
    @CsvSource({"accept,REQUESTED,1,false,ACCEPTED","reject,REQUESTED,1,false,REJECTED",
            "cancel,ACCEPTED,2,true,CANCELLED","deliver,ACCEPTED,2,false,DELIVERED",
            "confirm-receipt,DELIVERED,3,true,COMPLETED"})
    void committedAction(String action,Donation.Status state,int version,boolean scoped,Donation.Status expected)
            throws Exception {
        prepare(state,version);
        if (expected==CANCELLED) when(queries.detail(any())).thenReturn(detail(row(expected,3),"RELEASE"));
        var result = mvc.perform(write("/"+id+"/"+action,scoped,"{\"expectedVersion\":"+version+"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value(expected.name()))
                .andExpect(jsonPath("$.data.version").value(version+1));
        if (expected==CANCELLED) result.andExpect(jsonPath("$.data.pendingAction").value("RELEASE"));
    }

    @ParameterizedTest
    @CsvSource({"accept,REQUESTED,1,ACCEPT","confirm-receipt,DELIVERED,3,TRANSFER"})
    void uncertainCommandReturnsPollingLocation(String action,Donation.Status state,int version,String pending)
            throws Exception {
        prepare(state,version);
        boolean scoped = state==DELIVERED;
        if (scoped) when(device.transfer(any(),eq(actor))).thenReturn(Optional.empty());
        else when(device.active(any())).thenReturn(false);
        when(queries.detail(row(state,version))).thenReturn(detail(row(state,version),pending));
        mvc.perform(write("/"+id+"/"+action,scoped,"{\"expectedVersion\":"+version+"}"))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location",ROOT+"/"+id+(scoped?"?organizationId="+actor.organizationId():"")))
                .andExpect(jsonPath("$.data.pendingAction").value(pending))
                .andExpect(jsonPath("$.data.version").value(version));
        verify(store,never()).append(any());
    }

    @Test
    void memberReadsPrivateDetailAndScopedSummaryOnly() throws Exception {
        prepare(REQUESTED,1);
        when(directory.membership(actor)).thenReturn(new Membership("INSTITUTION","ACTIVE","ACTIVE","MEMBER"));
        when(queries.detail(any())).thenReturn(detail(row(REQUESTED,1),null));
        when(queries.page(actor,REQUESTED,1,"current")).thenReturn(new DonationQueries.Page(
                java.util.List.of(new DonationQueries.Summary(id,REQUESTED,1,null)),"next"));
        String scope = "?organizationId="+actor.organizationId();
        mvc.perform(get(ROOT+"/"+id+scope).header("Authorization","Bearer fixture"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.purpose").value("Lab"));
        mvc.perform(get(ROOT+scope+"&status=REQUESTED&limit=1&cursor=current").header("Authorization","Bearer fixture"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(id.toString()))
                .andExpect(jsonPath("$.data.items[0].purpose").doesNotExist())
                .andExpect(jsonPath("$.data.nextCursor").value("next"));
        mvc.perform(write("/"+id+"/cancel",true,"{\"expectedVersion\":1}")).andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @CsvSource({"limit=0,422","limit=21,422","cursor=broken,400","limit=abc,400","status=OTHER,400"})
    void invalidPagination(String query,int code) throws Exception {
        var real = new DonationQueries(mock(org.springframework.jdbc.core.JdbcTemplate.class),UUID.randomUUID().toString());
        when(queries.page(eq(actor),isNull(),anyInt(),nullable(String.class))).thenAnswer(call ->
                real.page(actor,null,call.getArgument(2),call.getArgument(3)));
        mvc.perform(get(ROOT+"?organizationId="+actor.organizationId()+"&"+query).header("Authorization","Bearer fixture"))
                .andExpect(status().is(code)).andExpect(jsonPath("$.error.requestId").isNotEmpty());
    }

    @ParameterizedTest
    @CsvSource({"'{}',422","'{\"expectedVersion\":0}',422","'{\"expectedVersion\":\"bad\"}',400","'{',400"})
    void invalidVersionBody(String body,int expected) throws Exception {
        mvc.perform(write("/"+id+"/cancel",true,body)).andExpect(status().is(expected));
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @CsvSource({"COMPANY,ACTIVE","INSTITUTION,INACTIVE"})
    void ineligibleScopeCannotList(String type,String state) throws Exception {
        when(directory.membership(actor)).thenReturn(new Membership(type,state,"ACTIVE","OWNER"));
        mvc.perform(get(ROOT+"?organizationId="+actor.organizationId()).header("Authorization","Bearer fixture"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(queries);
    }

    @Test
    void otherInstitutionCannotSeeCase() throws Exception {
        when(store.find(id)).thenReturn(new Donation(id,listing,UUID.randomUUID(),UUID.randomUUID(),"Lab",REQUESTED,1));
        mvc.perform(get(ROOT+"/"+id+"?organizationId="+actor.organizationId()).header("Authorization","Bearer fixture"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        verifyNoInteractions(queries);
    }

    @ParameterizedTest
    @ValueSource(booleans={true,false})
    void correlatedFailureEnvelope(boolean outage) throws Exception {
        prepare(REQUESTED,1);
        if (outage) when(directory.profile(donor.userId())).thenThrow(new Failure(DonationService.Error.DEPENDENCY_UNAVAILABLE));
        mvc.perform(write("/"+id+"/reject",false,"{\"expectedVersion\":2}"))
                .andExpect(status().is(outage?503:409))
                .andExpect(jsonPath("$.error.code").value(outage?"DEPENDENCY_UNAVAILABLE":"VERSION_CONFLICT"))
                .andExpect(jsonPath("$.error.message").isNotEmpty()).andExpect(jsonPath("$.error.details").isArray())
                .andExpect(jsonPath("$.error.requestId").value("http-75"));
        verify(store,never()).save(any());
    }
}
