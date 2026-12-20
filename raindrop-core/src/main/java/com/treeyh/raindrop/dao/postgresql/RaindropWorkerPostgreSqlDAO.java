package com.treeyh.raindrop.dao.postgresql;

import com.treeyh.raindrop.config.RaindropDbConfig;
import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.consts.ErrorConsts;
import com.treeyh.raindrop.dao.AbstractRaindropWorkerDAO;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.model.RaindropWorkerPO;
import com.treeyh.raindrop.utils.StrUtils;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * PostgreSQL Worker DAO（对齐 Go 版 db/postgresql_db.go）
 **/
@Slf4j
public class RaindropWorkerPostgreSqlDAO extends AbstractRaindropWorkerDAO {

    private HikariDataSource ds;

    private String tableName = Consts.DEFAULT_TABLE_NAME;

    private static final String COLUMN_NAME = "value";
    private static final String SQL_GET_NOW = "SELECT NOW() AS " + COLUMN_NAME + ";";
    private static final String SQL_GET_UNIX_NOW = "SELECT EXTRACT(EPOCH FROM NOW())::bigint AS " + COLUMN_NAME + ";";
    private static final String SQL_EXIST_TABLE = "SELECT count(*) AS " + COLUMN_NAME
            + " FROM \"pg_tables\" WHERE \"schemaname\" = current_schema() AND \"tablename\" = ?";

    private String sqlPreSelectRow;
    private String sqlCreateTable;
    private String sqlCreateHbIndex;
    private String sqlCreateCodeIndex;

    @Override
    public void initConn(RaindropDbConfig dbConfig) throws ClassNotFoundException, SQLException, RaindropException {
        if (dbConfig == null) {
            throw new RaindropException(ErrorConsts.INIT_DB_ERROR, "dbConfig must not be null");
        }
        RaindropDbConfig.validateTableName(dbConfig.getTableName());

        if (StrUtils.isNotEmpty(dbConfig.getJdbcDriver())) {
            Class.forName(dbConfig.getJdbcDriver());
        }

        if (StrUtils.isNotEmpty(dbConfig.getTableName())) {
            this.tableName = dbConfig.getTableName().trim();
        } else {
            this.tableName = Consts.DEFAULT_TABLE_NAME;
        }

        this.sqlPreSelectRow = "SELECT \"id\", \"code\", \"time_unit\", \"heartbeat_time\", \"create_time\", "
                + "\"update_time\", \"version\", \"del_flag\" FROM \"" + this.tableName + "\" WHERE \"del_flag\" = 2 ";
        this.sqlCreateTable = "CREATE TABLE IF NOT EXISTS \"" + this.tableName + "\" (\n"
                + "\t\"id\" bigint NOT NULL,\n"
                + "\t\"code\" varchar(128) NOT NULL DEFAULT '',\n"
                + "\t\"time_unit\" smallint NOT NULL DEFAULT 2,\n"
                + "\t\"heartbeat_time\" TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,\n"
                + "\t\"create_time\" TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,\n"
                + "\t\"update_time\" TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,\n"
                + "\t\"version\" bigint NOT NULL DEFAULT 1,\n"
                + "\t\"del_flag\" smallint NOT NULL DEFAULT 2,\n"
                + "\tCONSTRAINT \"PK_" + this.tableName + "\" PRIMARY KEY (\"id\")\n"
                + ");";
        this.sqlCreateHbIndex = "CREATE INDEX IF NOT EXISTS \"idx_" + this.tableName + "_hb_time\" ON \""
                + this.tableName + "\" (\"heartbeat_time\");";
        this.sqlCreateCodeIndex = "CREATE INDEX IF NOT EXISTS \"idx_" + this.tableName + "_code\" ON \""
                + this.tableName + "\" (\"code\");";

        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(dbConfig.getDbUrl());
        if (StrUtils.isNotEmpty(dbConfig.getDbName())) {
            dataSource.setUsername(dbConfig.getDbName());
        }
        if (dbConfig.getDbPassword() != null) {
            dataSource.setPassword(dbConfig.getDbPassword());
        }
        dataSource.setMaximumPoolSize(Consts.DB_MAX_OPEN_CONNS);
        dataSource.setMinimumIdle(Consts.DB_MAX_IDLE_CONNS);
        dataSource.setPoolName("raindrop-postgresql-pool");

        this.ds = dataSource;
    }

    @Override
    public Date getNowTime() throws SQLException {
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(SQL_GET_NOW);
             ResultSet rs = statement.executeQuery()) {
            if (rs.next()) {
                Timestamp ts = rs.getTimestamp(COLUMN_NAME);
                return ts == null ? null : new Date(ts.getTime());
            }
            return null;
        }
    }

    @Override
    public Long getUnixTime() throws SQLException {
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(SQL_GET_UNIX_NOW);
             ResultSet rs = statement.executeQuery()) {
            if (rs.next()) {
                return rs.getLong(COLUMN_NAME);
            }
            return 0L;
        }
    }

    @Override
    public Boolean existTable() throws SQLException {
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(SQL_EXIST_TABLE)) {
            statement.setString(1, tableName);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(COLUMN_NAME) == 1;
                }
            }
        }
        return false;
    }

    private long countWorkersInRange(long beginId, long endId) throws SQLException {
        String sql = "SELECT count(*) FROM \"" + tableName + "\" WHERE \"del_flag\" = 2 AND \"id\" >= ? AND \"id\" <= ?";
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setLong(1, beginId);
            statement.setLong(2, endId);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        }
        return 0L;
    }

    private boolean isConcurrentCreateTableError(SQLException e) {
        String state = e.getSQLState();
        // 42P07: duplicate_table; 23505: unique_violation（并发 CREATE TABLE IF NOT EXISTS 偶发 pg_type 唯一冲突）
        return "42P07".equals(state) || "23505".equals(state);
    }

    @Override
    public Boolean initTableWorkers(Long beginId, Long endId) throws SQLException {
        if (beginId == null || endId == null || beginId > endId) {
            log.error("endId must be greater than or equal to beginId");
            return false;
        }

        if (Boolean.TRUE.equals(existTable())) {
            if (countWorkersInRange(beginId, endId) > 0) {
                return true;
            }
        } else {
            try (Connection conn = ds.getConnection();
                 Statement statement = conn.createStatement()) {
                statement.execute(sqlCreateTable);
                statement.execute(sqlCreateHbIndex);
                statement.execute(sqlCreateCodeIndex);
            } catch (SQLException e) {
                if (!isConcurrentCreateTableError(e) || !Boolean.TRUE.equals(existTable())) {
                    throw e;
                }
            }
        }

        List<String> ls = new ArrayList<>();
        for (long i = beginId; i <= endId; i++) {
            ls.add("(" + i + ", '2023-01-01 00:00:00')");
        }
        String sql = "INSERT INTO \"" + tableName + "\"(\"id\", \"heartbeat_time\") VALUES "
                + String.join(",", ls) + " ON CONFLICT (\"id\") DO NOTHING;";
        try (Connection conn = ds.getConnection();
             Statement statement = conn.createStatement()) {
            statement.executeUpdate(sql);
            return true;
        }
    }

    @Override
    public RaindropWorkerPO getBeforeWorker(String code) throws SQLException {
        String sql = sqlPreSelectRow + " AND \"code\" = ? ORDER BY \"id\" ASC LIMIT 1 ";
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, code);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return buildRaindropWorker(rs);
                }
            }
        }
        return null;
    }

    private RaindropWorkerPO buildRaindropWorker(ResultSet rs) throws SQLException {
        RaindropWorkerPO po = new RaindropWorkerPO();
        po.setId(rs.getLong("id"));
        po.setCode(rs.getString("code"));
        po.setTimeUnit(rs.getInt("time_unit"));
        Timestamp hb = rs.getTimestamp("heartbeat_time");
        Timestamp ct = rs.getTimestamp("create_time");
        Timestamp ut = rs.getTimestamp("update_time");
        po.setHeartbeatTime(hb == null ? null : new Date(hb.getTime()));
        po.setCreateTime(ct == null ? null : new Date(ct.getTime()));
        po.setUpdateTime(ut == null ? null : new Date(ut.getTime()));
        po.setVersion(rs.getLong("version"));
        po.setDelFlag(rs.getInt("del_flag"));
        return po;
    }

    @Override
    public List<RaindropWorkerPO> queryFreeWorkers(Date heartbeatTime) throws SQLException {
        String sql = sqlPreSelectRow + " AND \"heartbeat_time\" < ? ORDER BY \"heartbeat_time\" ASC ";
        List<RaindropWorkerPO> pos = new ArrayList<>();
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setTimestamp(1, new Timestamp(heartbeatTime.getTime()));
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    pos.add(buildRaindropWorker(rs));
                }
            }
        }
        return pos;
    }

    @Override
    public RaindropWorkerPO activateWorker(Long id, String code, int timeUnit, Long version) throws SQLException {
        String sql = "UPDATE \"" + tableName + "\" SET \"code\" = ?, \"time_unit\" = ?, \"version\" = \"version\" + 1, "
                + "\"heartbeat_time\" = NOW(), \"update_time\" = NOW() WHERE \"id\" = ? AND \"version\" = ? AND \"del_flag\" = 2 ";
        Date now = new Date();
        int count;
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, code);
            statement.setInt(2, timeUnit);
            statement.setLong(3, id);
            statement.setLong(4, version);
            count = statement.executeUpdate();
        }
        if (count != 1) {
            return null;
        }
        try {
            RaindropWorkerPO po = getWorkerById(id);
            if (po != null) {
                return po;
            }
        } catch (SQLException e) {
            log.error("activate worker readback fail: {}", e.getMessage(), e);
        }
        RaindropWorkerPO fallback = new RaindropWorkerPO();
        fallback.setId(id);
        fallback.setCode(code);
        fallback.setTimeUnit(timeUnit);
        fallback.setHeartbeatTime(now);
        fallback.setCreateTime(now);
        fallback.setUpdateTime(now);
        fallback.setVersion(version + 1);
        fallback.setDelFlag(2);
        return fallback;
    }

    @Override
    public RaindropWorkerPO heartbeatWorker(RaindropWorkerPO raindropWorkerPO) throws SQLException, RaindropException {
        if (raindropWorkerPO == null) {
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }
        String sql = "UPDATE \"" + tableName + "\" SET \"version\" = \"version\" + 1, \"heartbeat_time\" = NOW(), "
                + "\"update_time\" = NOW() WHERE \"id\" = ? AND \"version\" = ? AND \"del_flag\" = 2 ";
        Date now = new Date();
        int count;
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setLong(1, raindropWorkerPO.getId());
            statement.setLong(2, raindropWorkerPO.getVersion());
            count = statement.executeUpdate();
        }
        if (count != 1) {
            log.error("heartbeat worker fail!!! id:{} result: {}", raindropWorkerPO.getId(), count);
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }
        try {
            RaindropWorkerPO po = getWorkerById(raindropWorkerPO.getId());
            if (po != null) {
                return po;
            }
        } catch (SQLException e) {
            log.error("heartbeat worker readback fail: {}", e.getMessage(), e);
        }
        RaindropWorkerPO updated = new RaindropWorkerPO();
        updated.setId(raindropWorkerPO.getId());
        updated.setCode(raindropWorkerPO.getCode());
        updated.setTimeUnit(raindropWorkerPO.getTimeUnit());
        updated.setCreateTime(raindropWorkerPO.getCreateTime());
        updated.setDelFlag(raindropWorkerPO.getDelFlag());
        updated.setVersion(raindropWorkerPO.getVersion() + 1);
        updated.setHeartbeatTime(now);
        updated.setUpdateTime(now);
        return updated;
    }

    @Override
    public void releaseWorker(RaindropWorkerPO raindropWorkerPO) throws SQLException {
        if (raindropWorkerPO == null) {
            return;
        }
        String sql = "UPDATE \"" + tableName + "\" SET \"version\" = \"version\" + 1, "
                + "\"heartbeat_time\" = NOW() - INTERVAL '50 seconds', \"update_time\" = NOW() "
                + "WHERE \"id\" = ? AND \"version\" = ? AND \"del_flag\" = 2 ";
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setLong(1, raindropWorkerPO.getId());
            statement.setLong(2, raindropWorkerPO.getVersion());
            statement.executeUpdate();
        }
    }

    @Override
    public RaindropWorkerPO getWorkerById(Long id) throws SQLException {
        String sql = sqlPreSelectRow + " AND \"id\" = ? ";
        try (Connection conn = ds.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setLong(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return buildRaindropWorker(rs);
                }
            }
        }
        return null;
    }

    @Override
    public void close() {
        if (this.ds != null && !this.ds.isClosed()) {
            this.ds.close();
        }
    }
}
