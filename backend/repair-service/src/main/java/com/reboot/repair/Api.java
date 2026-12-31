package com.reboot.repair;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class Api {
    private Api() {}

    record Response<T>(T data) {}
    record ErrorBody(String code, String message, List<String> details, String requestId) {}
    record Failure(ErrorBody error) {}
    record Create(UUID deviceId, UUID providerOrganizationId, String problem) {}
    interface Change { Long version(); }
    record Version(Long version) implements Change {}
    record Decision(Long version, UUID quoteId) implements Change {}
    record Offer(Long version, String work, String amount, String currency) implements Change {}
    record Quote(UUID id, String work, String amount, String currency, Instant createdAt) {}
    record Detail(UUID id, UUID deviceId, UUID providerOrganizationId, String problem, Repair.Status status,
                  long version, Quote quote, Instant createdAt, Instant updatedAt) {}
    record Summary(UUID id, UUID deviceId, UUID providerOrganizationId, Repair.Status status,
                   long version, Instant createdAt, Instant updatedAt) {}
    record History(long version, Repair.Status fromStatus, Repair.Status toStatus, String actorSide, Instant occurredAt) {}
    record Page<T>(List<T> items, String nextCursor) {}
    record Result(boolean created, Detail detail) {}
    enum Side { REQUESTER, PROVIDER }
}
