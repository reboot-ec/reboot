package com.reboot.donation;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

import static com.reboot.donation.Dependencies.*;
import static com.reboot.donation.Donation.Listing;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Error.*;
import static com.reboot.donation.PrivateApi.*;

@Component
class PublicationClient implements Publication {
    private final PrivateApi api;
    PublicationClient(PrivateApi api) { this.api = api; }

    public Optional<Listing> eligibleDonation(UUID publicationId) {
        var data = api.call("publication","eligibility","GET",publicationId+"/donation-eligibility",false);
        if (data==null) return Optional.empty();
        match(data,"publicationId",publicationId);
        if (!"DONATION".equals(field(data,"publicationType")) || !"PUBLISHED".equals(field(data,"status"))
                || !data.path("ownerOrganizationId").isNull() || !flag(data,"available")
                || (flag(data,"aiGenerated") && !flag(data,"userConfirmed"))) return Optional.empty();
        long version = number(data,"version");
        long revision = number(data,"ownershipRevision");
        if (version<0 || revision<1) throw unavailable();
        return Optional.of(new Listing(publicationId,id(data,"deviceId"),id(data,"ownerUserId"),version,revision));
    }

    private record Evidence(String state, java.time.Instant changedAt) {}
    private Evidence evidence(Attempt a, String method, boolean closure) {
        Listing l = a.listing();
        String path = l.publicationId()+"/donation-holds/"+a.attemptId()+(closure ? "/closure" : "")
                +"?deviceId="+l.deviceId()+"&donorId="+l.donorId()+"&ownershipRevision="+l.ownershipRevision()
                +"&listingVersion="+l.listingVersion()+"&reservationId="+a.reservationId();
        var data = api.call("publication",closure ? "close" : "hold",method,path,false);
        if (data==null) return new Evidence("ABSENT",null);
        match(data,"attemptId",a.attemptId());
        match(data,"publicationId",l.publicationId());
        match(data,"deviceId",l.deviceId());
        match(data,"donorId",l.donorId());
        match(data,"reservationId",a.reservationId());
        if (number(data,"ownershipRevision")!=l.ownershipRevision() || number(data,"listingVersion")!=l.listingVersion())
            throw new Failure(EVIDENCE_MISMATCH);
        return new Evidence(field(data,"state"),time(data,"changedAt"));
    }

    public void hold(Attempt a) {
        if (!"HELD".equals(evidence(a,"PUT",false).state())) throw new Failure(EVIDENCE_MISMATCH);
    }
    public boolean held(Attempt a) {
        String state = evidence(a,"GET",false).state();
        if ("ABSENT".equals(state)) return false;
        if (!"HELD".equals(state)) throw new Failure(EVIDENCE_MISMATCH);
        return true;
    }
    public void release(Attempt a) { evidence(a,"DELETE",false); }
    public boolean released(Attempt a) { return "RELEASED".equals(evidence(a,"GET",false).state()); }
    public void close(Attempt a) {
        if (!"CLOSED".equals(evidence(a,"PUT",true).state())) throw new Failure(EVIDENCE_MISMATCH);
    }
    public Optional<Closure> closed(Attempt a) {
        var proof = evidence(a,"GET",true);
        if ("ABSENT".equals(proof.state())) return Optional.empty();
        if (!"CLOSED".equals(proof.state())) throw new Failure(EVIDENCE_MISMATCH);
        return Optional.of(new Closure(a,proof.changedAt()));
    }
}
