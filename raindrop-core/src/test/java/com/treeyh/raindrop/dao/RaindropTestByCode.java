package com.treeyh.raindrop.dao;

import com.treeyh.raindrop.BaseTest;
import com.treeyh.raindrop.Raindrop;
import com.treeyh.raindrop.exception.RaindropException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

/**
 * newIdByCode 真实数据库集成测试（未配置测试库时自动跳过）
 **/
public class RaindropTestByCode {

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
    public void testNewIdByCodeDistinctWithinCode() throws RaindropException {
        Raindrop.getInstance().init(BaseTest.getTestSecondConfig());
        Set<Long> accountIds = new HashSet<>();
        Set<Long> orderIds = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            Assertions.assertTrue(accountIds.add(Raindrop.getInstance().newIdByCode("account")));
            Assertions.assertTrue(orderIds.add(Raindrop.getInstance().newIdByCode("order")));
        }
        Assertions.assertEquals(1000, accountIds.size());
        Assertions.assertEquals(1000, orderIds.size());
    }
}
