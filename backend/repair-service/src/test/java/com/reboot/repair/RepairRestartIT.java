package com.reboot.repair;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.annotation.DirtiesContext;

import java.util.UUID;

import static com.reboot.repair.RepairCreation.Reservation;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${REPAIR_TEST_JDBC_URL}",
        "spring.datasource.username=${REPAIR_TEST_DB_USER}",
        "spring.datasource.password=${REPAIR_TEST_DB_PASSWORD}",
        "spring.kafka.bootstrap-servers=${REPAIR_TEST_KAFKA:localhost:9092}",
        "repair.jobs=false", "reservation.subject=test-service"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@MockBean({DeviceClient.class, Directory.class})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RepairRestartIT {
    @Autowired ApplicationContext context;
    @Autowired RepairRepository repository;
    @Autowired RepairService service;
    @Autowired Recovery recovery;
    @Autowired JdbcTemplate db;

    private final UUID owner = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();
    private final Api.Create input = new Api.Create(UUID.randomUUID(), UUID.randomUUID(), "Panel");
    private final Jwt actor = Jwt.withTokenValue("fixture").header("alg","HS256").subject(owner.toString()).build();
    private ApplicationContext previous;
    private RepairCreation.Binding grant;

    // The two ordered phases deliberately share only the remote grant and durable state.
    @Test
    @Order(1)
    @DirtiesContext
    void interruptAfterGrantAndBeforeCleanupT17() {
        previous = context;
        grant = repository.begin(owner,key,input).intent().binding();
        var other = repository.begin(owner,UUID.randomUUID(),
                new Api.Create(UUID.randomUUID(),input.providerOrganizationId(),"Cable")).intent();
        repository.finish(other,new Repair(Repair.Status.REQUESTED,1,null));
        repository.update(repository.get(other.id()),new RepairAccess.Actor(owner,"INDIVIDUAL","VERIFIED",null),
                RepairAccess.Action.CANCEL,new Api.Version(1L));
        assertTrue(db.queryForObject("select release_pending from repair_creation_intents where repair_id=?",
                Boolean.class,other.id()));
    }

    @Test
    @Order(2)
    void recoverPersistedBindingsAfterApplicationRestartT17() {
        assertNotSame(previous,context);
        var device = context.getBean(DeviceClient.class);
        var directory = context.getBean(Directory.class);
        var terminal = db.queryForObject("select repair_id from repair_creation_intents "
                + "where requester_id=? and release_pending",UUID.class,owner);
        var release = repository.current(terminal).binding();
        when(device.release(any())).thenAnswer(i -> new Reservation(i.getArgument(0),"RELEASED"));
        when(device.lookup(grant)).thenReturn(new Reservation(grant,"ACTIVE"));
        when(directory.profile(actor)).thenReturn(new RepairAccess.Actor(owner,"INDIVIDUAL","VERIFIED",null));
        var created = service.create(actor,key,input);
        assertTrue(created.created());
        assertEquals(grant.operationId(),created.detail().id());
        verify(device,never()).acquire(any(),anyString());
        recovery.run();
        verify(device).release(release);
        verify(device,never()).release(grant);
        assertTrue(db.queryForObject("select not release_pending and closed_at is not null "
                + "from repair_creation_intents where repair_id=?",Boolean.class,terminal));
        assertEquals(1,db.queryForObject("select count(*) from repair_outbox where repair_id=?",
                Integer.class,grant.operationId()));
    }
}
