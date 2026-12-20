package com.treeyh.raindrop.dao;

import com.treeyh.raindrop.config.RaindropDbConfig;
import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.consts.ErrorConsts;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.model.RaindropWorkerPO;
import lombok.extern.slf4j.Slf4j;

import java.sql.SQLException;
import java.util.Date;
import java.util.List;

/**
 * @author: Treeyh
 * @version: 1.0
 * @description:
 * @create: 2023-04-06 17:58
 * @email: tree@ejyi.com
 **/
@Slf4j
public abstract class AbstractRaindropWorkerDAO implements AutoCloseable {

    /**
     * 校验服务器与数据库时间差异
     *
     * @throws SQLException      数据库查询异常
     * @throws RaindropException 超过允许时间差
     */
    public void checkDbTimeInterval() throws SQLException, RaindropException {
        long now = System.currentTimeMillis();
        Date dbNow = this.getNowTime();
        if (dbNow == null) {
            throw new RaindropException(ErrorConsts.INIT_DB_ERROR, "Failed to get database current time");
        }

        if (Math.abs(now - dbNow.getTime()) > Consts.DATABASE_TIME_INTERVAL) {
            log.error("Server and database time gap exceeds threshold. now:{}; dbNow:{}", now, dbNow.getTime());
            throw new RaindropException(ErrorConsts.DATABASE_SERVER_TIME_INTERVAL_ERROR,
                    "Server and database time gap exceeds threshold");
        }
    }

    /**
     * 初始化表和 workers（幂等，支持多实例并发冷启动及空表自愈）
     *
     * @param beginId 起始 workerId
     * @param endId   结束 workerId
     * @throws SQLException      数据库异常
     * @throws RaindropException 初始化失败
     */
    public void initTableInfo(Long beginId, Long endId) throws SQLException, RaindropException {
        if (!Boolean.TRUE.equals(this.initTableWorkers(beginId, endId))) {
            throw new RaindropException(ErrorConsts.INIT_TABLE_ERROR, "Init table fail.");
        }
    }

    /**
     * 连接注册
     */
    public abstract void initConn(RaindropDbConfig dbConfig) throws ClassNotFoundException, SQLException, RaindropException;

    /**
     * 获取数据库当前时间
     */
    public abstract Date getNowTime() throws SQLException;

    /**
     * 获取数据库Unix时间戳（秒）
     */
    public abstract Long getUnixTime() throws SQLException;

    /**
     * 判断表是否存在
     */
    public abstract Boolean existTable() throws SQLException;

    /**
     * 初始化表和 workers（幂等）
     */
    public abstract Boolean initTableWorkers(Long beginId, Long endId) throws SQLException;

    /**
     * 找到该节点之前的worker
     */
    public abstract RaindropWorkerPO getBeforeWorker(String code) throws SQLException;

    /**
     * 查询空闲的workers
     */
    public abstract List<RaindropWorkerPO> queryFreeWorkers(Date heartbeatTime) throws SQLException;

    /**
     * 激活启用worker
     */
    public abstract RaindropWorkerPO activateWorker(Long id, String code, int timeUnit, Long version) throws SQLException;

    /**
     * 心跳续约
     */
    public abstract RaindropWorkerPO heartbeatWorker(RaindropWorkerPO raindropWorkerPO) throws SQLException, RaindropException;

    /**
     * 优雅释放 worker（将 heartbeat_time 回退 50s 并更新 update_time = NOW()）
     */
    public abstract void releaseWorker(RaindropWorkerPO raindropWorkerPO) throws SQLException;

    /**
     * 根据id获取worker
     */
    public abstract RaindropWorkerPO getWorkerById(Long id) throws SQLException;

    @Override
    public void close() {
        // 子类按需释放连接池
    }
}
