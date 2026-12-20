package com.treeyh.raindrop.config;

import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.consts.ErrorConsts;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.model.ETimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Date;

/**
 * RaindropConfig / RaindropDbConfig 离线单元测试
 */
public class RaindropConfigTest {

    private RaindropConfig buildValidConfig() {
        return RaindropConfig.builder()
                .idMode(Consts.ID_MODE_SNOWFLAKE)
                .dbConfig(RaindropDbConfig.builder()
                        .dbType(Consts.DB_TYPE_MYSQL)
                        .dbUrl("jdbc:mysql://localhost:3306/raindrop_test")
                        .dbName("root")
                        .dbPassword("secret123")
                        .tableName("soc_raindrop_worker")
                        .build())
                .servicePort(8080)
                .timeUnit(ETimeUnit.Second)
                .startTimeStamp(new Date(System.currentTimeMillis() - 60_000L))
                .timeStampLength(31)
                .workIdLength(4)
                .serviceMinWorkId(0)
                .serviceMaxWorkId(15)
                .timeBackBitValue(0)
                .endBitsLength(1)
                .endBitValue(0)
                .build();
    }

    @Test
    public void testValidConfigPassesAndNormalizesDefaults() throws RaindropException {
        RaindropConfig config = buildValidConfig();
        config.setIdMode("  ");
        config.getDbConfig().setDbType("  PostgreSQL ");
        config.checkConfig();

        Assertions.assertEquals(Consts.ID_MODE_SNOWFLAKE, config.getIdMode());
        Assertions.assertEquals(Consts.DB_TYPE_POSTGRESQL, config.getDbConfig().getDbType());
    }

    @Test
    public void testNullAndUnsupportedIdMode() throws RaindropException {
        RaindropConfig config = buildValidConfig();
        config.setIdMode(null);
        config.checkConfig();
        Assertions.assertEquals(Consts.ID_MODE_SNOWFLAKE, config.getIdMode());

        RaindropConfig unsupported = buildValidConfig();
        unsupported.setIdMode(Consts.ID_MODE_NUMBER_SECTION);
        RaindropException ex = Assertions.assertThrows(RaindropException.class, unsupported::checkConfig);
        Assertions.assertEquals(ErrorConsts.CHECK_CONFIG_ERROR, ex.getCode());
    }

    @Test
    public void testNullDbConfigAndEmptyDbUrlAndUnsupportedDbType() {
        RaindropConfig noDb = buildValidConfig();
        noDb.setDbConfig(null);
        Assertions.assertThrows(RaindropException.class, noDb::checkConfig);

        RaindropConfig emptyUrl = buildValidConfig();
        emptyUrl.getDbConfig().setDbUrl("   ");
        Assertions.assertThrows(RaindropException.class, emptyUrl::checkConfig);

        RaindropConfig badType = buildValidConfig();
        badType.getDbConfig().setDbType("oracle");
        Assertions.assertThrows(RaindropException.class, badType::checkConfig);
    }

    @Test
    public void testTableNameValidationPreventsSqlInjection() {
        String[] invalidNames = new String[]{
                "soc_worker; DROP TABLE users",
                "soc_worker`--",
                "123_starts_with_digit",
                "a_table_name_that_is_way_too_long_exceeding_fifty_one_chars"
        };
        for (String name : invalidNames) {
            RaindropConfig config = buildValidConfig();
            config.getDbConfig().setTableName(name);
            Assertions.assertThrows(RaindropException.class, config::checkConfig, "should reject tableName: " + name);
        }
    }

    @Test
    public void testNegativeEndBitValueRejected() {
        RaindropConfig config = buildValidConfig();
        config.setEndBitsLength(2);
        config.setEndBitValue(-1);
        RaindropException ex = Assertions.assertThrows(RaindropException.class, config::checkConfig);
        Assertions.assertEquals(ErrorConsts.CHECK_CONFIG_ERROR, ex.getCode());

        RaindropConfig overflow = buildValidConfig();
        overflow.setEndBitsLength(2);
        overflow.setEndBitValue(4);
        Assertions.assertThrows(RaindropException.class, overflow::checkConfig);
    }

    @Test
    public void testNullTimeUnitAndStartTimeStampAndTimestampOverflow() {
        RaindropConfig nullUnit = buildValidConfig();
        nullUnit.setTimeUnit(null);
        Assertions.assertThrows(RaindropException.class, nullUnit::checkConfig);

        RaindropConfig nullStart = buildValidConfig();
        nullStart.setStartTimeStamp(null);
        Assertions.assertThrows(RaindropException.class, nullStart::checkConfig);

        RaindropConfig futureStart = buildValidConfig();
        futureStart.setStartTimeStamp(new Date(System.currentTimeMillis() + 60_000L));
        Assertions.assertThrows(RaindropException.class, futureStart::checkConfig);

        RaindropConfig negRetry = buildValidConfig();
        negRetry.setWorkerActivateTimeoutMs(-1);
        Assertions.assertThrows(RaindropException.class, negRetry::checkConfig);
    }

    @Test
    public void testDbConfigToStringExcludesPasswordAndMasksUrl() {
        RaindropDbConfig dbConfig = RaindropDbConfig.builder()
                .dbType(Consts.DB_TYPE_POSTGRESQL)
                .dbUrl("jdbc:postgresql://user:superSecret@127.0.0.1:5432/raindrop?password=p2&sslmode=disable")
                .dbName("user")
                .dbPassword("topSecretPwd")
                .tableName("soc_raindrop_worker")
                .build();

        String str = dbConfig.toString();
        Assertions.assertFalse(str.contains("topSecretPwd"), "toString must not expose dbPassword");

        String masked = RaindropDbConfig.maskDbUrl(dbConfig.getDbUrl());
        Assertions.assertFalse(masked.contains("superSecret"), "maskDbUrl must mask userinfo password");
        Assertions.assertFalse(masked.contains("password=p2"), "maskDbUrl must mask query password");
        Assertions.assertTrue(masked.contains("******"));
    }
}
