package com.reboot.repair;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepairDependencyTest {
    private final UUID id = UUID.randomUUID();
    private final Jwt jwt = Jwt.withTokenValue("fixture").header("alg","HS256").subject(id.toString()).build();
    private final ObjectMapper json = new ObjectMapper();

    @org.junit.jupiter.api.Test
    void missingWorkloadConfigurationT18() {
        var calls = spy(new Dependencies(json,mock(Signals.class),500,1500,0,false));
        var disabled = new DeviceClient(calls,"http://127.0.0.1:8083","","","","service");
        var binding = new RepairCreation.Binding(id,UUID.randomUUID(),"REPAIR",UUID.randomUUID(),UUID.randomUUID(),"service");
        assertEquals(503,assertThrows(RepairException.class,() -> disabled.acquire(binding,"actor")).status());
        assertEquals(503,assertThrows(RepairException.class,() -> disabled.lookup(binding)).status());
        assertEquals(503,assertThrows(RepairException.class,() -> disabled.release(binding)).status());
        verify(calls,never()).send(anyString(),anyString(),any());
    }

    @org.junit.jupiter.api.Test
    void stalledDeviceVerificationT11() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var gate = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/", exchange -> {
            try {
                gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        var meters = new SimpleMeterRegistry();
        try {
            var calls = spy(new Dependencies(json,new Signals(meters,mock(JdbcTemplate.class)),500,300,0,false));
            doReturn(new Dependencies.Reply(200,json.createObjectNode().put("token_type","Bearer").put("access_token","fixture")))
                    .when(calls).send(eq("issuer"),eq("token"),any());
            var client = new DeviceClient(calls,"http://127.0.0.1:"+server.getAddress().getPort(),
                    "https://issuer.test/token","repair",UUID.randomUUID().toString(),"service");
            var binding = new RepairCreation.Binding(id,UUID.randomUUID(),"REPAIR",UUID.randomUUID(),UUID.randomUUID(),"service");
            assertEquals(503,assertThrows(RepairException.class,() -> client.lookup(binding)).status());
            verify(calls,times(2)).send(eq("device"),eq("GET"),any());
            assertEquals(2,meters.get("repair.reservations").tag("outcome","timeout").counter().count());
        } finally {
            gate.countDown();
            server.stop(0);
            meters.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"COMPANY","NGO","RECYCLING_CENTER","INSTITUTION","SUSPENDED","missing","different"})
    void shopEvidenceT03(String mode) {
        var calls = spy(new Dependencies(json,mock(Signals.class),500,1500,0,false));
        var directory = new Directory(calls,"http://127.0.0.1:8081","http://127.0.0.1:8082",false);
        var body = json.createObjectNode();
        var data = body.putObject("data").put("id",mode.equals("different") ? UUID.randomUUID().toString() : id.toString())
                .put("status",mode.equals("SUSPENDED") ? mode : "ACTIVE");
        if (!mode.equals("missing")) data.put("organizationType",mode.equals("SUSPENDED") ? "REPAIR_SHOP" : mode);
        doReturn(new Dependencies.Reply(200,body)).when(calls).send(anyString(),anyString(),any());
        assertEquals(mode.equals("missing") || mode.equals("different") ? 503 : 422,
                assertThrows(RepairException.class,() -> directory.shop(jwt,id)).status());
    }

    @ParameterizedTest
    @ValueSource(strings={"issuer","device"})
    void unavailableWorkloadEvidenceT11(String service) {
        var calls = spy(new Dependencies(json,mock(Signals.class),500,1500,0,false));
        var client = new DeviceClient(calls,"https://device.test","https://issuer.test/token","repair",
                UUID.randomUUID().toString(),"service");
        var binding = new RepairCreation.Binding(id,UUID.randomUUID(),"REPAIR",UUID.randomUUID(),UUID.randomUUID(),"service");
        doReturn(new Dependencies.Reply(200,json.createObjectNode().put("token_type","Bearer").put("access_token","fixture")))
                .when(calls).send(eq("issuer"),eq("token"),any());
        doThrow(Dependencies.unavailable()).when(calls).send(eq(service),anyString(),any());
        assertEquals(503,assertThrows(RepairException.class,() -> client.lookup(binding)).status());
        if (service.equals("issuer")) verify(calls,never()).send(eq("device"),anyString(),any());
    }

    @ParameterizedTest
    @ValueSource(strings={"profile","shop","members"})
    void timeoutBudgetT11(String operation) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0), 0);
        var hits = new AtomicInteger();
        server.createContext("/", exchange -> {
            try {
                if (operation.equals("members") && !exchange.getRequestURI().getPath().endsWith("/members")) {
                    byte[] body = ("{\"data\":{\"id\":\""+id+"\",\"status\":\"ACTIVE\",\"organizationType\":\"REPAIR_SHOP\"}}")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200,body.length);
                    exchange.getResponseBody().write(body);
                } else {
                    hits.incrementAndGet();
                    exchange.sendResponseHeaders(504,-1);
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        var meters = new SimpleMeterRegistry();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var calls = new Dependencies(json,new Signals(meters,mock(JdbcTemplate.class)),500,1500,0,false);
            var directory = new Directory(calls,base,base,false);
            var error = assertThrows(RepairException.class, () -> {
                switch (operation) {
                    case "profile" -> directory.profile(jwt);
                    case "shop" -> directory.shop(jwt,id);
                    default -> directory.scoped(jwt,new RepairAccess.Actor(id,"ORGANIZATIONAL","VERIFIED",null),id);
                }
            });
            assertEquals(503,error.status());
            assertEquals(2,hits.get());
            assertEquals(2,meters.get("repair.dependency.errors").tag("reason","timeout").counter().count());
        } finally {
            server.stop(0);
            meters.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"reservationId","operationId","deviceId","requesterId","purpose","serviceSubject","state"})
    void remoteBindingT18(String field) {
        var calls = mock(Dependencies.class);
        when(calls.origin(anyString(),anyString())).thenReturn(java.net.URI.create("https://device.test"));
        var client = new DeviceClient(calls,"https://device.test","https://issuer.test/token","repair",
                UUID.randomUUID().toString(),"service");
        var binding = new RepairCreation.Binding(id,UUID.randomUUID(),"REPAIR",UUID.randomUUID(),UUID.randomUUID(),"service");
        var body = json.createObjectNode();
        com.fasterxml.jackson.databind.node.ObjectNode data = json.valueToTree(binding);
        data.put("state","ACTIVE").put(field,UUID.randomUUID().toString());
        body.set("data",data);
        when(calls.send(eq("issuer"),eq("token"),any())).thenReturn(new Dependencies.Reply(200,
                json.createObjectNode().put("access_token","fixture").put("token_type","Bearer")));
        when(calls.send(eq("device"),eq("PUT"),any())).thenReturn(new Dependencies.Reply(201,body));
        assertEquals(field.equals("state") ? "DEPENDENCY_UNAVAILABLE" : "RESERVATION_INCONSISTENT",
                assertThrows(RepairException.class, () -> client.acquire(binding,"actor")).getCode());
        data.remove(field);
        assertEquals(503,assertThrows(RepairException.class, () -> client.acquire(binding,"actor")).status());
    }

    @ParameterizedTest
    @ValueSource(strings={"PENDING","CONFLICT","missing","inactive","unknown"})
    void profileEvidenceT15(String mode) {
        var calls = spy(new Dependencies(json,mock(Signals.class),500,1500,0,false));
        var directory = new Directory(calls,"http://127.0.0.1:8081","http://127.0.0.1:8082",false);
        var body = json.createObjectNode();
        var data = body.putObject("data").put("id",id.toString()).put("accountCategory","INDIVIDUAL")
                .put("status",mode.equals("inactive") ? "INACTIVE" : "ACTIVE");
        if (!mode.equals("missing")) data.put("classificationStatus",mode.equals("inactive") ? "VERIFIED" : mode);
        doReturn(new Dependencies.Reply(200,body)).when(calls).send(anyString(),anyString(),any());
        assertEquals(mode.equals("missing") || mode.equals("unknown") ? 503 : 403,
                assertThrows(RepairException.class, () -> directory.profile(jwt)).status());
    }
}
