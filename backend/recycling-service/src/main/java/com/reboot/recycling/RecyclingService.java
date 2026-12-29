package com.reboot.recycling;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
class RecyclingService {
    enum Action { ACCEPT, REJECT, RECEIVE, PROCESS, COMPLETE, CANCEL }
    enum Error { FORBIDDEN, NOT_FOUND, INVALID_TRANSITION, VERSION_CONFLICT, OPERATION_PENDING,
        KEY_REUSED, INELIGIBLE, DEPENDENCY_UNAVAILABLE, UNAUTHORIZED, INTERNAL_ERROR }

    static class Failure extends RuntimeException {
        final Error code;

        Failure(Error code) {
            super(code.name());
            this.code = code;
        }

        int status() {
            return switch (code) {
                case UNAUTHORIZED -> 401;
                case FORBIDDEN -> 403;
                case NOT_FOUND -> 404;
                case INVALID_TRANSITION, INELIGIBLE -> 422;
                case DEPENDENCY_UNAVAILABLE -> 503;
                case INTERNAL_ERROR -> 500;
                default -> 409;
            };
        }
    }

    record Actor(UUID userId, UUID organizationId) {}
    record Profile(String status, String classificationStatus, String accountCategory) {}
    record Membership(String organizationType, String organizationStatus, String membershipStatus, String role) {}
    record CreateRequest(UUID deviceId, UUID providerOrganizationId, String notes) {}
    record Command(UUID key, Actor actor, UUID recyclingId, Action action, long expectedVersion) {}
    record Created(RecyclingRequest request, boolean fresh) {}

    private final RecyclingStore store;
    private final RecyclingSecurity security;
    private final Directory directory;
    private final DeviceClient device;
    private final PublicationClient publication;

    RecyclingService(RecyclingStore store, RecyclingSecurity security, Directory directory,
                     DeviceClient device, PublicationClient publication) {
        this.store = store;
        this.security = security;
        this.directory = directory;
        this.device = device;
        this.publication = publication;
    }

    Created submit(Actor actor, UUID key, CreateRequest request) {
        throw new UnsupportedOperationException("RED: recycling request creation is not implemented");
    }

    RecyclingRequest execute(Command command) {
        throw new UnsupportedOperationException("RED: recycling lifecycle commands are not implemented");
    }
}
