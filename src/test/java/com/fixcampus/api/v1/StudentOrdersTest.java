package com.fixcampus.api.v1;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.fixcampus.AttachmentFixtures;
import com.fixcampus.form.OrderFilterForm;
import com.fixcampus.repository.UserRepository;
import com.fixcampus.security.CampusPrincipal;
import com.fixcampus.service.RepairOrderService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(StudentOrdersTest.TransactionConfig.class)
class StudentOrdersTest {
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import(StudentOrders.class)
    static class TransactionConfig {
        @Bean PlatformTransactionManager transactionManager() { return AttachmentFixtures.transactions(); }
    }

    @Autowired StudentOrders studentOrders;
    @MockitoBean JdbcTemplate jdbc;
    @MockitoBean RepairOrderService orders;
    @MockitoBean UserRepository users;

    @Test
    void listRunsCountAndPageInTheSameReadOnlyTransaction() {
        var actor = mock(CampusPrincipal.class);
        when(actor.getId()).thenReturn(1L);
        var queryTransactions = new ArrayList<TransactionStatus>();
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*)"), eq(Long.class), eq(1L))).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            queryTransactions.add(TransactionAspectSupport.currentTransactionStatus());
            return 0L;
        });
        when(jdbc.query(startsWith("SELECT id,"), ArgumentMatchers.<RowMapper<Map<String, Object>>>any(),
                eq(1L), eq(20), eq(0L))).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            queryTransactions.add(TransactionAspectSupport.currentTransactionStatus());
            return List.of();
        });

        assertThat(studentOrders.list(actor, 0, 20, "createdAt,desc", new OrderFilterForm()))
                .containsEntry("totalElements", 0L)
                .containsEntry("items", List.of());
        assertThat(queryTransactions).hasSize(2);
        assertThat(queryTransactions.get(1)).isSameAs(queryTransactions.get(0));
    }
}
