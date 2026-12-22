package com.reboot.repair;

import com.reboot.common.web.ApiErrors;
import jakarta.annotation.PreDestroy;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static com.reboot.repair.RepairAccess.*;
import static com.reboot.repair.RepairCreation.*;
import static com.reboot.repair.RepairRepository.*;

@Service
class RepairService {
    private final RepairRepository repository;
    private final Directory directory;
    private final DeviceClient device;
    private final Signals signals;
    private final String cursorSecret;
    private final ExecutorService checks = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(80), new ThreadPoolExecutor.AbortPolicy());

    RepairService(RepairRepository repository, Directory directory, DeviceClient device, Signals signals,
                  @Value("${repair.cursor-secret:}") String cursorSecret) {
        this.repository = repository;
        this.directory = directory;
        this.device = device;
        this.signals = signals;
        this.cursorSecret = cursorSecret;
    }

    @PreDestroy
    void shutdown() { checks.shutdownNow(); }

    Api.Result create(Jwt jwt, UUID key, Api.Create input) {
        return measured(Action.CREATE, () -> {
            Actor actor = directory.profile(jwt);
            new RepairAccess(actor.userId(), null).require(actor, Action.CREATE);
            if (key == null || input.deviceId() == null || input.providerOrganizationId() == null) {
                throw new RepairException("VALIDATION_FAILED");
            }
            var normalized = new Api.Create(input.deviceId(), input.providerOrganizationId(), Repair.text(input.problem()));
            Intent intent = repository.find(actor.userId(), key);
            boolean fresh = false;
            if (intent == null) {
                directory.shop(jwt, normalized.providerOrganizationId());
                var attempt = repository.begin(actor.userId(), key, normalized);
                intent = attempt.intent();
                fresh = attempt.fresh();
            } else {
                intent.matching(normalized);
            }
            return resume(jwt, actor, intent, fresh);
        });
    }

    private Api.Result resume(Jwt jwt, Actor actor, Intent intent, boolean fresh) {
        UUID id = intent.id();
        if ("CREATED".equals(intent.outcome())) return replay(jwt, id);
        var acquisition = new RepairCreation(new Reservations() {
            public Reservation acquire(Binding binding) {
                if (!"PENDING".equals(repository.current(id).outcome())) throw new RepairException("CREATION_ABANDONED");
                return device.acquire(binding, jwt.getTokenValue());
            }
            public Reservation lookup(Binding binding) { return device.lookup(binding); }
        });
        boolean created;
        try {
            if (!fresh) directory.shop(jwt, intent.input().providerOrganizationId());
            Repair initial = fresh ? acquisition.create(intent.binding()) : acquisition.resume(intent.binding());
            Actor refreshed = directory.profile(jwt);
            new RepairAccess(actor.userId(), null).require(refreshed, Action.CREATE);
            directory.shop(jwt, intent.input().providerOrganizationId());
            created = repository.finish(intent, initial);
        } catch (DuplicateKeyException conflict) {
            if ("CREATED".equals(repository.current(id).outcome())) return replay(jwt, id);
            repository.abandon(id, "ACTIVE_REPAIR");
            throw new RepairException("ACTIVE_REPAIR");
        } catch (RepairException failure) {
            if ("WORKLOAD_DENIED".equals(failure.getCode())) throw Dependencies.unavailable();
            if ("RESERVATION_INCONSISTENT".equals(failure.getCode())) {
                signals.event("reservation", "inconsistent");
                repository.quarantine(id);
            }
            if (failure.status() < 500 && failure.status() != 401) repository.abandon(id, failure.getCode());
            if ("CREATED".equals(repository.current(id).outcome())) return replay(jwt, id);
            throw failure;
        }
        if (!created) return replay(jwt, id);
        return new Api.Result(true, repository.get(id).detail());
    }

    private Api.Result replay(Jwt jwt, UUID id) {
        return new Api.Result(false, detail(jwt, id, null));
    }

    private Actor actor(Jwt token, UUID organization) {
        return directory.scoped(token, directory.profile(token), organization);
    }

    private void authorize(Snapshot row, Actor actor, Action action) {
        new RepairAccess(row.binding().requesterId(), row.shop()).require(actor, action);
    }

    private void protectedCase(Snapshot row) {
        if (row.repair().terminal()) return;
        try {
            verify(row.binding(), device.lookup(row.binding()));
        } catch (RepairException failure) {
            if ("DEPENDENCY_UNAVAILABLE".equals(failure.getCode())) throw failure;
            if ("WORKLOAD_DENIED".equals(failure.getCode())) throw Dependencies.unavailable();
            if (repository.get(row.id()).repair().version() != row.repair().version()) {
                throw new RepairException("VERSION_CONFLICT");
            }
            signals.event("reservation", "inconsistent");
            throw new RepairException("RESERVATION_INCONSISTENT");
        }
    }

    Api.Detail detail(Jwt jwt, UUID id, UUID organization) {
        Actor actor = actor(jwt, organization);
        Snapshot row = repository.get(id);
        authorize(row, actor, Action.READ);
        protectedCase(row);
        return row.detail();
    }

    Api.Detail change(Jwt jwt, UUID id, UUID organization, Action action, Api.Change command) {
        return measured(action, () -> {
            Actor actor = actor(jwt, organization);
            Snapshot row = repository.get(id);
            authorize(row, actor, action);
            if (command.version() == null || command.version() <= 0
                    || command instanceof Api.Decision decision && decision.quoteId() == null) {
                throw new RepairException("VALIDATION_FAILED");
            }
            if (command.version() != row.repair().version()) throw new RepairException("VERSION_CONFLICT");
            if (row.repair().terminal()) throw new RepairException("INVALID_TRANSITION");
            if (action == Action.ACCEPT) directory.shop(jwt, row.shop());
            protectedCase(row);
            return repository.update(row, actor, action, command).detail();
        });
    }

    Api.Page<Api.History> history(Jwt jwt, UUID id, UUID organization, int limit, String cursor) {
        Actor actor = actor(jwt, organization);
        Snapshot row = repository.get(id);
        authorize(row, actor, Action.READ);
        protectedCase(row);
        var codec = new PageCursor(cursorSecret, "history|" + actor.userId() + "|" + organization + "|" + id);
        long after = cursor == null ? 0 : Long.parseLong(codec.decode(cursor));
        var items = repository.history(id, after, row.repair().version(), limit + 1);
        String next = items.size() > limit ? codec.encode(Long.toString(items.get(limit-1).version())) : null;
        return new Api.Page<>(items.stream().limit(limit).toList(), next);
    }

    Api.Page<Api.Summary> list(Jwt jwt, Api.Side side, UUID organization, Repair.Status status, int limit, String cursor) {
        Actor actor = actor(jwt, organization);
        boolean provider = side == Api.Side.PROVIDER;
        if (provider != (organization != null)) throw new RepairException("FORBIDDEN");
        UUID scope = provider ? organization : actor.userId();
        new RepairAccess(actor.userId(), organization).require(actor, Action.READ);
        var codec = new PageCursor(cursorSecret, "list|" + actor.userId() + "|" + side + "|" + scope + "|" + status);
        String[] last = cursor == null ? null : codec.decode(cursor).split(",");
        var rows = repository.list(scope, provider, status, last == null ? null : OffsetDateTime.parse(last[0]),
                last == null ? null : UUID.fromString(last[1]), limit + 1);
        List<Snapshot> page = rows.stream().limit(limit).toList();
        for (Snapshot row : page) authorize(row, actor, Action.READ);
        verifyPage(page);
        String next = null;
        if (rows.size() > limit) {
            var tail = page.get(limit-1);
            next = codec.encode(tail.created().atOffset(ZoneOffset.UTC) + "," + tail.id());
        }
        return new Api.Page<>(page.stream().map(Snapshot::summary).toList(), next);
    }

    private void verifyPage(List<Snapshot> rows) {
        String requestId = ApiErrors.requestId();
        Long deadline = Dependencies.DEADLINE.get();
        List<Future<?>> pending = new ArrayList<>();
        try {
            for (var row : rows) {
                if (row.repair().terminal()) continue;
                pending.add(checks.submit(() -> {
                    try (var ignored = MDC.putCloseable("requestId", requestId)) {
                        Dependencies.DEADLINE.set(deadline);
                        protectedCase(row);
                    } finally {
                        Dependencies.DEADLINE.remove();
                    }
                }));
            }
            for (var check : pending) check.get(Dependencies.remaining(5000), TimeUnit.MILLISECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RepairException error) throw error;
            throw Dependencies.unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw Dependencies.unavailable();
        } catch (RejectedExecutionException | TimeoutException failure) {
            throw Dependencies.unavailable();
        } finally {
            pending.forEach(task -> task.cancel(true));
        }
    }

    private <T> T measured(Action action, Supplier<T> change) {
        long start = System.nanoTime();
        try {
            T value = change.get();
            boolean replay = value instanceof Api.Result result && !result.created();
            signals.transition(action.name(), replay ? "replay" : "committed", "OK", start);
            return value;
        } catch (RuntimeException error) {
            var failure = error instanceof RepairException e ? e : new RepairException("INTERNAL_ERROR");
            String outcome = switch (failure.status()) {
                case 401, 403 -> "forbidden";
                case 409 -> "conflict";
                case 400, 422 -> "invalid";
                case 503 -> "unavailable";
                default -> "error";
            };
            signals.transition(action.name(), outcome, failure.getCode(), start);
            throw error;
        }
    }
}
