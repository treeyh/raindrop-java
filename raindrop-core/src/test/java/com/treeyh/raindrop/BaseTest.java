package com.treeyh.raindrop;

import com.treeyh.raindrop.config.RaindropConfig;
import com.treeyh.raindrop.config.RaindropDbConfig;
import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.model.ETimeUnit;
import com.treeyh.raindrop.utils.DateUtils;
import com.treeyh.raindrop.utils.StrUtils;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * 集成测试公共配置加载（优先级：环境变量 > test_config.local.properties > 默认空配置）
 **/
@Slf4j
public class BaseTest {

    private static HikariDataSource ds;

    public static int servicePort = 65510;
    public static long beginId = 10L;
    public static long endId = 15L;
    public static Date startTimeStamp = DateUtils.str2Date("2023-01-01 00:00:00");

    private static Properties loadLocalProperties() {
        Properties props = new Properties();
        String path = System.getenv("RAINDROP_TEST_CONFIG");
        if (StrUtils.isEmpty(path)) {
            path = "test_config.local.properties";
        }
        File file = new File(path);
        if (!file.exists()) {
            return props;
        }
        try (InputStream in = new FileInputStream(file)) {
            props.load(in);
        } catch (IOException e) {
            log.warn("Failed to load test config {}: {}", path, e.getMessage());
        }
        return props;
    }

    private static String resolve(String envKey, Properties props, String propKey, String defaultVal) {
        String env = System.getenv(envKey);
        if (StrUtils.isNotEmpty(env)) {
            return env.trim();
        }
        String prop = props.getProperty(propKey);
        if (StrUtils.isNotEmpty(prop)) {
            return prop.trim();
        }
        return defaultVal;
    }

    public static RaindropDbConfig getDefaultRaindropDbConfig() {
        Properties props = loadLocalProperties();
        String dbType = resolve("RAINDROP_TEST_DB_TYPE", props, "dbType", Consts.DB_TYPE_MYSQL);
        String dbUrl = resolve("RAINDROP_TEST_DB_URL", props, "dbUrl", "");
        String dbUser = resolve("RAINDROP_TEST_DB_USER", props, "dbName", "");
        String dbPassword = resolve("RAINDROP_TEST_DB_PASSWORD", props, "dbPassword", "");
        String tableName = resolve("RAINDROP_TEST_TABLE_NAME", props, "tableName", "soc_raindrop_worker_test");

        return RaindropDbConfig.builder()
                .dbType(dbType)
                .dbUrl(dbUrl)
                .dbName(dbUser)
                .dbPassword(dbPassword)
                .tableName(tableName)
                .build();
    }

    public static boolean hasTestDatabaseConfig() {
        return StrUtils.isNotEmpty(getDefaultRaindropDbConfig().getDbUrl());
    }

    public static RaindropConfig getTestMillisecondConfig() {
        return RaindropConfig.builder()
                .dbConfig(getDefaultRaindropDbConfig())
                .idMode(Consts.ID_MODE_SNOWFLAKE)
                .servicePort(servicePort)
                .timeUnit(ETimeUnit.Millisecond)
                .startTimeStamp(startTimeStamp)
                .timeStampLength(44)
                .priorityEqualCodeWorkId(false)
                .workIdLength(4)
                .serviceMinWorkId(beginId)
                .serviceMaxWorkId(endId)
                .timeBackBitValue(0)
                .endBitsLength(1)
                .endBitValue(0)
                .build();
    }

    public static RaindropConfig getTestSecondConfig() {
        return RaindropConfig.builder()
                .dbConfig(getDefaultRaindropDbConfig())
                .idMode(Consts.ID_MODE_SNOWFLAKE)
                .servicePort(servicePort)
                .timeUnit(ETimeUnit.Second)
                .startTimeStamp(startTimeStamp)
                .timeStampLength(31)
                .priorityEqualCodeWorkId(false)
                .workIdLength(4)
                .serviceMinWorkId(beginId)
                .serviceMaxWorkId(endId)
                .timeBackBitValue(0)
                .endBitsLength(1)
                .endBitValue(0)
                .build();
    }

    public static void initTestDataSource() {
        if (ds != null || !hasTestDatabaseConfig()) {
            return;
        }
        RaindropDbConfig dbConfig = getDefaultRaindropDbConfig();
        ds = new HikariDataSource();
        ds.setJdbcUrl(dbConfig.getDbUrl());
        if (StrUtils.isNotEmpty(dbConfig.getDbName())) {
            ds.setUsername(dbConfig.getDbName());
        }
        if (dbConfig.getDbPassword() != null) {
            ds.setPassword(dbConfig.getDbPassword());
        }
        ds.setMaximumPoolSize(2);
        ds.setMinimumIdle(1);
    }

    public static void dropTable() {
        if (ds == null) {
            return;
        }
        RaindropDbConfig dbConfig = getDefaultRaindropDbConfig();
        String table = StrUtils.isNotEmpty(dbConfig.getTableName()) ? dbConfig.getTableName() : Consts.DEFAULT_TABLE_NAME;
        String dropSql = Objects.equals(Consts.DB_TYPE_POSTGRESQL, dbConfig.getDbType().toLowerCase())
                ? "DROP TABLE IF EXISTS \"" + table + "\";"
                : "DROP TABLE IF EXISTS `" + table + "`;";
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(dropSql)) {
            statement.executeUpdate();
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
        }
    }

    public static void benchmarkNewId(int index, int count, boolean logFlag) throws RaindropException {
        Map<Long, Boolean> idMap = new HashMap<>();
        long start = System.currentTimeMillis();
        for (int i = 0; i < count; i++) {
            long id = Raindrop.getInstance().newId();
            if (idMap.put(id, Boolean.TRUE) != null) {
                throw new AssertionError("benchmarkNewId duplicate id generated: " + id);
            }
            if (logFlag && i % 100000 == 0) {
                log.info("benchmarkNewId new id index: {} id: {}", i, id);
            }
        }
        long end = System.currentTimeMillis();
        log.info("index:{}, count:{}, time:{}", index, count, (end - start));
    }
}
