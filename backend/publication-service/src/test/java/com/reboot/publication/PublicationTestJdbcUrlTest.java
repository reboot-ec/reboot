package com.reboot.publication;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PublicationTestJdbcUrlTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "jdbc:postgresql://127.0.0.1:15435/publication_test_db?sslmode=disable",
            "jdbc:postgresql://localhost:15435/publication_test_db",
            "jdbc:postgresql://localhost:15435/publication_test_db?sslmode=disable&ApplicationName=Publication%20IT"
    })
    void acceptsLoopbackPublicationDatabaseUrls(String url) {
        assertThat(PublicationTestJdbcUrl.isLocal(url)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "jdbc:postgresql://database.example:5432/publication_db",
            "jdbc:postgresql://127.0.0.1:5435/publication_db?sslmode=disable",
            "jdbc:postgresql://localhost:5435,other.example:5432/publication_db",
            "jdbc:postgresql://localhost:5435/device_db",
            "jdbc:postgresql://localhost:65536/publication_db",
            "jdbc:postgresql://user@localhost:5435/publication_db",
            "jdbc:postgresql://localhost:5435/publication_db?sslmode=disable&PGHOST=other.example",
            "jdbc:postgresql://localhost:5435/publication_db?service=remote",
            "jdbc:postgresql://localhost:5435/publication_db?sslmode=disable#fragment"
    })
    void rejectsRemoteOrInvalidDatabaseUrls(String url) {
        assertThat(PublicationTestJdbcUrl.isLocal(url)).isFalse();
    }
}
