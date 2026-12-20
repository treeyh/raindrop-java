package com.treeyh.raindrop.dao;

import com.treeyh.raindrop.BaseTest;
import com.treeyh.raindrop.config.RaindropDbConfig;
import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.dao.mysql.RaindropWorkerMySqlDAO;
import com.treeyh.raindrop.dao.postgresql.RaindropWorkerPostgreSqlDAO;
import com.treeyh.raindrop.model.RaindropWorkerPO;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.Objects;

/**
 * DAO 真实数据库集成测试（支持 MySQL 与 PostgreSQL，未配置测试库时自动跳过）
 **/
@Slf4j
public class RaindropWorkerMySqlDAOTest {

    private static AbstractRaindropWorkerDAO dao;

    @BeforeAll
    public static void initTest() throws Exception {
        if (!BaseTest.hasTestDatabaseConfig()) {
            return;
        }
        BaseTest.initTestDataSource();
        RaindropDbConfig dbConfig = BaseTest.getDefaultRaindropDbConfig();
        if (Objects.equals(Consts.DB_TYPE_POSTGRESQL, dbConfig.getDbType().toLowerCase())) {
            dao = new RaindropWorkerPostgreSqlDAO();
        } else {
            dao = new RaindropWorkerMySqlDAO();
        }
        dao.initConn(dbConfig);
    }

    @AfterAll
    public static void tearDownAll() {
        if (dao != null) {
            dao.close();
        }
    }

    @BeforeEach
    public void dropTable() {
        Assumptions.assumeTrue(BaseTest.hasTestDatabaseConfig(),
                "Skip DAO integration test: configure RAINDROP_TEST_DB_URL or test_config.local.properties");
        BaseTest.dropTable();
    }

    @Test
    public void testGetNowTimeAndUnixTime() throws Exception {
        Date date = dao.getNowTime();
        Long unixTime = dao.getUnixTime();
        log.info("db now={}, unix={}", date, unixTime);
        Assertions.assertNotNull(date);
        Assertions.assertNotNull(unixTime);
        Assertions.assertTrue(unixTime > 0L);
    }

    @Test
    public void testExistTableAndInitTableWorkers() throws Exception {
        Assertions.assertFalse(dao.existTable());
        Assertions.assertTrue(dao.initTableWorkers(BaseTest.beginId, BaseTest.endId));
        Assertions.assertTrue(dao.existTable());

        RaindropWorkerPO po = dao.getWorkerById(BaseTest.beginId);
        Assertions.assertNotNull(po);
        Assertions.assertEquals(BaseTest.beginId, po.getId());
        Assertions.assertEquals("", po.getCode());
        Assertions.assertEquals(2, po.getTimeUnit());
    }

    @Test
    public void testInitTableInfoIdempotent() throws Exception {
        dao.initTableInfo(1L, 10L);
        dao.initTableInfo(1L, 10L);
        Assertions.assertTrue(dao.existTable());
    }
}
