package com.lmplatform.admin.repository;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.lmplatform.admin.model.AdminUserSummary;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

class AdminUserSortTest {
    @ParameterizedTest
    @CsvSource({
        "conversationCount,conversation_count,asc,ASC", "conversationCount,conversation_count,desc,DESC",
        "totalTokens,total_tokens,asc,ASC", "totalTokens,total_tokens,desc,DESC",
        "apiUsedTokens,api_used_tokens,asc,ASC", "apiUsedTokens,api_used_tokens,desc,DESC",
        "apiRequestCount,api_request_count,asc,ASC", "apiRequestCount,api_request_count,desc,DESC"
    })
    void sortsAggregatedValuesBeforePaginationWithStableTies(String key, String column, String direction, String sqlDirection) {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(35L);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<AdminUserSummary>>any(), any(Object[].class)))
                .thenReturn(List.of());
        var result = new AdminRepository(jdbc).users(" Alice ", 1, 20, key, direction);
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), org.mockito.ArgumentMatchers.<RowMapper<AdminUserSummary>>any(),
                eq(10_000_000L), eq("alice"), eq("%alice%"), eq("%alice%"), eq("%alice%"), eq("%alice%"), eq(20), eq(20));
        assertThat(sql.getValue()).contains("COALESCE(conversations.conversation_count, 0) AS conversation_count")
                .contains("COALESCE(api_usage.used_tokens, 0) AS api_used_tokens")
                .endsWith("ORDER BY " + column + " " + sqlDirection + ", user_account.id ASC LIMIT ? OFFSET ?");
        assertThat(result.total()).isEqualTo(35);
        assertThat(result.page()).isEqualTo(1);
    }

    @Test
    void rejectsUntrustedSqlIdentifiersAndDirectionBeforeQuerying() {
        var jdbc = mock(JdbcTemplate.class);
        var repository = new AdminRepository(jdbc);
        assertThatThrownBy(() -> repository.users("", 0, 20, "totalTokens; DROP TABLE app_user", "desc"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode().value()).isEqualTo(400));
        assertThatThrownBy(() -> repository.users("", 0, 20, "apiUsedTokens", "desc; --"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(jdbc);
    }
}
