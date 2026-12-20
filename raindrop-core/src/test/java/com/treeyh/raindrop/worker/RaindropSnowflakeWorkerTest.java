package com.treeyh.raindrop.worker;

import com.treeyh.raindrop.config.RaindropConfig;
import com.treeyh.raindrop.config.RaindropDbConfig;
import com.treeyh.raindrop.consts.Consts;
import com.treeyh.raindrop.consts.ErrorConsts;
import com.treeyh.raindrop.dao.AbstractRaindropWorkerDAO;
import com.treeyh.raindrop.exception.RaindropException;
import com.treeyh.raindrop.model.ETimeUnit;
import com.treeyh.raindrop.model.RaindropWorkerPO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * RaindropSnowflakeWorker 离线单元测试（使用内存 Stub DAO，不依赖真实数据库）
 */
public class RaindropSnowflakeWorkerTest {

    private RaindropSnowflakeWorker workerInstance;

    @BeforeEach
    public void setUp() {
        workerInstance = RaindropSnowflakeWorker.getInstance();
        workerInstance.resetForTest();
    }

    @AfterEach
    public void tearDown() {
        workerInstance.resetForTest();
    }

    private RaindropConfig buildConfig(ETimeUnit unit, int tsLen, int workLen, long minId, long maxId, int endLen) {
        return RaindropConfig.builder()
                .idMode(Consts.ID_MODE_SNOWFLAKE)
                .dbConfig(RaindropDbConfig.builder()
                        .dbType(Consts.DB_TYPE_MYSQL)
                        .dbUrl("jdbc:mysql://localhost:3306/raindrop_test")
                        .dbName("root")
                        .dbPassword("pwd")
                        .tableName("soc_raindrop_worker")
                        .build())
                .servicePort(8888)
                .timeUnit(unit)
                .startTimeStamp(new Date(1700000000000L))
                .timeStampLength(tsLen)
                .workIdLength(workLen)
                .serviceMinWorkId(minId)
                .serviceMaxWorkId(maxId)
                .timeBackBitValue(0)
                .endBitsLength(endLen)
                .endBitValue(0)
                .build();
    }

    @Test
    public void testSeqLength32AndAboveDoesNotOverflowInt() throws Exception {
        // Minute: 63 - 26 - 4 - 1 - 0 = 32 bits -> maxIdSeq must be (1L << 32) - 1 = 4294967295L, not 0!
        StubDao dao = new StubDao(10L, 15L);
        RaindropConfig config = buildConfig(ETimeUnit.Minuter, 26, 4, 10, 15, 0);
        AtomicLong clock = new AtomicLong(1700000060000L);
        workerInstance.setNowMillisSupplier(clock::get);

        workerInstance.initWithDao(config, dao, true);

        long id1 = workerInstance.newId();
        long id2 = workerInstance.newId();
        long id3 = workerInstance.newId();
        Assertions.assertTrue(id1 > 0);
        Assertions.assertEquals(id1 + 1, id2);
        Assertions.assertEquals(id2 + 1, id3);
    }

    @Test
    public void testNewIdClockBackwardsFlipsTimeBackBitAndSkipsActiveRelease() throws Exception {
        StubDao dao = new StubDao(10L, 15L);
        RaindropConfig config = buildConfig(ETimeUnit.Second, 31, 4, 10, 15, 1);
        AtomicLong clock = new AtomicLong(1700000010000L);
        workerInstance.setNowMillisSupplier(clock::get);

        workerInstance.initWithDao(config, dao, true);
        long id1 = workerInstance.newId();

        // 时钟回拨 5 秒
        clock.set(1700000005000L);
        long id2 = workerInstance.newId();
        Assertions.assertNotEquals(id1, id2);
        Assertions.assertTrue(id2 > 0);

        // 发生过时钟回拨后，close() 不应调用 releaseWorker
        workerInstance.close();
        Assertions.assertEquals(0, dao.releaseCount.get(), "close must skip releaseWorker after clock backwards");
        Assertions.assertTrue(dao.closed.get());
    }

    @Test
    public void testNewIdByCodeConcurrentInitNoNpeAndNoDuplicates() throws Exception {
        StubDao dao = new StubDao(10L, 15L);
        RaindropConfig config = buildConfig(ETimeUnit.Second, 31, 4, 10, 15, 0);
        AtomicLong clock = new AtomicLong(1700000010000L);
        workerInstance.setNowMillisSupplier(clock::get);

        workerInstance.initWithDao(config, dao, true);

        int threads = 16;
        int perThread = 500;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        Set<Long> ids = Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>());
        AtomicReference<Throwable> failure = new AtomicReference<>();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int j = 0; j < perThread; j++) {
                        long id = workerInstance.newIdByCode("order");
                        if (!ids.add(id)) {
                            failure.compareAndSet(null, new AssertionError("duplicate id: " + id));
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    done.countDown();
                }
            });
        }

        Assertions.assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        Assertions.assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        Assertions.assertNull(failure.get(), () -> "unexpected concurrent failure: " + failure.get());
        Assertions.assertEquals(threads * perThread, ids.size());

        // null code 应抛出 RaindropException 而非 NPE
        RaindropException ex = Assertions.assertThrows(RaindropException.class, () -> workerInstance.newIdByCode(null));
        Assertions.assertEquals(ErrorConsts.INVALID_CODE, ex.getCode());
    }

    @Test
    public void testPriorityEqualCodeDoesNotHijackActiveWorkerButReusesGracefullyReleased() throws Exception {
        StubDao dao = new StubDao(10L, 12L);
        RaindropConfig config = buildConfig(ETimeUnit.Millisecond, 44, 4, 10, 12, 1);
        config.setPriorityEqualCodeWorkId(true);

        // 先激活 worker 10（活跃状态）
        workerInstance.initWithDao(config, dao, true);
        long firstId = workerInstance.getWorkerId();
        Assertions.assertEquals(10L, firstId);

        // 仍在活跃窗口内再次初始化，不得强抢 10，应分配下一个空闲槽位 11
        workerInstance.initWithDao(config, dao, true);
        Assertions.assertEquals(11L, workerInstance.getWorkerId());

        // 将 worker 10 标记为优雅释放（updateTime - heartbeatTime = 50s >= 45s）
        RaindropWorkerPO w10 = dao.workers.get(10L);
        Date now = dao.now;
        w10.setHeartbeatTime(new Date(now.getTime() - 50_000L));
        w10.setUpdateTime(now);

        workerInstance.initWithDao(config, dao, true);
        Assertions.assertEquals(10L, workerInstance.getWorkerId(), "gracefully released same-code worker should be reused");
    }

    @Test
    public void testHeartbeatLeaseLostStopsIdGeneration() throws Exception {
        StubDao dao = new StubDao(10L, 15L);
        RaindropConfig config = buildConfig(ETimeUnit.Second, 31, 4, 10, 15, 0);
        AtomicLong clock = new AtomicLong(1700000010000L);
        workerInstance.setNowMillisSupplier(clock::get);

        workerInstance.initWithDao(config, dao, true);
        Assertions.assertTrue(workerInstance.newId() > 0);

        // 模拟租约被其他节点抢占
        dao.failHeartbeatLeaseLost = true;
        RaindropException hbEx = Assertions.assertThrows(RaindropException.class, () -> workerInstance.heartbeatOnce());
        Assertions.assertEquals(ErrorConsts.WORKER_LEASE_LOST, hbEx.getCode());

        // 租约失效后发号必须拒绝
        RaindropException idEx = Assertions.assertThrows(RaindropException.class, () -> workerInstance.newId());
        Assertions.assertEquals(ErrorConsts.WORKER_LEASE_LOST, idEx.getCode());

        // 租约已失效时 close() 不应死等时间片，也不应调用 releaseWorker
        workerInstance.close();
        Assertions.assertEquals(0, dao.releaseCount.get(), "close must skip releaseWorker when lease is already lost");
        Assertions.assertTrue(dao.closed.get());
    }

    @Test
    public void testCloseTimesOutGracefullyOnStalledClock() throws Exception {
        StubDao dao = new StubDao(10L, 15L);
        RaindropConfig config = buildConfig(ETimeUnit.Second, 31, 4, 10, 15, 0);
        AtomicLong clock = new AtomicLong(1700000010000L);
        workerInstance.setNowMillisSupplier(clock::get);

        workerInstance.initWithDao(config, dao, true);
        Assertions.assertTrue(workerInstance.newId() > 0);

        long startNanos = System.nanoTime();
        workerInstance.close(50L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        Assertions.assertTrue(elapsedMs < 2_000L, "close(50) must return promptly when clock is stalled, elapsed=" + elapsedMs);
        Assertions.assertEquals(0, dao.releaseCount.get(), "timed-out close must skip releaseWorker");
        Assertions.assertTrue(dao.closed.get());
    }

    @Test
    public void testCloseWaitsNextTimeSliceAndReleasesWorker() throws Exception {
        StubDao dao = new StubDao(10L, 15L);
        RaindropConfig config = buildConfig(ETimeUnit.Millisecond, 44, 4, 10, 15, 0);
        AtomicLong clock = new AtomicLong(1700000010000L);
        workerInstance.setNowMillisSupplier(clock::get);

        workerInstance.initWithDao(config, dao, true);
        Assertions.assertTrue(workerInstance.newId() > 0);

        // 在后台 5ms 后推进时间片，close() 必须等到跨过当前毫秒后再调用 releaseWorker
        Thread advancer = new Thread(() -> {
            try {
                Thread.sleep(5);
            } catch (InterruptedException ignored) {
            }
            clock.incrementAndGet();
        });
        advancer.start();

        workerInstance.close();
        advancer.join(1000);

        Assertions.assertEquals(1, dao.releaseCount.get());
        Assertions.assertTrue(dao.closed.get());
        Assertions.assertThrows(RaindropException.class, () -> workerInstance.newId());
    }

    @Test
    public void testActivateRetriesWhenWorkersInitiallyBusy() throws Exception {
        StubDao dao = new StubDao(10L, 10L);
        // 初始把 10 置为活跃占用
        dao.workers.get(10L).setHeartbeatTime(new Date(dao.now.getTime()));

        RaindropConfig config = buildConfig(ETimeUnit.Millisecond, 44, 4, 10, 10, 0);
        config.setWorkerActivateTimeoutMs(500L);
        config.setWorkerActivateRetryIntervalMs(20L);

        // 60ms 后释放槽位 10
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(60);
            } catch (InterruptedException ignored) {
            }
            dao.workers.get(10L).setHeartbeatTime(new Date(dao.now.getTime() - 200_000L));
        });
        releaser.start();

        workerInstance.initWithDao(config, dao, true);
        releaser.join(1000);

        Assertions.assertEquals(10L, workerInstance.getWorkerId());
    }

    /**
     * 内存 Stub DAO，隔离真实数据库 I/O
     */
    private static class StubDao extends AbstractRaindropWorkerDAO {
        final Map<Long, RaindropWorkerPO> workers = new ConcurrentHashMap<>();
        final AtomicInteger releaseCount = new AtomicInteger(0);
        final AtomicBoolean closed = new AtomicBoolean(false);
        volatile Date now = new Date();
        volatile boolean failHeartbeatLeaseLost = false;

        StubDao(long minId, long maxId) {
            Date old = new Date(now.getTime() - 300_000L);
            for (long i = minId; i <= maxId; i++) {
                RaindropWorkerPO po = new RaindropWorkerPO();
                po.setId(i);
                po.setCode("");
                po.setTimeUnit(2);
                po.setHeartbeatTime(old);
                po.setCreateTime(old);
                po.setUpdateTime(old);
                po.setVersion(1L);
                po.setDelFlag(2);
                workers.put(i, po);
            }
        }

        @Override
        public void initConn(RaindropDbConfig dbConfig) {
        }

        @Override
        public Date getNowTime() {
            return now;
        }

        @Override
        public Long getUnixTime() {
            return now.getTime() / 1000L;
        }

        @Override
        public Boolean existTable() {
            return true;
        }

        @Override
        public Boolean initTableWorkers(Long beginId, Long endId) {
            return true;
        }

        @Override
        public RaindropWorkerPO getBeforeWorker(String code) {
            for (RaindropWorkerPO po : workers.values()) {
                if (code.equals(po.getCode()) && po.getDelFlag() == 2) {
                    return copy(po);
                }
            }
            return null;
        }

        @Override
        public List<RaindropWorkerPO> queryFreeWorkers(Date heartbeatTime) {
            List<RaindropWorkerPO> list = new ArrayList<>();
            for (RaindropWorkerPO po : workers.values()) {
                if (po.getDelFlag() == 2 && po.getHeartbeatTime().before(heartbeatTime)) {
                    list.add(copy(po));
                }
            }
            list.sort((a, b) -> {
                int cmp = a.getHeartbeatTime().compareTo(b.getHeartbeatTime());
                return cmp != 0 ? cmp : Long.compare(a.getId(), b.getId());
            });
            return list;
        }

        @Override
        public synchronized RaindropWorkerPO activateWorker(Long id, String code, int timeUnit, Long version) {
            RaindropWorkerPO po = workers.get(id);
            if (po == null || po.getVersion() != version || po.getDelFlag() != 2) {
                return null;
            }
            po.setCode(code);
            po.setTimeUnit(timeUnit);
            po.setVersion(po.getVersion() + 1);
            po.setHeartbeatTime(now);
            po.setUpdateTime(now);
            return copy(po);
        }

        @Override
        public synchronized RaindropWorkerPO heartbeatWorker(RaindropWorkerPO raindropWorkerPO) throws RaindropException {
            if (failHeartbeatLeaseLost) {
                throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
            }
            RaindropWorkerPO po = workers.get(raindropWorkerPO.getId());
            if (po == null || po.getVersion() != raindropWorkerPO.getVersion() || po.getDelFlag() != 2) {
                throw new RaindropException(ErrorConsts.WORKER_LEASE_LOST, ErrorConsts.WORKER_LEASE_LOST_ERROR);
            }
            po.setVersion(po.getVersion() + 1);
            po.setHeartbeatTime(now);
            po.setUpdateTime(now);
            return copy(po);
        }

        @Override
        public synchronized void releaseWorker(RaindropWorkerPO raindropWorkerPO) {
            if (raindropWorkerPO == null) {
                return;
            }
            RaindropWorkerPO po = workers.get(raindropWorkerPO.getId());
            if (po != null && po.getVersion() == raindropWorkerPO.getVersion() && po.getDelFlag() == 2) {
                po.setVersion(po.getVersion() + 1);
                po.setHeartbeatTime(new Date(now.getTime() - 50_000L));
                po.setUpdateTime(now);
                releaseCount.incrementAndGet();
            }
        }

        @Override
        public RaindropWorkerPO getWorkerById(Long id) {
            RaindropWorkerPO po = workers.get(id);
            return po == null ? null : copy(po);
        }

        @Override
        public void close() {
            closed.set(true);
        }

        private RaindropWorkerPO copy(RaindropWorkerPO src) {
            RaindropWorkerPO dst = new RaindropWorkerPO();
            dst.setId(src.getId());
            dst.setCode(src.getCode());
            dst.setTimeUnit(src.getTimeUnit());
            dst.setHeartbeatTime(src.getHeartbeatTime());
            dst.setCreateTime(src.getCreateTime());
            dst.setUpdateTime(src.getUpdateTime());
            dst.setVersion(src.getVersion());
            dst.setDelFlag(src.getDelFlag());
            return dst;
        }
    }
}
