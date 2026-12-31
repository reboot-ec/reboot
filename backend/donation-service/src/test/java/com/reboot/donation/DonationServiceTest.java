package com.reboot.donation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.reboot.donation.Donation.*;
import static com.reboot.donation.Donation.Status.*;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Action.*;
import static com.reboot.donation.DonationService.Error.*;
import static com.reboot.donation.DonationService.Phase.*;
import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DonationServiceTest {
    private final Repository repository = mock(Repository.class);
    private final Access access = mock(Access.class);
    private final Device device = mock(Device.class);
    private final Publication publication = mock(Publication.class);
    private final Outbox outbox = mock(Outbox.class);
    private final DonationService service = new DonationService(repository, access, device, publication, outbox);

    private final UUID id = randomUUID();
    private final Actor donor = new Actor(randomUUID(), null);
    private final Actor writer = new Actor(randomUUID(), randomUUID());
    private final Listing listing = new Listing(randomUUID(), randomUUID(), donor.userId(), 9, 4);
    private final Attempt attempt = new Attempt(randomUUID(), randomUUID(), listing, writer.organizationId());
    private final Closure closure = new Closure(attempt, java.time.Instant.parse("2026-12-22T18:00:00Z"));
    private final Request request = new Request(listing.publicationId(), "  School lab  ");

    @BeforeEach
    void eligibleParties() {
        when(access.profile(donor.userId())).thenReturn(new Profile("ACTIVE", "VERIFIED", "INDIVIDUAL", false));
        when(access.profile(writer.userId())).thenReturn(new Profile("ACTIVE", "VERIFIED", "ORGANIZATIONAL", false));
        when(access.membership(writer)).thenReturn(new Membership("INSTITUTION", "ACTIVE", "ACTIVE", "ADMIN"));
        when(access.activeInstitution(writer.organizationId())).thenReturn(true);
        when(publication.eligibleDonation(listing.publicationId())).thenReturn(Optional.of(listing));
        when(device.eligible(listing)).thenReturn(true);
    }

    private Donation donation(Status status, long version) {
        return new Donation(id, listing, writer.organizationId(), writer.userId(), "School lab", status, version);
    }

    private void given(Status status, long version) {
        when(repository.find(id)).thenReturn(donation(status, version));
        if (status == ACCEPTED || status == DELIVERED) {
            when(repository.operation(listing.deviceId())).thenReturn(Optional.of(new Operation(attempt, ACTIVE, null)));
            when(device.active(attempt)).thenReturn(true);
            when(publication.held(attempt)).thenReturn(true);
        }
    }

    private Command command(Actor actor, Action action, long version) {
        return new Command(randomUUID(), actor, id, action, version);
    }

    private void fails(DonationService.Error expected, org.junit.jupiter.api.function.Executable call) {
        assertEquals(expected, assertThrows(Failure.class, call).code);
        verify(repository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    private void noCompensation() {
        verify(device, never()).release(any());
        verify(publication, never()).release(any());
        verify(repository, never()).phase(any(), eq(RELEASING));
    }

    // T02–T04
    @ParameterizedTest
    @ValueSource(strings = {"OWNER", "ADMIN"})
    void recipientWriterCreatesVersionOneFromVerifiedProviderEvidence(String role) {
        when(access.membership(writer)).thenReturn(new Membership("INSTITUTION", "ACTIVE", "ACTIVE", role));
        Donation result = service.create(writer, randomUUID(), request);
        assertNotNull(result.id());
        assertEquals(new Donation(result.id(), listing, writer.organizationId(), writer.userId(),
                "School lab", REQUESTED, 1), result);
        verify(device).eligible(listing);
        verify(repository).save(result);
        verify(outbox).append(argThat(e -> e.eventId() != null && result.id().equals(e.donationId())
                && e.version() == 1 && e.from() == null && e.to() == REQUESTED));
        verify(device, never()).reserve(any(), any());
        verify(publication, never()).hold(any());
    }

    @Test
    void unavailableOrNonDonationListingCannotStartARequest() {
        when(publication.eligibleDonation(listing.publicationId())).thenReturn(Optional.empty());
        fails(INELIGIBLE, () -> service.create(writer, randomUUID(), request));
        verifyNoInteractions(device);
    }

    @ParameterizedTest
    @CsvSource({"COMPANY,ACTIVE,ACTIVE", "INSTITUTION,INACTIVE,ACTIVE", "INSTITUTION,ACTIVE,REVOKED"})
    void recipientNeedsActiveInstitutionAndMembership(String type, String status, String membership) {
        when(access.membership(writer)).thenReturn(new Membership(type, status, membership, "OWNER"));
        fails(FORBIDDEN, () -> service.create(writer, randomUUID(), request));
    }

    @Test
    void memberCanReadButCannotWithdrawEvenAsOriginalRequester() {
        given(REQUESTED, 1);
        when(access.membership(writer)).thenReturn(new Membership("INSTITUTION", "ACTIVE", "ACTIVE", "MEMBER"));
        assertEquals(donation(REQUESTED, 1), service.read(writer, id));
        fails(FORBIDDEN, () -> service.execute(command(writer, CANCEL, 1)));
    }

    @Test
    void unrelatedGlobalAdministratorCannotReadOrDecide() {
        given(REQUESTED, 1);
        Actor stranger = new Actor(randomUUID(), null);
        when(access.profile(stranger.userId())).thenReturn(new Profile("ACTIVE", "VERIFIED", "INDIVIDUAL", true));
        fails(NOT_FOUND, () -> service.read(stranger, id));
        fails(NOT_FOUND, () -> service.execute(command(stranger, REJECT, 1)));
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE,PENDING,INDIVIDUAL", "ACTIVE,CONFLICT,INDIVIDUAL",
            "SUSPENDED,VERIFIED,INDIVIDUAL", "ACTIVE,VERIFIED,ORGANIZATIONAL"})
    void personalDecisionRequiresVerifiedActiveIndividual(String status, String classification, String category) {
        given(REQUESTED, 1);
        when(access.profile(donor.userId())).thenReturn(new Profile(status, classification, category, false));
        fails(FORBIDDEN, () -> service.execute(command(donor, ACCEPT, 1)));
        verify(device, never()).reserve(any(), any());
    }

    // T05–T08
    @Test
    void acceptanceRequiresBothExactGrantsBeforeSelectingAndRejectingSiblings() {
        given(REQUESTED, 1);
        Donation sibling = new Donation(randomUUID(), listing, randomUUID(), randomUUID(), "Library", REQUESTED, 1);
        when(repository.otherRequests(listing.deviceId(), id)).thenReturn(List.of(sibling));
        when(repository.begin(eq(id), any())).thenReturn(true);
        when(device.active(any())).thenReturn(true);
        when(publication.held(any())).thenReturn(true);
        assertEquals(donation(ACCEPTED, 2), service.execute(command(donor, ACCEPT, 1)));

        var order = inOrder(repository, device, publication);
        var capture = ArgumentCaptor.forClass(Attempt.class);
        order.verify(repository).begin(eq(id), capture.capture());
        Attempt binding = capture.getValue();
        assertNotNull(binding.attemptId());
        assertNotNull(binding.reservationId());
        assertEquals(listing, binding.listing());
        assertEquals(writer.organizationId(), binding.recipientId());
        order.verify(device).reserve(binding, donor);
        order.verify(device).active(binding);
        order.verify(publication).hold(binding);
        order.verify(publication).held(binding);
        order.verify(repository).save(donation(ACCEPTED, 2));
        verify(repository).save(new Donation(sibling.id(), listing, sibling.recipientId(), sibling.requesterId(),
                sibling.purpose(), REJECTED, 2));
        verify(outbox).append(argThat(e -> sibling.id().equals(e.donationId()) && e.to() == REJECTED
                && "OTHER_SELECTED".equals(e.reason())));
        verify(outbox).append(argThat(e -> id.equals(e.donationId()) && e.to() == ACCEPTED));
    }

    @Test
    void competingOperationRefusesAcceptanceBeforeAnyRemoteWrite() {
        given(REQUESTED, 1);
        when(repository.begin(eq(id), any())).thenReturn(false);
        fails(OPERATION_PENDING, () -> service.execute(command(donor, ACCEPT, 1)));
        verify(device, never()).reserve(any(), any());
        verify(publication, never()).hold(any());
    }

    @Test
    void unconfirmedReservationCannotAdvanceToHolding() {
        given(REQUESTED, 1);
        when(repository.begin(eq(id), any())).thenReturn(true);
        when(device.active(any())).thenReturn(false);
        assertEquals(donation(REQUESTED, 1), service.execute(command(donor, ACCEPT, 1)));
        verify(device).active(any());
        verify(publication, never()).hold(any());
        verify(repository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void holdTimeoutLeavesAcceptancePendingWithoutRejectingOtherRequests() {
        given(REQUESTED, 1);
        when(repository.begin(eq(id), any())).thenReturn(true);
        when(device.active(any())).thenReturn(true);
        doThrow(new Failure(DEPENDENCY_UNAVAILABLE)).when(publication).hold(any());
        assertEquals(donation(REQUESTED, 1), service.execute(command(donor, ACCEPT, 1)));
        verify(repository).phase(any(), eq(HOLDING));
        verify(publication).hold(any());
        verify(repository, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = Action.class, names = {"REJECT", "CANCEL"})
    void declineOrWithdrawalNeedsNoReservation(Action action) {
        given(REQUESTED, 1);
        Donation expected = donation(action == REJECT ? REJECTED : CANCELLED, 2);
        assertEquals(expected, service.execute(command(action == REJECT ? donor : writer, action, 1)));
        verify(repository).save(expected);
        verify(device, never()).reserve(any(), any());
        noCompensation();
    }

    @Test
    void acceptedCancellationQueuesCleanupAndConfirmsDeviceReleaseFirst() {
        given(ACCEPTED, 2);
        assertEquals(donation(CANCELLED, 3), service.execute(command(writer, CANCEL, 2)));
        verify(repository).save(donation(CANCELLED, 3));
        verify(repository).phase(attempt, RELEASING);
        given(CANCELLED, 3);
        when(repository.operation(listing.deviceId())).thenReturn(Optional.of(new Operation(attempt, RELEASING, null)));
        when(device.released(attempt)).thenReturn(true);
        when(publication.released(attempt)).thenReturn(true);
        service.release(id);
        var order = inOrder(device, publication, repository);
        order.verify(device).release(attempt);
        order.verify(device).released(attempt);
        order.verify(publication).release(attempt);
        order.verify(publication).released(attempt);
        order.verify(repository).phase(attempt, DONE);
    }

    @ParameterizedTest
    @CsvSource({"REQUESTED,1,DELIVER,1,INVALID_TRANSITION", "ACCEPTED,2,CONFIRM_RECEIPT,2,INVALID_TRANSITION",
            "DELIVERED,3,CANCEL,3,INVALID_TRANSITION", "COMPLETED,4,CANCEL,4,INVALID_TRANSITION",
            "REQUESTED,1,ACCEPT,2,VERSION_CONFLICT"})
    void invalidOrStaleCommandsHaveNoEffects(Status state, long version, Action action, long expected,
                                              DonationService.Error error) {
        given(state, version);
        Actor actor = action == CONFIRM_RECEIPT ? writer : donor;
        fails(error, () -> service.execute(command(actor, action, expected)));
        verify(device, never()).transfer(any(), any());
        noCompensation();
    }

    // T09–T11
    @Test
    void deliveryAndReceiptRequireDurableClosureBeforeTransferAndOrderedEvents() {
        given(ACCEPTED, 2);
        assertEquals(donation(DELIVERED, 3), service.execute(command(donor, DELIVER, 2)));
        verify(device).active(attempt);
        verify(publication).held(attempt);
        verify(repository).save(donation(DELIVERED, 3));

        given(DELIVERED, 3);
        Command receipt = command(writer, CONFIRM_RECEIPT, 3);
        when(publication.closed(attempt)).thenReturn(Optional.of(closure));
        when(device.transfer(any(), eq(writer))).thenAnswer(invocation ->
                Optional.of(new Proof(invocation.getArgument(0), "COMMITTED", 4, 5, closure.changedAt().plusSeconds(1))));
        assertEquals(donation(COMPLETED, 4), service.execute(receipt));

        var order = inOrder(repository, device, publication);
        var capture = ArgumentCaptor.forClass(Transfer.class);
        order.verify(repository).recordReceiptIntent(eq(receipt), capture.capture());
        Transfer transfer = capture.getValue();
        assertNotNull(transfer.transferId());
        assertEquals(attempt, transfer.attempt());
        order.verify(publication).close(attempt);
        order.verify(publication).closed(attempt);
        order.verify(repository).recordClosure(transfer, closure);
        order.verify(device).transfer(transfer, writer);
        order.verify(repository).recordTransfer(new Proof(transfer, "COMMITTED", 4, 5, closure.changedAt().plusSeconds(1)));
        order.verify(repository).save(donation(COMPLETED, 4));
        var events = ArgumentCaptor.forClass(Event.class);
        verify(outbox, times(2)).append(events.capture());
        Event delivery = events.getAllValues().get(0);
        Event completion = events.getAllValues().get(1);
        assertNotNull(delivery.eventId());
        assertNotNull(completion.eventId());
        assertNotEquals(delivery.eventId(), completion.eventId());
        assertEquals(new Event(delivery.eventId(), id, 3, ACCEPTED, DELIVERED, null), delivery);
        assertEquals(new Event(completion.eventId(), id, 4, DELIVERED, COMPLETED, null), completion);
        noCompensation();
    }

    @Test
    void missingClosureProofFreezesDeliveryWithoutTransferOrRelease() {
        given(DELIVERED, 3);
        when(publication.closed(attempt)).thenReturn(Optional.empty());
        assertEquals(donation(DELIVERED, 3), service.execute(command(writer, CONFIRM_RECEIPT, 3)));
        verify(publication).closed(attempt);
        verify(device, never()).transfer(any(), any());
        verify(repository, never()).save(any());
        verifyNoInteractions(outbox);
        noCompensation();
    }

    @Test
    void uncertainTransferRecoversOnlyFromMatchingProofWithOriginalIds() {
        given(DELIVERED, 3);
        when(publication.closed(attempt)).thenReturn(Optional.of(closure));
        when(device.transfer(any(), eq(writer))).thenReturn(Optional.empty());
        assertEquals(donation(DELIVERED, 3), service.execute(command(writer, CONFIRM_RECEIPT, 3)));
        var capture = ArgumentCaptor.forClass(Transfer.class);
        verify(device).transfer(capture.capture(), eq(writer));
        Transfer original = capture.getValue();
        assertEquals(attempt, original.attempt());
        assertNotNull(original.transferId());
        verify(repository).recordClosure(original, closure);
        when(repository.operation(listing.deviceId())).thenReturn(Optional.of(
                new Operation(attempt, TRANSFERRING, original.transferId())));
        Proof proof = new Proof(original, "COMMITTED", 4, 5, closure.changedAt().plusSeconds(1));
        when(device.lookup(original)).thenReturn(Optional.empty()).thenReturn(Optional.of(proof));

        var restarted = new DonationService(repository, access, device, publication, outbox);
        assertEquals(donation(DELIVERED, 3), restarted.reconcile(id));
        verify(repository, never()).save(any());
        verifyNoInteractions(outbox);
        assertEquals(donation(COMPLETED, 4), restarted.reconcile(id));
        verify(device, times(2)).lookup(original);
        verify(device, times(1)).transfer(any(), any());
        verify(repository).recordTransfer(proof);
        verify(repository).save(donation(COMPLETED, 4));
        verify(outbox).append(argThat(e -> e.to() == COMPLETED && e.version() == 4));
        noCompensation();
    }

    @Test
    void mismatchedTransferEvidenceCannotCompleteOrCompensate() {
        given(DELIVERED, 3);
        Transfer original = new Transfer(randomUUID(), attempt);
        when(repository.operation(listing.deviceId())).thenReturn(Optional.of(
                new Operation(attempt, TRANSFERRING, original.transferId())));
        when(device.lookup(original)).thenReturn(Optional.of(
                new Proof(new Transfer(randomUUID(), attempt), "COMMITTED", 4, 5, closure.changedAt().plusSeconds(1))));
        assertEquals(donation(DELIVERED, 3), service.reconcile(id));
        verify(device).lookup(original);
        verify(device, never()).transfer(any(), any());
        verify(repository, never()).save(any());
        verifyNoInteractions(outbox);
        noCompensation();
    }

    @Test
    void identicalReplayUsesOriginalResultBeforeVersionCheckAndEmitsOnce() {
        given(REQUESTED, 1);
        Command reject = command(donor, REJECT, 1);
        Donation rejected = donation(REJECTED, 2);
        assertEquals(rejected, service.execute(reject));
        Receipt receipt = new Receipt(reject, rejected);
        verify(repository).finish(receipt);
        given(REJECTED, 2);
        when(repository.receipt(donor, reject.key())).thenReturn(Optional.of(receipt));
        assertEquals(rejected, service.execute(reject));
        verify(repository, times(1)).save(any());
        verify(outbox, times(1)).append(any());
        verify(access, atLeast(2)).profile(donor.userId());
    }

    @Test
    void sameKeyWithChangedActionIsRejected() {
        given(REJECTED, 2);
        Command prior = command(donor, REJECT, 1);
        when(repository.receipt(donor, prior.key())).thenReturn(Optional.of(new Receipt(prior, donation(REJECTED, 2))));
        fails(KEY_REUSED, () -> service.execute(new Command(prior.key(), donor, id, ACCEPT, 1)));
        verify(device, never()).reserve(any(), any());
    }

    @ParameterizedTest
    @CsvSource({"REQUESTED,REJECT,false","REQUESTED,ACCEPT,false","REQUESTED,CANCEL,true",
            "ACCEPTED,DELIVER,false","DELIVERED,CONFIRM_RECEIPT,true"})
    void wrongPartyCannotExerciseValidEdge(Status state, Action action, boolean personal) {
        long version = state == REQUESTED ? 1 : state == ACCEPTED ? 2 : 3;
        given(state, version);
        fails(FORBIDDEN, () -> service.execute(command(personal ? donor : writer, action, version)));
        verify(repository, never()).start(any(), any());
        noCompensation();
    }

    @ParameterizedTest
    @CsvSource({"REJECTED,ACCEPT,2","REJECTED,REJECT,2","CANCELLED,DELIVER,3",
            "CANCELLED,ACCEPT,2","COMPLETED,CONFIRM_RECEIPT,4","DELIVERED,DELIVER,3",
            "ACCEPTED,REJECT,2","ACCEPTED,ACCEPT,2","REQUESTED,CONFIRM_RECEIPT,1"})
    void freshKeyCannotRestartOrSkipLifecycle(Status state, Action action, long version) {
        given(state, version);
        fails(INVALID_TRANSITION, () -> service.execute(command(action == CONFIRM_RECEIPT ? writer : donor,
                action, version)));
        noCompensation();
    }

    @ParameterizedTest
    @ValueSource(strings={"INDIVIDUAL","UNKNOWN"})
    void explicitScopeCannotConvertAccountCategory(String category) {
        when(access.profile(writer.userId())).thenReturn(new Profile("ACTIVE","VERIFIED",category,true));
        fails(FORBIDDEN, () -> service.read(writer,id));
        verify(access,never()).membership(any());
    }

    @Test
    void missingMembershipDeniesEvenCommittedReplay() {
        given(CANCELLED,2);
        Command c = command(writer,CANCEL,1);
        when(repository.receipt(writer,c.key())).thenReturn(Optional.of(new Receipt(c,donation(CANCELLED,2))));
        when(access.membership(writer)).thenReturn(null);
        fails(FORBIDDEN, () -> service.execute(c));
        verify(repository,never()).receipt(any(),any());
    }

    @Test
    void donorCancellationRequiresLiveGrantAndQueuesCleanup() {
        given(ACCEPTED,2);
        when(device.active(attempt)).thenReturn(false,true);
        fails(INELIGIBLE, () -> service.execute(command(donor,CANCEL,2)));
        assertEquals(donation(CANCELLED,3), service.execute(command(donor,CANCEL,2)));
        verify(repository).phase(attempt,RELEASING);
        verify(outbox).append(argThat(e -> e.to()==CANCELLED && e.version()==3));
    }

    @Test
    void institutionRevokedAfterHoldAbandonsSelection() {
        given(REQUESTED,1);
        when(repository.begin(eq(id),any())).thenReturn(true);
        when(device.active(any())).thenReturn(true);
        when(publication.held(any())).thenReturn(true);
        when(access.activeInstitution(writer.organizationId())).thenReturn(true,false);
        fails(INELIGIBLE, () -> service.execute(command(donor,ACCEPT,1)));
        verify(repository).abandon(any(),eq(INELIGIBLE));
    }

    @ParameterizedTest
    @ValueSource(booleans={true,false})
    void lostGrantAtDeliveryQuarantinesOperation(boolean reservation) {
        given(ACCEPTED,2);
        when(device.active(attempt)).thenReturn(reservation);
        when(publication.held(attempt)).thenReturn(!reservation);
        fails(EVIDENCE_MISMATCH, () -> service.execute(command(donor,DELIVER,2)));
        verify(repository).suspend(attempt,EVIDENCE_MISMATCH);
        noCompensation();
    }

    @Test
    void changedVersionOnSameKeyIsNotAReplay() {
        given(DELIVERED,3);
        Command prior = command(donor,DELIVER,2);
        when(repository.receipt(donor,prior.key())).thenReturn(Optional.of(new Receipt(prior,donation(DELIVERED,3))));
        fails(KEY_REUSED, () -> service.execute(new Command(prior.key(),donor,id,DELIVER,3)));
        noCompensation();
    }

    @Test
    void closureForAnotherReservationCannotAuthorizeTransfer() {
        given(DELIVERED,3);
        Attempt other = new Attempt(attempt.attemptId(),randomUUID(),listing,writer.organizationId());
        when(publication.closed(attempt)).thenReturn(Optional.of(new Closure(other,closure.changedAt())));
        fails(EVIDENCE_MISMATCH, () -> service.execute(command(writer,CONFIRM_RECEIPT,3)));
        verify(repository).suspend(attempt,EVIDENCE_MISMATCH);
        verify(device,never()).transfer(any(),any());
        noCompensation();
    }

    @ParameterizedTest
    @CsvSource({"UNKNOWN,4,5","COMMITTED,3,4","COMMITTED,4,6"})
    void ambiguousOrStaleProofFreezesDelivered(String outcome,long before,long after) {
        given(DELIVERED,3);
        Transfer t = new Transfer(randomUUID(),attempt);
        when(repository.operation(listing.deviceId())).thenReturn(Optional.of(new Operation(attempt,TRANSFERRING,t.transferId())));
        when(device.lookup(t)).thenReturn(Optional.of(new Proof(t,outcome,before,after,closure.changedAt())));
        assertEquals(donation(DELIVERED,3),service.reconcile(id));
        verify(repository).suspend(attempt,EVIDENCE_MISMATCH);
        verifyNoInteractions(outbox);
        noCompensation();
    }

    @ParameterizedTest
    @CsvSource({"device,reserve_PUT,reservations","publication,hold_PUT,holds",
            "publication,close_PUT,closure","device,transfer_PUT,transfers"})
    void providerSignalsRecordLatencyAndTimeout(String provider,String operation,String counter) {
        var signals = new Signals(mock(org.springframework.jdbc.core.JdbcTemplate.class));
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        try {
            io.micrometer.core.instrument.Metrics.addRegistry(meters);
            try {
                signals.timed(provider,operation,()->new Dependencies.Reply(200,null));
                assertThrows(IllegalStateException.class,()->signals.timed(provider,operation,()->{
                    throw new IllegalStateException(new java.util.concurrent.TimeoutException());
                }));
                for (String outcome : List.of("success","timeout")) {
                    assertEquals(1,meters.get("donation.dependency").tags("provider",provider,
                            "operation",operation,"outcome",outcome).timer().count());
                    assertEquals(1,meters.get("donation."+counter).tags("operation",operation,
                            "outcome",outcome).counter().count());
                }
                assertEquals(1,meters.get("donation.dependency.errors")
                        .tags("provider",provider,"outcome","timeout").counter().count());
            } finally {
                io.micrometer.core.instrument.Metrics.removeRegistry(meters);
            }
        } finally {
            meters.close();
        }
    }

    @Test
    void retryAfterTimeoutLooksUpThenReusesSameTransfer() {
        given(DELIVERED,3);
        Command c = command(writer,CONFIRM_RECEIPT,3);
        Transfer t = new Transfer(randomUUID(),attempt);
        when(repository.receipt(writer,c.key())).thenReturn(Optional.of(new Receipt(c,null)));
        when(repository.operation(listing.deviceId())).thenReturn(Optional.of(new Operation(attempt,TRANSFERRING,t.transferId())));
        when(device.transfer(t,writer)).thenThrow(new Failure(DEPENDENCY_UNAVAILABLE));
        assertEquals(donation(DELIVERED,3),service.execute(c));
        var ordered = inOrder(device);
        ordered.verify(device).lookup(t);
        ordered.verify(device).transfer(t,writer);
        verify(publication,never()).close(any());
        verifyNoInteractions(outbox);
        noCompensation();
    }
}
