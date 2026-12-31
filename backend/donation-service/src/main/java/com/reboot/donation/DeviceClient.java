package com.reboot.donation;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

import static com.reboot.donation.Dependencies.field;
import static com.reboot.donation.Donation.Listing;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Error.*;
import static com.reboot.donation.PrivateApi.*;

@Component
class DeviceClient implements Device {
    private final PrivateApi api;
    DeviceClient(PrivateApi api) { this.api = api; }

    public void requireOwner(Listing l) {
        var data = api.call("device","eligibility","GET",l.deviceId()+"/donation-eligibility",false);
        if (data==null) throw new Failure(INELIGIBLE);
        match(data,"deviceId",l.deviceId());
        if (!l.donorId().toString().equals(data.path("ownerUserId").asText())
                || !data.path("ownerOrganizationId").isNull() || number(data,"ownershipRevision")!=l.ownershipRevision())
            throw new Failure(FORBIDDEN);
    }

    public boolean eligible(Listing l) {
        var data = api.call("device","eligibility","GET",l.deviceId()+"/donation-eligibility",false);
        if (data==null) return false;
        match(data,"deviceId",l.deviceId());
        return "ACTIVE".equals(field(data,"status")) && !flag(data,"reserved")
                && data.path("ownerOrganizationId").isNull() && l.donorId().toString().equals(data.path("ownerUserId").asText())
                && l.ownershipRevision()==number(data,"ownershipRevision");
    }

    private String path(Attempt a, UUID transfer) {
        Listing l = a.listing();
        return l.deviceId()+"/reservations/"+a.reservationId()+(transfer==null ? "" : "/transfers/"+transfer)
                +"?purpose=DONATION&operationId="+a.attemptId()+"&requesterId="+l.donorId()
                +"&recipientOrganizationId="+a.recipientId()+"&ownershipRevision="+l.ownershipRevision();
    }

    private String reservation(Attempt a, String method) {
        JsonNode data = api.call("device","reserve",method,path(a,null),method.equals("PUT"));
        if (data==null) return "ABSENT";
        match(data,"operationId",a.attemptId());
        match(data,"reservationId",a.reservationId());
        match(data,"requesterId",a.listing().donorId());
        match(data,"deviceId",a.listing().deviceId());
        match(data,"recipientOrganizationId",a.recipientId());
        if (!"DONATION".equals(field(data,"purpose")) || !api.subject().equals(field(data,"serviceSubject"))
                || number(data,"ownershipRevision")!=a.listing().ownershipRevision()) throw new Failure(EVIDENCE_MISMATCH);
        String state = field(data,"state");
        if ("ACTIVE".equals(state)) time(data,"consentAt");
        return state;
    }

    public void reserve(Attempt a, Actor donor) {
        if (!donor.userId().equals(a.listing().donorId())) throw new Failure(FORBIDDEN);
        if (!"ACTIVE".equals(reservation(a,"PUT"))) throw new Failure(EVIDENCE_MISMATCH);
    }

    public boolean active(Attempt a) {
        String state = reservation(a,"GET");
        if ("ABSENT".equals(state)) return false;
        if (!"ACTIVE".equals(state)) throw new Failure(EVIDENCE_MISMATCH);
        var l = a.listing();
        var snapshot = api.call("device","eligibility","GET",l.deviceId()+"/donation-eligibility?reservationId="
                +a.reservationId()+"&operationId="+a.attemptId(),false);
        if (snapshot==null) throw new Failure(EVIDENCE_MISMATCH);
        match(snapshot,"deviceId",l.deviceId());
        match(snapshot,"ownerUserId",l.donorId());
        if (!"ACTIVE".equals(field(snapshot,"status")) || !flag(snapshot,"reserved")
                || !snapshot.path("ownerOrganizationId").isNull()
                || number(snapshot,"ownershipRevision")!=l.ownershipRevision()) throw new Failure(EVIDENCE_MISMATCH);
        return true;
    }
    public void release(Attempt a) { reservation(a,"DELETE"); }
    public boolean released(Attempt a) {
        String state = reservation(a,"GET");
        return "RELEASED".equals(state) || "CANCELLED".equals(state);
    }

    public Optional<Proof> transfer(Transfer t, Actor actor) {
        if (!t.attempt().recipientId().equals(actor.organizationId())) throw new Failure(FORBIDDEN);
        return proof(t,"PUT");
    }

    public Optional<Proof> lookup(Transfer t) { return proof(t,"GET"); }

    private Optional<Proof> proof(Transfer t, String method) {
        Attempt a = t.attempt();
        var data = api.call("device","transfer",method,path(a,t.transferId()),method.equals("PUT"));
        if (data==null) return Optional.empty();
        match(data,"transferId",t.transferId());
        match(data,"reservationId",a.reservationId());
        match(data,"deviceId",a.listing().deviceId());
        match(data,"donorId",a.listing().donorId());
        match(data,"recipientOrganizationId",a.recipientId());
        return Optional.of(new Proof(t,field(data,"outcome"),number(data,"oldRevision"),
                number(data,"newRevision"),time(data,"committedAt")));
    }
}
