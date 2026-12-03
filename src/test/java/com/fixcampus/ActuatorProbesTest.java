package com.fixcampus;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import com.fixcampus.config.ActuatorHealthConfig;
import com.fixcampus.config.SecurityConfig;
import com.fixcampus.security.CampusUserDetailsService;
import com.fixcampus.security.SessionLifecycle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ActuatorProbesTest.ProbeApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "fixcampus.health.db-timeout-ms=250")
class ActuatorProbesTest {
    private static final String READINESS = "/actuator/health/readiness";
    private static final String LIVENESS = "/actuator/health/liveness";

    @Autowired TestRestTemplate http;
    @Autowired StubDatabaseState database;
    @Autowired @Qualifier("dbHealthIndicator") HealthIndicator readiness;
    @MockitoBean CampusUserDetailsService accounts;

    @Test
    void concurrentReadinessChecksStayUpWithAHealthyDatabase() throws Exception {
        int workers = 8;
        int iterations = 2_000;
        var round = new CyclicBarrier(workers);
        var checks = new ArrayList<Future<Integer>>(workers);
        var executor = Executors.newFixedThreadPool(workers);
        try {
            for (int worker = 0; worker < workers; worker++) {
                checks.add(executor.submit(() -> {
                    int failures = 0;
                    for (int iteration = 0; iteration < iterations; iteration++) {
                        round.await(10, TimeUnit.SECONDS);
                        if (!Status.UP.equals(readiness.health().getStatus())) {
                            failures++;
                        }
                    }
                    return failures;
                }));
            }
            int failures = 0;
            for (var check : checks) {
                failures += check.get(30, TimeUnit.SECONDS);
            }
            assertThat(failures).as("non-UP results across %d readiness checks", workers * iterations).isZero();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void readinessTracksDatabaseOutageHangTimeoutAndRecoveryWhileLivenessStaysUp() throws Exception {
        database.mode = Mode.UP;
        assertProbe(READINESS, HttpStatus.OK, "UP");
        assertProbe(LIVENESS, HttpStatus.OK, "UP");

        database.mode = Mode.DOWN;
        assertProbe(READINESS, HttpStatus.SERVICE_UNAVAILABLE, "DOWN");
        assertProbe(LIVENESS, HttpStatus.OK, "UP");

        var releaseHang = new CountDownLatch(1);
        database.hangLatch = releaseHang;
        database.mode = Mode.HANG;
        long started = System.nanoTime();
        try {
            assertProbe(READINESS, HttpStatus.SERVICE_UNAVAILABLE, "DOWN");
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertThat(elapsedMs).isLessThan(1500L);
            assertProbe(LIVENESS, HttpStatus.OK, "UP");
        } finally {
            database.mode = Mode.UP;
            releaseHang.countDown();
        }

        // Wait briefly for the released hanging probe task to exit before verifying recovery.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (http.getForEntity(READINESS, String.class).getStatusCode() == HttpStatus.OK) {
                break;
            }
            Thread.sleep(25);
        }
        assertProbe(READINESS, HttpStatus.OK, "UP");
    }

    @ParameterizedTest
    @CsvSource({"GET,/actuator", "GET,/actuator/health", "GET,/actuator/env",
            "GET,/actuator/health/readiness/db", "POST,/actuator/health/readiness", "HEAD,/actuator/health/liveness"})
    void allOtherActuatorRequestsAreForbidden(String method, String path) {
        var response = http.exchange(path, HttpMethod.valueOf(method), HttpEntity.EMPTY, String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getHeaders()).doesNotContainKeys(HttpHeaders.LOCATION, HttpHeaders.SET_COOKIE);
    }

    private void assertProbe(String path, HttpStatus expectedStatus, String expectedHealth) {
        var response = http.getForEntity(path, String.class);
        assertThat(response.getStatusCode()).isEqualTo(expectedStatus);
        assertThat(response.getBody()).isEqualTo("{\"status\":\"" + expectedHealth + "\"}");
        assertThat(response.getHeaders()).doesNotContainKey(HttpHeaders.SET_COOKIE);
    }

    enum Mode { UP, DOWN, HANG }

    static class StubDatabaseState {
        volatile Mode mode = Mode.UP;
        volatile CountDownLatch hangLatch = new CountDownLatch(0);
    }

    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            DataSourceTransactionManagerAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            JpaRepositoriesAutoConfiguration.class,
            FlywayAutoConfiguration.class
    })
    @Import({SecurityConfig.class, ActuatorHealthConfig.class, SessionLifecycle.class})
    static class ProbeApplication {
        @Bean
        StubDatabaseState databaseState() {
            return new StubDatabaseState();
        }

        @Bean
        DataSource stubDataSource(StubDatabaseState state) {
            Connection validConnection = (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "isValid" -> state.mode == Mode.UP;
                        case "close" -> null;
                        case "toString" -> "StubConnection";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            return (DataSource) Proxy.newProxyInstance(
                    DataSource.class.getClassLoader(),
                    new Class<?>[]{DataSource.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "toString" -> "StubDataSource";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "getConnection" -> {
                            if (state.mode == Mode.DOWN) {
                                throw new SQLException("simulated outage");
                            }
                            if (state.mode == Mode.HANG) {
                                try {
                                    state.hangLatch.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    throw new SQLException("interrupted", interrupted);
                                }
                                if (state.mode != Mode.UP) {
                                    throw new SQLException("timed out");
                                }
                            }
                            yield validConnection;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
