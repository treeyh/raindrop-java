package com.treeyh.raindrop;

import com.treeyh.raindrop.config.RaindropConfig;
import com.treeyh.raindrop.config.RaindropDbConfig;
import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.consts.ErrorConsts;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.worker.RaindropSnowflakeWorker;
import lombok.extern.slf4j.Slf4j;

import java.sql.SQLException;
import java.util.Objects;

/**
 * @author: Treeyh
 * @version: 1.0
 * @description: 雨滴分布式 ID 生成器门面（对齐 Go 版 raindrop.go）
 * @create: 2023-04-06 17:58
 * @email: tree@ejyi.com
 **/
@Slf4j
public final class Raindrop implements AutoCloseable {

    private volatile String idMode;

    private Raindrop() {
    }

    private static class Instance {
        private static final Raindrop INSTANCE = new Raindrop();
    }

    /**
     * 单例
     */
    public static Raindrop getInstance() {
        return Instance.INSTANCE;
    }

    /**
     * 初始化发号器（保留原方法名兼容历史调用方；不再调用 System.exit，改为抛出 RaindropException）
     */
    public void Init(RaindropConfig config) throws RaindropException {
        init(config);
    }

    /**
     * 初始化发号器
     */
    public void init(RaindropConfig config) throws RaindropException {
        if (config == null) {
            throw new RaindropException(ErrorConsts.CHECK_CONFIG_ERROR, "config must not be null");
        }
        try {
            config.checkConfig();
            String maskedUrl = config.getDbConfig() != null
                    ? RaindropDbConfig.maskDbUrl(config.getDbConfig().getDbUrl())
                    : "";
            log.info("raindrop init. idMode:{}, dbType:{}, dbUrl:{}, tableName:{}, timeUnit:{}, workIdLength:{}, range:[{},{}]",
                    config.getIdMode(),
                    config.getDbConfig().getDbType(),
                    maskedUrl,
                    config.getDbConfig().getTableName(),
                    config.getTimeUnit(),
                    config.getWorkIdLength(),
                    config.getServiceMinWorkId(),
                    config.getServiceMaxWorkId());

            idMode = config.getIdMode().toLowerCase();
            if (Objects.equals(idMode, Consts.ID_MODE_SNOWFLAKE)) {
                RaindropSnowflakeWorker.getInstance().init(config);
            } else {
                throw new RaindropException(ErrorConsts.CHECK_CONFIG_ERROR,
                        "unsupported idMode: " + config.getIdMode());
            }
        } catch (RaindropException e) {
            log.error("raindrop init failed: {}", e.getMessage(), e);
            throw e;
        } catch (SQLException | ClassNotFoundException e) {
            log.error("raindrop init db failed: {}", e.getMessage(), e);
            throw new RaindropException(ErrorConsts.INIT_DB_ERROR, "Init database failed: " + e.getMessage());
        }
    }

    /**
     * 获取当前节点 workerId
     */
    public long getWorkerId() {
        return RaindropSnowflakeWorker.getInstance().getWorkerId();
    }

    /**
     * 获取新id
     *
     * @throws RaindropException 租约失效、时间戳越界或粗粒度序列耗尽时抛出
     */
    public long newId() throws RaindropException {
        return RaindropSnowflakeWorker.getInstance().newId();
    }

    /**
     * 根据编号获取新id
     *
     * @throws RaindropException 编号非法、租约失效、时间戳越界或粗粒度序列耗尽时抛出
     */
    public long newIdByCode(String code) throws RaindropException {
        return RaindropSnowflakeWorker.getInstance().newIdByCode(code);
    }

    /**
     * 优雅关闭雨滴发号器：停止发号与心跳、主动释放 worker 槽位并关闭数据库连接池
     */
    @Override
    public void close() {
        RaindropSnowflakeWorker.getInstance().close();
    }

    /**
     * 优雅关闭雨滴发号器（自定义跨时间片释放等待超时时长，毫秒）
     */
    public void close(long waitTimeoutMs) {
        RaindropSnowflakeWorker.getInstance().close(waitTimeoutMs);
    }
}
