package com.fixcampus.config;

import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ActuatorHealthConfig {

    @Bean(name = "dbHealthIndicator", destroyMethod = "close")
    DatabaseReadinessHealthIndicator dbHealthIndicator(DataSource dataSource,
            @Value("${fixcampus.health.db-timeout-ms:3000}") long timeoutMs) {
        return new DatabaseReadinessHealthIndicator(dataSource, timeoutMs);
    }

    static final class DatabaseReadinessHealthIndicator implements HealthIndicator, AutoCloseable {
        private final DataSource dataSource;
        private final long timeoutMs;
        private final int validationTimeoutSeconds;
        private final ExecutorService executor;
        private final AtomicReference<CompletableFuture<Health>> inFlight = new AtomicReference<>();

        DatabaseReadinessHealthIndicator(DataSource dataSource, long timeoutMs) {
            if (timeoutMs <= 0) {
                throw new IllegalArgumentException("fixcampus.health.db-timeout-ms must be positive.");
            }
            this.dataSource = dataSource;
            this.timeoutMs = timeoutMs;
            this.validationTimeoutSeconds = (int) Math.max(1L, Math.min(2L, Math.ceilDiv(timeoutMs, 1000L)));
            this.executor = Executors.newSingleThreadExecutor(runnable -> {
                var thread = new Thread(runnable, "fixcampus-db-readiness");
                thread.setDaemon(true);
                return thread;
            });
        }

        @Override
        public Health health() {
            var probe = acquireProbe();
            try {
                return probe.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                return Health.down().build();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return Health.down().build();
            } catch (Exception failure) {
                return Health.down().build();
            }
        }

        private CompletableFuture<Health> acquireProbe() {
            while (true) {
                var probe = inFlight.get();
                if (probe != null && !probe.isDone()) {
                    return probe;
                }
                var created = new CompletableFuture<Health>();
                if (!inFlight.compareAndSet(probe, created)) {
                    continue;
                }
                try {
                    executor.execute(() -> {
                        try {
                            created.complete(checkDatabase());
                        } catch (Throwable failure) {
                            created.complete(Health.down().build());
                        } finally {
                            inFlight.compareAndSet(created, null);
                        }
                    });
                } catch (RejectedExecutionException shutdown) {
                    created.complete(Health.down().build());
                    inFlight.compareAndSet(created, null);
                }
                return created;
            }
        }

        private Health checkDatabase() {
            try (var connection = dataSource.getConnection()) {
                return connection.isValid(validationTimeoutSeconds) ? Health.up().build() : Health.down().build();
            } catch (SQLException failure) {
                return Health.down().build();
            }
        }

        @Override
        public void close() {
            executor.shutdownNow();
            var probe = inFlight.getAndSet(null);
            if (probe != null) {
                probe.complete(Health.down().build());
            }
        }
    }
}
