package com.treeyh.raindrop.worker;

import com.treeyh.raindrop.config.RaindropConfig;
import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.consts.ErrorConsts;
import com.treeyh.raindrop.dao.AbstractRaindropWorkerDAO;
import com.treeyh.raindrop.dao.mysql.RaindropWorkerMySqlDAO;
import com.treeyh.raindrop.dao.postgresql.RaindropWorkerPostgreSqlDAO;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.model.ETimeUnit;
import com.treeyh.raindrop.model.RaindropWorkerPO;
import com.treeyh.raindrop.utils.DateUtils;
import com.treeyh.raindrop.utils.NetworkUtils;
import lombok.extern.slf4j.Slf4j;

import java.sql.SQLException;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongSupplier;

/**
 * @author: Treeyh
 * @version: 1.0
 * @description: 类雪花算法发号器（对齐 Go 版 worker/worker.go 与 worker/ticket.go）
 * @create: 2023-04-06 17:58
 * @email: tree@ejyi.com
 **/
@Slf4j
public class RaindropSnowflakeWorker implements AutoCloseable {

    /**
     * 优雅关闭等待跨过当前时间片的默认最大超时时长（毫秒），避免时钟停滞时阻塞停机钩子
     */
    private static final long DEFAULT_CLOSE_RELEASE_WAIT_TIMEOUT_MS = 5_000L;

    private static final class CodeState {
        final Lock lock = new ReentrantLock();
        long lastTimeSeq;
        long timeBackValue;
        long seq;

        CodeState(long initTimeBackValue) {
            this.timeBackValue = initTimeBackValue;
        }
    }

    private static final class ActivationResult {
        final RaindropWorkerPO worker;
        final long activateStartNanos;

        ActivationResult(RaindropWorkerPO worker, long activateStartNanos) {
            this.worker = worker;
            this.activateStartNanos = activateStartNanos;
        }
    }

    /**
     * 串行化 init / close / stopHeartbeat 生命周期操作
     */
    private final Object lifecycleLock = new Object();

    /**
     * 记录 close 代际，中止与 close 并发的在途 init 安装
     */
    private final AtomicLong closeGen = new AtomicLong(0L);

    /**
     * 读写锁保护发号与配置切换：newId/newIdByCode 持读锁，init/close 持写锁排空在途发号
     */
    private final ReentrantReadWriteLock stateLock = new ReentrantReadWriteLock();

    /**
     * 后台心跳线程池管理锁
     */
    private final Object bgTasksLock = new Object();
    private ScheduledExecutorService heartbeatScheduler;

    private final AtomicReference<RaindropWorkerPO> currentWorker = new AtomicReference<>();
    private final AtomicBoolean workerLeaseValid = new AtomicBoolean(false);
    /**
     * 租约单调时钟截止时间（nanoTime）；hasLeaseDeadline 为 false 表示不限期（skipHeartbeat 测试模式）
     */
    private volatile boolean hasLeaseDeadline = false;
    private volatile long workerLeaseDeadlineNanos = 0L;
    private volatile long leaseDurationNanos = TimeUnit.MILLISECONDS.toNanos(Consts.WORKER_LEASE_DURATION);

    private volatile LongSupplier nowMillisSupplier = System::currentTimeMillis;

    private volatile String workerCode;
    private volatile long workerId;
    private volatile ETimeUnit timeUnit = ETimeUnit.Second;
    private volatile long endBitsValue;

    private volatile int timeStampShift;
    private volatile int workerIdShift;
    private volatile int timeBackShift;
    private volatile int seqShift;

    private volatile long maxIdSeq;
    private volatile long maxTimeStamp;
    private volatile long startTime;

    private final AtomicLong nowTimeSeq = new AtomicLong(0L);
    private final AtomicLong newIdLastTimeSeq = new AtomicLong(0L);
    private final AtomicLong timeBackBitInitValue = new AtomicLong(0L);
    private final AtomicLong timeBackBitValue = new AtomicLong(0L);
    private final AtomicBoolean timeBackFlipped = new AtomicBoolean(false);
    private final AtomicLong maxIssuedTimeSeq = new AtomicLong(0L);
    private final AtomicLong newIdSeq = new AtomicLong(0L);
    private final Lock newIdLock = new ReentrantLock();

    private final ConcurrentHashMap<String, CodeState> codeStates = new ConcurrentHashMap<>();

    private volatile AbstractRaindropWorkerDAO raindropWorkerDAO;

    private RaindropSnowflakeWorker() {
    }

    private static class Instance {
        private static final RaindropSnowflakeWorker INSTANCE = new RaindropSnowflakeWorker();
    }

    /**
     * 单例
     */
    public static RaindropSnowflakeWorker getInstance() {
        return RaindropSnowflakeWorker.Instance.INSTANCE;
    }

    /**
     * 初始化发号器（建立数据库连接池、校验时间差、建表初始化、抢占 worker 槽位并启动心跳）
     */
    public void init(RaindropConfig config) throws SQLException, RaindropException, ClassNotFoundException {
        if (config == null) {
            throw new RaindropException(ErrorConsts.CHECK_CONFIG_ERROR, "config must not be null");
        }
        config.checkConfig();

        AbstractRaindropWorkerDAO newDao = createAndInitDao(config);
        try {
            initWithDaoInternal(config, newDao, false, true);
        } catch (SQLException | RaindropException | RuntimeException e) {
            newDao.close();
            throw e;
        }
    }

    /**
     * 测试专用入口：注入自定义 DAO 与 skipHeartbeat 选项
     */
    void initWithDao(RaindropConfig config, AbstractRaindropWorkerDAO dao, boolean skipHeartbeat)
            throws SQLException, RaindropException {
        if (config == null) {
            throw new RaindropException(ErrorConsts.CHECK_CONFIG_ERROR, "config must not be null");
        }
        config.checkConfig();
        initWithDaoInternal(config, dao, skipHeartbeat, false);
    }

    private AbstractRaindropWorkerDAO createAndInitDao(RaindropConfig config)
            throws SQLException, ClassNotFoundException, RaindropException {
        String dbType = config.getDbConfig().getDbType();
        AbstractRaindropWorkerDAO dao;
        if (Objects.equals(dbType, Consts.DB_TYPE_POSTGRESQL)) {
            dao = new RaindropWorkerPostgreSqlDAO();
        } else if (Objects.equals(dbType, Consts.DB_TYPE_MYSQL)) {
            dao = new RaindropWorkerMySqlDAO();
        } else {
            throw new RaindropException(ErrorConsts.INIT_DB_ERROR, "unsupported dbType: " + dbType);
        }
        try {
            dao.initConn(config.getDbConfig());
            return dao;
        } catch (SQLException | ClassNotFoundException | RaindropException | RuntimeException e) {
            dao.close();
            throw e;
        }
    }

    private void initWithDaoInternal(RaindropConfig config, AbstractRaindropWorkerDAO dao,
                                     boolean skipHeartbeat, boolean closePreviousDao)
            throws SQLException, RaindropException {
        long startCloseGen = closeGen.get();

        dao.checkDbTimeInterval();
        dao.initTableInfo(config.getServiceMinWorkId(), config.getServiceMaxWorkId());

        ActivationResult activation = activateWorker(config, dao);
        if (activation == null || activation.worker == null) {
            throw new RaindropException(ErrorConsts.ACTIVE_WORKER_ERROR, ErrorConsts.WORKERS_NOT_AVAILABLE_ERROR);
        }

        long leaseDeadlineNanos = activation.activateStartNanos + leaseDurationNanos;
        if (!skipHeartbeat && (leaseDeadlineNanos - System.nanoTime()) <= 0L) {
            log.error("{}. activate worker exceeded lease duration", ErrorConsts.WORKER_LEASE_LOST_ERROR);
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }

        AbstractRaindropWorkerDAO oldDao = null;
        synchronized (lifecycleLock) {
            if (closeGen.get() != startCloseGen) {
                log.warn("worker init aborted because close() was called during activation");
                throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
            }

            workerLeaseValid.set(false);
            clearLeaseDeadline();
            stopBackgroundTasks();

            if (!skipHeartbeat && (leaseDeadlineNanos - System.nanoTime()) <= 0L) {
                log.error("{}. activate worker lease expired while stopping previous heartbeat",
                        ErrorConsts.WORKER_LEASE_LOST_ERROR);
                throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
            }

            stateLock.writeLock().lock();
            try {
                if (closePreviousDao && this.raindropWorkerDAO != null && this.raindropWorkerDAO != dao) {
                    oldDao = this.raindropWorkerDAO;
                }
                this.raindropWorkerDAO = dao;
                this.currentWorker.set(activation.worker);
                this.workerCode = activation.worker.getCode();

                initParams(config, activation.worker);
                currentTimeSeq();

                if (skipHeartbeat) {
                    clearLeaseDeadline();
                    workerLeaseValid.set(true);
                } else {
                    setLeaseDeadlineNanos(leaseDeadlineNanos);
                    workerLeaseValid.set(true);
                }
            } finally {
                stateLock.writeLock().unlock();
            }

            if (!skipHeartbeat) {
                startHeartbeat();
            }
        }

        if (oldDao != null) {
            oldDao.close();
        }
    }

    /**
     * 优雅关闭：停止发号与心跳，等待在途发号排空，在毫秒/秒粒度且未发生时钟回拨时跨过最大已发号时间片后主动释放 DB 槽位并关闭连接池
     */
    @Override
    public void close() {
        close(DEFAULT_CLOSE_RELEASE_WAIT_TIMEOUT_MS);
    }

    /**
     * 优雅关闭（支持自定义跨时间片等待超时时间；<= 0 表示不等待直接关闭连接池，交由自然租约过期回收）
     */
    public void close(long waitTimeoutMs) {
        RaindropWorkerPO workerToRelease;
        ETimeUnit unit;
        boolean flipped;
        AbstractRaindropWorkerDAO daoToClose;

        synchronized (lifecycleLock) {
            closeGen.incrementAndGet();
            boolean wasLeaseValid = workerLeaseValid.getAndSet(false) && !isLeaseExpired();
            clearLeaseDeadline();
            stopBackgroundTasks();

            stateLock.writeLock().lock();
            try {
                workerToRelease = currentWorker.getAndSet(null);
                unit = this.timeUnit;
                flipped = this.timeBackFlipped.get();
                daoToClose = this.raindropWorkerDAO;
                this.raindropWorkerDAO = null;
            } finally {
                stateLock.writeLock().unlock();
            }

            if (wasLeaseValid && workerToRelease != null && daoToClose != null) {
                if (unit == ETimeUnit.Millisecond || unit == ETimeUnit.Second) {
                    if (flipped) {
                        log.warn("skip active releaseWorker because clock backwards occurred during this lease; rely on natural lease expiry");
                    } else if (waitNextTimeSliceForRelease(unit, waitTimeoutMs)) {
                        try {
                            daoToClose.releaseWorker(workerToRelease);
                        } catch (SQLException e) {
                            log.error("releaseWorker failed during close: {}", e.getMessage(), e);
                        }
                    }
                }
            }

            if (daoToClose != null) {
                daoToClose.close();
            }
        }
    }

    private boolean waitNextTimeSliceForRelease(ETimeUnit unit, long waitTimeoutMs) {
        if (waitTimeoutMs <= 0L) {
            return false;
        }
        long targetSeq = currentTimeSeq();
        long maxIssued = maxIssuedTimeSeq.get();
        if (maxIssued > targetSeq) {
            targetSeq = maxIssued;
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitTimeoutMs);
        long sleepMs = (unit == ETimeUnit.Second) ? 10L : 1L;
        while (true) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                log.warn("timed out waiting next time slice for release ({}ms); rely on natural lease expiry", waitTimeoutMs);
                return false;
            }
            long actualSleepMs = Math.min(sleepMs, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            try {
                Thread.sleep(actualSleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("interrupted while waiting next time slice for release");
                return false;
            }
            if (currentTimeSeq() > targetSeq) {
                return true;
            }
        }
    }

    /**
     * 获取当前激活的 workerId
     */
    public long getWorkerId() {
        RaindropWorkerPO po = currentWorker.get();
        return po == null ? 0L : po.getId();
    }

    /**
     * 获取当前时间片序号
     */
    public long getNowTimeSeq() {
        return currentTimeSeq();
    }

    /**
     * 获取新 ID
     */
    public long newId() throws RaindropException {
        stateLock.readLock().lock();
        try {
            checkWorkerLease();
            newIdLock.lock();
            try {
                checkWorkerLease();

                long timeBackValue = timeBackBitValue.get();
                long timestamp = currentTimeSeq();
                long delta = calcTimeDelta(timestamp);
                long lastTimeSeq = newIdLastTimeSeq.get();

                long seq;
                if (lastTimeSeq == timestamp) {
                    long nextSeq = newIdSeq.get() + 1L;
                    if (nextSeq > maxIdSeq) {
                        timestamp = waitNextTimeSeq(lastTimeSeq, "", nextSeq);
                        delta = calcTimeDelta(timestamp);
                        seq = 0L;
                    } else {
                        seq = nextSeq;
                    }
                } else {
                    seq = 0L;
                }

                newIdSeq.set(seq);
                if (lastTimeSeq > timestamp) {
                    log.error("timeUnit:{}, lastTimeSeq:{}, timestamp:{}, Server clock moved backwards.",
                            timeUnit.getType(), lastTimeSeq, timestamp);
                    timeBackValue = timeBackValue ^ 1L;
                    timeBackBitValue.set(timeBackValue);
                    timeBackFlipped.set(true);
                }
                if (lastTimeSeq != timestamp) {
                    newIdLastTimeSeq.set(timestamp);
                }
                recordMaxIssuedTimeSeq(timestamp);

                return (delta << timeStampShift)
                        | (workerId << workerIdShift)
                        | (timeBackValue << timeBackShift)
                        | (seq << seqShift)
                        | endBitsValue;
            } finally {
                newIdLock.unlock();
            }
        } finally {
            stateLock.readLock().unlock();
        }
    }

    /**
     * 根据业务编号获取新 ID
     */
    public long newIdByCode(String code) throws RaindropException {
        if (code == null) {
            throw new RaindropException(ErrorConsts.INVALID_CODE, ErrorConsts.INVALID_CODE_ERROR);
        }
        stateLock.readLock().lock();
        try {
            checkWorkerLease();
            CodeState st = codeStates.computeIfAbsent(code, k -> new CodeState(timeBackBitInitValue.get()));
            st.lock.lock();
            try {
                checkWorkerLease();

                long timeBackValue = st.timeBackValue;
                long timestamp = currentTimeSeq();
                long delta = calcTimeDelta(timestamp);
                long lastTimeSeq = st.lastTimeSeq;

                long seq;
                if (lastTimeSeq == timestamp) {
                    long nextSeq = st.seq + 1L;
                    if (nextSeq > maxIdSeq) {
                        timestamp = waitNextTimeSeq(lastTimeSeq, code, nextSeq);
                        delta = calcTimeDelta(timestamp);
                        seq = 0L;
                    } else {
                        seq = nextSeq;
                    }
                } else {
                    seq = 0L;
                }

                st.seq = seq;
                if (lastTimeSeq > timestamp) {
                    log.error("code:{}, timeUnit:{}, lastTimeSeq:{}, timestamp:{}, Server clock moved backwards.",
                            code, timeUnit.getType(), lastTimeSeq, timestamp);
                    timeBackValue = timeBackValue ^ 1L;
                    st.timeBackValue = timeBackValue;
                    timeBackFlipped.set(true);
                }
                if (lastTimeSeq != timestamp) {
                    st.lastTimeSeq = timestamp;
                }
                recordMaxIssuedTimeSeq(timestamp);

                return (delta << timeStampShift)
                        | (workerId << workerIdShift)
                        | (timeBackValue << timeBackShift)
                        | (seq << seqShift)
                        | endBitsValue;
            } finally {
                st.lock.unlock();
            }
        } finally {
            stateLock.readLock().unlock();
        }
    }

    private long waitNextTimeSeq(long lastTimeSeq, String code, long seq) throws RaindropException {
        ETimeUnit unit = this.timeUnit;
        if (unit != ETimeUnit.Millisecond && unit != ETimeUnit.Second) {
            log.error("code:{}, timeUnit:{}, timeSeq:{}, seq:{}, maxIdSeq:{}",
                    code, unit == null ? 0 : unit.getType(), lastTimeSeq, seq, maxIdSeq);
            throw new RaindropException(ErrorConsts.NEW_ID_FAIL_SEQUENCE_EXCEEDS_MAX_VALUE,
                    ErrorConsts.SEQUENCE_EXCEEDS_MAX_VALUE);
        }

        long sleepMs = (unit == ETimeUnit.Second) ? 10L : 1L;
        if (log.isDebugEnabled()) {
            log.debug("code:{}, timeUnit:{} wait next timeSeq:{}, seq:{}, maxIdSeq:{}",
                    code, unit.getType(), lastTimeSeq, seq, maxIdSeq);
        }

        while (true) {
            checkWorkerLease();
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, "Interrupted while waiting for next time slice");
            }
            checkWorkerLease();
            long timestamp = currentTimeSeq();
            if (timestamp != lastTimeSeq) {
                return timestamp;
            }
        }
    }

    private long calcTimeDelta(long timestamp) throws RaindropException {
        long delta = timestamp - startTime;
        if (delta < 0 || delta > maxTimeStamp) {
            log.error("timestamp out of range: timeUnit:{}, timestamp:{}, startTime:{}, maxTimeStamp:{}",
                    timeUnit == null ? 0 : timeUnit.getType(), timestamp, startTime, maxTimeStamp);
            throw new RaindropException(ErrorConsts.TIMESTAMP_OUT_OF_RANGE, ErrorConsts.TIMESTAMP_OUT_OF_RANGE_ERROR);
        }
        return delta;
    }

    private void checkWorkerLease() throws RaindropException {
        if (!workerLeaseValid.get()) {
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }
        if (isLeaseExpired()) {
            workerLeaseValid.set(false);
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }
    }

    private boolean isLeaseExpired() {
        return hasLeaseDeadline && (workerLeaseDeadlineNanos - System.nanoTime()) <= 0L;
    }

    private void setLeaseDeadlineNanos(long deadlineNanos) {
        this.workerLeaseDeadlineNanos = deadlineNanos;
        this.hasLeaseDeadline = true;
    }

    private void clearLeaseDeadline() {
        this.hasLeaseDeadline = false;
        this.workerLeaseDeadlineNanos = 0L;
    }

    private Date calcHeartbeatMaxTime(Date dbNow, ETimeUnit unit) {
        long cutoff = dbNow.getTime() - (4L * Consts.HEARTBEAT_TIME_INTERVAL);
        if (unit == ETimeUnit.Minuter) {
            cutoff -= 60L * 1000L;
        } else if (unit == ETimeUnit.Hour) {
            cutoff -= 60L * 60L * 1000L;
        } else if (unit == ETimeUnit.Day) {
            cutoff -= 24L * 60L * 60L * 1000L;
        }
        return new Date(cutoff);
    }

    private boolean isGracefullyReleasedWorker(RaindropWorkerPO po) {
        if (po == null || po.getHeartbeatTime() == null || po.getUpdateTime() == null) {
            return false;
        }
        return (po.getUpdateTime().getTime() - po.getHeartbeatTime().getTime()) >= Consts.GRACEFUL_RELEASE_MIN_GAP;
    }

    private ActivationResult activateWorkerOnce(RaindropConfig config, AbstractRaindropWorkerDAO dao, String code)
            throws SQLException, RaindropException {
        Date dbNow = dao.getNowTime();
        if (dbNow == null) {
            throw new RaindropException(ErrorConsts.INIT_DB_ERROR, "Failed to get database current time");
        }
        Date heartbeatMaxTime = calcHeartbeatMaxTime(dbNow, config.getTimeUnit());

        if (config.isPriorityEqualCodeWorkId()
                && (ETimeUnit.Millisecond == config.getTimeUnit() || ETimeUnit.Second == config.getTimeUnit())) {
            RaindropWorkerPO before = dao.getBeforeWorker(code);
            if (before != null
                    && before.getId() >= config.getServiceMinWorkId()
                    && before.getId() <= config.getServiceMaxWorkId()) {
                boolean expired = before.getHeartbeatTime() != null && before.getHeartbeatTime().before(heartbeatMaxTime);
                if (expired || isGracefullyReleasedWorker(before)) {
                    long reqStartNanos = System.nanoTime();
                    RaindropWorkerPO activated = dao.activateWorker(
                            before.getId(), code, config.getTimeUnit().getType(), before.getVersion());
                    if (activated != null) {
                        return new ActivationResult(activated, reqStartNanos);
                    }
                } else {
                    log.warn("before worker {} for code {} is still within active lease window (heartbeat_time={}), fallback to free workers",
                            before.getId(), code, DateUtils.date2Str(before.getHeartbeatTime()));
                }
            }
        }

        List<RaindropWorkerPO> pos = dao.queryFreeWorkers(heartbeatMaxTime);
        if (pos == null || pos.isEmpty()) {
            return null;
        }

        for (RaindropWorkerPO po : pos) {
            if (po == null || po.getId() < config.getServiceMinWorkId() || po.getId() > config.getServiceMaxWorkId()) {
                continue;
            }
            long reqStartNanos = System.nanoTime();
            RaindropWorkerPO activated = dao.activateWorker(
                    po.getId(), code, config.getTimeUnit().getType(), po.getVersion());
            if (activated != null) {
                return new ActivationResult(activated, reqStartNanos);
            }
        }
        return null;
    }

    private ActivationResult activateWorker(RaindropConfig config, AbstractRaindropWorkerDAO dao)
            throws SQLException, RaindropException {
        String[] ipMac = NetworkUtils.getLocalIpAndMac();
        String code = ipMac[0] + "#" + config.getServicePort() + "#" + config.getTimeUnit().getType() + "#" + ipMac[1];

        long timeoutMs = config.getWorkerActivateTimeoutMs();
        long retryIntervalMs = config.getWorkerActivateRetryIntervalMs() > 0
                ? config.getWorkerActivateRetryIntervalMs()
                : Consts.DEFAULT_WORKER_ACTIVATE_RETRY_INTERVAL;
        long deadlineNanos = timeoutMs > 0 ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs) : 0L;

        while (true) {
            ActivationResult res = activateWorkerOnce(config, dao, code);
            if (res != null) {
                return res;
            }
            if (timeoutMs <= 0) {
                log.error("Failed to get an available Worker for code {}", code);
                return null;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
                log.error("Timed out waiting for an available Worker for code {}", code);
                return null;
            }
            long sleepMs = Math.min(retryIntervalMs, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            log.warn("No available worker for code {}, retrying in {}ms", code, sleepMs);
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RaindropException(ErrorConsts.ACTIVE_WORKER_ERROR, "Interrupted while waiting for available Worker");
            }
        }
    }

    private void initParams(RaindropConfig config, RaindropWorkerPO activeWorker) {
        this.timeUnit = config.getTimeUnit();
        this.workerId = activeWorker.getId();
        this.timeBackBitInitValue.set(config.getTimeBackBitValue());
        this.timeBackBitValue.set(config.getTimeBackBitValue());
        this.timeBackFlipped.set(false);
        this.maxIssuedTimeSeq.set(0L);
        this.newIdLastTimeSeq.set(0L);
        this.newIdSeq.set(0L);
        this.codeStates.clear();
        this.endBitsValue = config.getEndBitValue();

        this.startTime = this.timeUnit.fromUnixMilli(config.getStartTimeStamp().getTime());
        this.maxTimeStamp = (1L << config.getTimeStampLength()) - 1L;

        int seqLength = Consts.ID_BIT_LENGTH - config.getTimeStampLength() - config.getWorkIdLength()
                - Consts.ID_TIME_BACK_BIT_LENGTH - config.getEndBitsLength();

        // 使用 1L 防止 seqLength >= 31 时 32 位 int 位移溢出
        this.maxIdSeq = (1L << seqLength) - 1L;

        this.seqShift = config.getEndBitsLength();
        this.timeBackShift = seqLength + this.seqShift;
        this.workerIdShift = this.timeBackShift + Consts.ID_TIME_BACK_BIT_LENGTH;
        this.timeStampShift = this.workerIdShift + config.getWorkIdLength();

        log.info("idMode:{}, timeBackBitValue:{}, endBitsValue:{}, workerId:{}, seqLength:{}, "
                        + "workerLength:{}, timeLength:{}, maxIdSeq:{}, seqShift:{}, timeBackShift:{}, workerIdShift:{}, timeStampShift:{}",
                config.getIdMode(), timeBackBitValue.get(), endBitsValue, workerId, seqLength,
                config.getWorkIdLength(), config.getTimeStampLength(), maxIdSeq, seqShift, timeBackShift,
                workerIdShift, timeStampShift);
    }

    private long currentTimeSeq() {
        long now = nowMillisSupplier.getAsLong();
        ETimeUnit unit = this.timeUnit;
        long seq = (unit == null) ? now : unit.fromUnixMilli(now);
        nowTimeSeq.set(seq);
        return seq;
    }

    private void recordMaxIssuedTimeSeq(long ts) {
        while (true) {
            long cur = maxIssuedTimeSeq.get();
            if (ts <= cur) {
                return;
            }
            if (maxIssuedTimeSeq.compareAndSet(cur, ts)) {
                return;
            }
        }
    }

    private void startHeartbeat() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "Raindrop Heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        synchronized (bgTasksLock) {
            this.heartbeatScheduler = scheduler;
        }
        scheduler.scheduleAtFixedRate(() -> {
            try {
                heartbeatOnce();
            } catch (RaindropException e) {
                log.error("worker heartbeat failed: {}", e.getMessage(), e);
                if (Objects.equals(e.getCode(), ErrorConsts.WORKER_LEASE_LOST)) {
                    stopSchedulerAsync(scheduler);
                }
            } catch (Throwable e) {
                log.error("worker heartbeat throwable. message:{}", e.getMessage(), e);
                if (isLeaseExpired()) {
                    workerLeaseValid.set(false);
                    stopSchedulerAsync(scheduler);
                }
            }
        }, Consts.HEARTBEAT_TIME_INTERVAL, Consts.HEARTBEAT_TIME_INTERVAL, TimeUnit.MILLISECONDS);
    }

    private void stopSchedulerAsync(ScheduledExecutorService scheduler) {
        if (scheduler != null && !scheduler.isShutdown()) {
            scheduler.shutdown();
        }
    }

    private void stopBackgroundTasks() {
        ScheduledExecutorService scheduler;
        synchronized (bgTasksLock) {
            scheduler = this.heartbeatScheduler;
            this.heartbeatScheduler = null;
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
            try {
                if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                    log.warn("Raindrop Heartbeat scheduler did not terminate within 5s");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 执行一次心跳续约（对齐 Go 版 ticket.go heartbeat()，包内可见便于单测）
     */
    void heartbeatOnce() throws SQLException, RaindropException {
        checkWorkerLease();
        RaindropWorkerPO po = currentWorker.get();
        AbstractRaindropWorkerDAO dao = this.raindropWorkerDAO;
        if (po == null || dao == null) {
            workerLeaseValid.set(false);
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }

        // 单调时钟起点必须在发起 DB 心跳之前记录，防止慢心跳将本地租约延展超过 DB 120s 回收窗口
        long reqStartNanos = System.nanoTime();
        log.info("worker heartbeat. workerId:{}", po.getId());
        RaindropWorkerPO updated;
        try {
            updated = dao.heartbeatWorker(po);
        } catch (RaindropException e) {
            if (Objects.equals(e.getCode(), ErrorConsts.WORKER_LEASE_LOST) || isLeaseExpired()) {
                workerLeaseValid.set(false);
            }
            throw e;
        } catch (SQLException e) {
            if (isLeaseExpired()) {
                workerLeaseValid.set(false);
            }
            throw e;
        }

        if (updated == null) {
            workerLeaseValid.set(false);
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }

        if (log.isDebugEnabled()) {
            log.debug("worker heartbeat worker:{}", updated);
        }

        Date dbTime = updated.getUpdateTime() != null ? updated.getUpdateTime() : updated.getHeartbeatTime();
        if (dbTime != null && Math.abs(System.currentTimeMillis() - dbTime.getTime()) > Consts.HEARTBEAT_TIME_INTERVAL) {
            log.error("Server and database time gap exceeds threshold!!! heartbeatTime:{}; updateTime:{}",
                    DateUtils.date2Str(updated.getHeartbeatTime()), DateUtils.date2Str(updated.getUpdateTime()));
        }

        // DB 心跳已递增 version，先同步最新实体避免并发 close 持旧 version 释放失败
        currentWorker.set(updated);
        if (!workerLeaseValid.get()) {
            throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
        }
        if (hasLeaseDeadline) {
            long newDeadline = reqStartNanos + leaseDurationNanos;
            if (isLeaseExpired() || (newDeadline - System.nanoTime()) <= 0L) {
                workerLeaseValid.set(false);
                throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
            }
            setLeaseDeadlineNanos(newDeadline);
        }
    }

    /**
     * 测试专用：替换时钟源
     */
    void setNowMillisSupplier(LongSupplier supplier) {
        this.nowMillisSupplier = supplier == null ? System::currentTimeMillis : supplier;
    }

    /**
     * 测试专用：重置全局单例状态（先恢复真实时钟且跳过释放等待，避免假时钟冻结导致 teardown 卡死）
     */
    void resetForTest() {
        this.nowMillisSupplier = System::currentTimeMillis;
        close(0L);
        this.leaseDurationNanos = TimeUnit.MILLISECONDS.toNanos(Consts.WORKER_LEASE_DURATION);
        this.codeStates.clear();
        this.newIdLastTimeSeq.set(0L);
        this.newIdSeq.set(0L);
        this.timeBackBitInitValue.set(0L);
        this.timeBackBitValue.set(0L);
        this.timeBackFlipped.set(false);
        this.maxIssuedTimeSeq.set(0L);
    }
}
