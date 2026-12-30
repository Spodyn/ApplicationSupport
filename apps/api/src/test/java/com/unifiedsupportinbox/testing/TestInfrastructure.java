package com.unifiedsupportinbox.testing;

import org.flywaydb.core.Flyway;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared builders for isolated backend integration-test infrastructure.
 *
 * <p>Each test suite owns the containers it creates from this class. There are
 * deliberately no process-wide singleton containers, so suites can execute in
 * parallel without sharing databases, queues, object storage, or host ports.</p>
 *
 * <p>The MinIO test image is built from the reviewed upstream source revision by
 * {@code infra/minio/build-source-images.sh server}. CI runs that preparation
 * step before integration tests; local integration runs must do the same once
 * per clean Docker image cache.</p>
 */
public final class TestInfrastructure {

    private static final DockerImageName POSTGRES_IMAGE = DockerImageName.parse("postgres:18.7");
    private static final DockerImageName RABBITMQ_IMAGE = DockerImageName.parse("rabbitmq:4.3.9-management");
    private static final DockerImageName MAILPIT_IMAGE = DockerImageName.parse(
            "axllent/mailpit:v1.34.1@sha256:1c0beb8db617aa61841cfcbb166529a6c246f606059038e3b0bf08d609fbfb3d");
    private static final DockerImageName MINIO_IMAGE = DockerImageName.parse("usi/minio:RELEASE.2025-10-15T17-29-55Z-usi1");

    private TestInfrastructure() {
    }

    public static PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(POSTGRES_IMAGE)
                .withDatabaseName("usi_test")
                .withUsername("usi_test")
                .withPassword("usi_test");
    }

    public static RabbitMQContainer rabbitMq() {
        return new RabbitMQContainer(RABBITMQ_IMAGE);
    }

    /**
     * Creates optional S3-compatible storage for suites that exercise object
     * storage. The container is intentionally not shared globally.
     */
    public static GenericContainer<?> minio() {
        GenericContainer<?> minio = new GenericContainer<>(MINIO_IMAGE);
        minio.withEnv("MINIO_ROOT_USER", "usi-test-access");
        minio.withEnv("MINIO_ROOT_PASSWORD", "usi-test-secret-key");
        minio.withCommand("server", "/data", "--console-address", ":9001");
        minio.withExposedPorts(9000);
        minio.waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000).forStatusCode(200));
        return minio;
    }

    /**
     * Disposable fake SMTP server (port 1025) with an HTTP inspection API (port 8025). It accepts
     * every message and never relays, so system-mail tests never reach a real mailbox.
     */
    public static GenericContainer<?> mailpit() {
        GenericContainer<?> mailpit = new GenericContainer<>(MAILPIT_IMAGE);
        mailpit.withExposedPorts(1025, 8025);
        mailpit.waitingFor(Wait.forHttp("/livez").forPort(8025).forStatusCode(200));
        return mailpit;
    }

    /**
     * Resets one suite-owned PostgreSQL instance to a fresh Flyway-managed
     * schema. Once E03 adds migrations this method automatically reapplies the
     * complete migration chain from zero.
     */
    public static void resetPostgres(PostgreSQLContainer postgres) {
        Flyway flyway = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .cleanDisabled(false)
                .load();
        flyway.clean();
        flyway.migrate();
    }
}
