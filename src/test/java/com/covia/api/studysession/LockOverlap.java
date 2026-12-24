package com.covia.api.studysession;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 두 요청의 순서를 실제 DB 잠금 대기로 고정한다. {@code performance_schema}의 조회 권한이 필요하다. */
final class LockOverlap {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;

    interface Step {
        void run() throws Exception;
    }

    LockOverlap(BeanFactory beans) {
        db = beans.getBean(JdbcTemplate.class);
        transactions = beans.getBean(TransactionTemplate.class);
    }

    void run(Step first, Step second) throws Exception {
        run(first, second, () -> { });
    }

    /** first의 트랜잭션이 끝나기 전에 second가 그 잠금을 기다리기 시작했음을 확인하고, whileWaiting 뒤에 커밋한다. */
    void run(Step first, Step second, Step whileWaiting) throws Exception {
        try (var worker = Executors.newSingleThreadExecutor()) {
            Future<?> pending = transactions.execute(status -> {
                runUnchecked(first);
                var waiting = worker.submit(() -> {
                    second.run();
                    return null;
                });
                awaitWaiting(waiting);
                runUnchecked(whileWaiting);
                return waiting;
            });
            pending.get(10, TimeUnit.SECONDS);
        }
    }

    /** first의 트랜잭션이 끝나기 전에 second가 그 잠금을 기다리지 않고 끝나는지 확인한다. */
    void runWithoutWaiting(Step first, Step second) {
        try (var worker = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                runUnchecked(first);
                assertThat(worker.submit(() -> {
                    second.run();
                    return null;
                })).as("먼저 시작한 요청이 커밋되기 전").succeedsWithin(Duration.ofSeconds(10));
            });
        }
    }

    /** 현재 트랜잭션의 잠금을 기다리기 시작하면, 기다리는 DB 연결의 ID를 돌려준다. */
    List<Long> awaitWaiting(Future<?> waiting) {
        return await().pollInSameThread().pollInterval(Duration.ofMillis(20)).atMost(Duration.ofSeconds(10))
                .failFast("먼저 시작한 요청의 잠금을 기다리지 않고 끝났다", waiting::isDone)
                .until(() -> db.queryForList("""
                        select t.processlist_id from performance_schema.data_lock_waits w
                        join performance_schema.threads t on t.thread_id=w.requesting_thread_id
                        where w.blocking_thread_id=ps_current_thread_id()
                        """, Long.class), found -> !found.isEmpty());
    }

    private static void runUnchecked(Step step) {
        try {
            step.run();
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
