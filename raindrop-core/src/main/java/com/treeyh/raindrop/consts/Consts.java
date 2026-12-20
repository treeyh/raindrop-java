package com.treeyh.raindrop.consts;

/**
 * @author: Treeyh
 * @version: 1.0
 * @description:
 * @create: 2023-04-06 17:58
 * @email: tree@ejyi.com
 **/
public class Consts {

    /**
     * 数据库类型mysql
     */
    public final static String DB_TYPE_MYSQL = "mysql";
    /**
     * 数据库类型 postgresql
     */
    public final static String DB_TYPE_POSTGRESQL = "postgresql";

    /**
     * 默认工作节点表名
     */
    public final static String DEFAULT_TABLE_NAME = "soc_raindrop_worker";

    /**
     * 数据库最大连接数（对齐 Go 版 DbMaxOpenConns）
     */
    public final static int DB_MAX_OPEN_CONNS = 3;

    /**
     * 数据库最小空闲连接数（对齐 Go 版 DbMaxIdleConns）
     */
    public final static int DB_MAX_IDLE_CONNS = 2;

    /**
     * 项目名
     */
    public final static String PROJECT_NAME = "raindrop";

    /**
     * Id模式，雪花
     */
    public final static String ID_MODE_SNOWFLAKE = "snowflake";

    /**
     * Id模式，号段
     */
    public final static String ID_MODE_NUMBER_SECTION = "numbersection";

    /**
     * id长度
     */
    public final static Integer ID_BIT_LENGTH = 63;

    /**
     * 时间回溯长度
     */
    public final static Integer ID_TIME_BACK_BIT_LENGTH = 1;

    /**
     * 服务器与DB时间允许间隔，毫秒
     */
    public final static Long DATABASE_TIME_INTERVAL = 30L * 1000L;

    /**
     * 数据库心跳时间间隔，毫秒
     */
    public final static Long HEARTBEAT_TIME_INTERVAL = 30L * 1000L;

    /**
     * 节点租约安全有效期（空闲回收阈值 4 个心跳周期扣除 1 个安全缓冲周期 = 90s）
     */
    public final static Long WORKER_LEASE_DURATION = 3L * HEARTBEAT_TIME_INTERVAL;

    /**
     * 判定优雅释放记录（update_time - heartbeat_time = 50s）的最小差值，毫秒
     */
    public final static Long GRACEFUL_RELEASE_MIN_GAP = 45L * 1000L;

    /**
     * 启动无空闲 worker 时的默认重试轮询间隔，毫秒
     */
    public final static Long DEFAULT_WORKER_ACTIVATE_RETRY_INTERVAL = 2L * 1000L;
}
