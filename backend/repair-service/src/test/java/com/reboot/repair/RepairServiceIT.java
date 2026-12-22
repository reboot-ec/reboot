package com.reboot.repair;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
        "spring.datasource.url=${REPAIR_TEST_JDBC_URL}",
        "spring.datasource.username=${REPAIR_TEST_DB_USER}",
        "spring.datasource.password=${REPAIR_TEST_DB_PASSWORD}",
        "spring.kafka.bootstrap-servers=${REPAIR_TEST_KAFKA:localhost:9092}",
        "repair.jobs=false", "reservation.subject=test-service"
})
class RepairServiceIT {
    @org.springframework.beans.factory.annotation.Autowired RepairRepository repository;

    @Test
    void contextLoads() {
        org.junit.jupiter.api.Assertions.assertNotNull(repository);
    }
}
