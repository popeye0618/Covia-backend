package com.covia.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class BackendApplicationTests {

    @Test
    @Transactional
    void applicationTransactionsUseRepeatableRead(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select @@session.transaction_isolation", String.class))
                .isEqualTo("REPEATABLE-READ");
    }

}
