package com.reboot.donation;

import java.util.UUID;

record Donation(UUID id, Listing listing, UUID recipientId, UUID requesterId, String purpose,
                Status status, long version) {
    enum Status { REQUESTED, ACCEPTED, REJECTED, CANCELLED, DELIVERED, COMPLETED }
    record Listing(UUID publicationId, UUID deviceId, UUID donorId, long listingVersion, long ownershipRevision) {}
}
