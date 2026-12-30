package com.unifiedsupportinbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.unifiedsupportinbox.testing.TestInfrastructure;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
class InstanceLeadershipIntegrationTests {

    @Test void backgroundWorkBelongsToOneInstanceAndMovesWhenItStops() {
        try (PostgreSQLContainer postgres = TestInfrastructure.postgres()) {
            postgres.start();
            HikariDataSource oldVersion = pool(postgres);
            try (HikariDataSource newVersion = pool(postgres)) {
                var before = new InstanceLeadership(oldVersion, true);
                var after = new InstanceLeadership(newVersion, true);
                assertThat(before.active()).isTrue();
                assertThat(after.active()).isFalse();

                oldVersion.close();

                await().atMost(Duration.ofSeconds(10)).until(after::active);
            }
        }
    }

    @Test void aSingleInstanceNeedsNoLock() {
        assertThat(new InstanceLeadership(null, false).active()).isTrue();
    }

    private static HikariDataSource pool(PostgreSQLContainer postgres) {
        var pool = new HikariDataSource();
        pool.setJdbcUrl(postgres.getJdbcUrl());
        pool.setUsername(postgres.getUsername());
        pool.setPassword(postgres.getPassword());
        pool.setMaximumPoolSize(2);
        return pool;
    }
}
