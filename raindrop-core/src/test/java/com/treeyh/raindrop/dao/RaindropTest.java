package com.treeyh.raindrop.dao;

import com.treeyh.raindrop.BaseTest;
import com.treeyh.raindrop.Raindrop;
import com.treeyh.raindrop.config.RaindropConfig;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.utils.Utils;
import com.treeyh.raindrop.worker.RaindropSnowflakeWorker;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 真实数据库集成测试（未配置测试库时自动跳过）
 **/
@Slf4j
public class RaindropTest {

    @BeforeAll
    public static void initTest() {
        BaseTest.initTestDataSource();
    }

    @BeforeEach
    public void dropTable() {
        Assumptions.assumeTrue(BaseTest.hasTestDatabaseConfig(),
                "Skip integration test: configure RAINDROP_TEST_DB_URL or test_config.local.properties");
        BaseTest.dropTable();
    }

    @AfterEach
    public void tearDown() {
        Raindrop.getInstance().close();
    }

    @Test
    public void testInitAndNewId() throws RaindropException {
        Raindrop.getInstance().init(BaseTest.getTestMillisecondConfig());
        long workerId = Raindrop.getInstance().getWorkerId();
        Assertions.assertTrue(workerId >= BaseTest.beginId && workerId <= BaseTest.endId);

        long id1 = Raindrop.getInstance().newId();
        long id2 = Raindrop.getInstance().newId();
        Assertions.assertTrue(id1 > 0);
        Assertions.assertTrue(id2 > id1);
    }

    @Test
    public void testInitRepeatabilityWorker() throws RaindropException {
        RaindropConfig config = BaseTest.getTestSecondConfig();

        Raindrop.getInstance().init(config);
        long workerId = RaindropSnowflakeWorker.getInstance().getWorkerId();

        Raindrop.getInstance().init(config);
        long workerId2 = RaindropSnowflakeWorker.getInstance().getWorkerId();

        Assertions.assertEquals(workerId + 1, workerId2);
    }

    @Test
    @Disabled("manual benchmark test")
    public void testNewIdBenchmark() throws RaindropException {
        Raindrop.getInstance().init(BaseTest.getTestSecondConfig());
        Utils.sleep(3 * 1000L);

        CountDownLatch countDownLatch = new CountDownLatch(5);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(5, 5, 10, TimeUnit.SECONDS, new LinkedBlockingQueue<>());

        for (int i = 0; i < 5; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    BaseTest.benchmarkNewId(idx, 1_000_000, false);
                } catch (RaindropException e) {
                    log.error(e.getMessage(), e);
                } finally {
                    countDownLatch.countDown();
                }
            });
        }
        try {
            countDownLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        executor.shutdown();
    }
}
