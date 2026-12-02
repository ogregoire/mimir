package be.imgn.mimir.tx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.MimirException;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TxManagerTest {

    private final TxManager manager = new TxManager(TxManager.FIRST_XID, limit -> {}, TxLog.NONE);

    private static MemorySegment version(long xmin, int cmin, long xmax, int cmax) {
        MemorySegment tuple = MemorySegment.ofArray(new byte[TupleHeader.SIZE + 4]);
        TupleHeader.init(tuple, xmin, cmin);
        TupleHeader.delete(tuple, 0, xmax, cmax);
        return tuple;
    }

    private static Undo step(List<String> log, String name) {
        return new Undo() {
            @Override
            public void undo(byte[] compensation) {
                log.add(name);
            }

            @Override
            public byte[] encode() {
                return new byte[0];
            }
        };
    }

    @Test
    void headerRoundTrips() {
        MemorySegment tuple = version(7, 3, 9, 4);
        assertThat(TupleHeader.xmin(tuple, 0)).isEqualTo(7);
        assertThat(TupleHeader.cmin(tuple, 0)).isEqualTo(3);
        assertThat(TupleHeader.xmax(tuple, 0)).isEqualTo(9);
        assertThat(TupleHeader.cmax(tuple, 0)).isEqualTo(4);
    }

    @Test
    void snapshotsSeeWhatHadCommittedWhenTheyWereTaken() {
        Transaction writer = manager.begin(Isolation.READ_COMMITTED);
        long xid = writer.writeXid();
        Transaction reader = manager.begin(Isolation.REPEATABLE_READ);
        Snapshot before = reader.nextCommand();
        MemorySegment inserted = version(xid, 1, 0, 0);
        assertThat(before.sees(inserted, 0)).isFalse();
        writer.commit();
        assertThat(before.sees(inserted, 0)).isFalse();
        assertThat(reader.nextCommand().sees(inserted, 0)).isFalse();
        Transaction later = manager.begin(Isolation.READ_COMMITTED);
        Snapshot after = later.nextCommand();
        assertThat(after.sees(inserted, 0)).isTrue();

        Transaction deleter = manager.begin(Isolation.READ_COMMITTED);
        MemorySegment deleted = version(xid, 1, deleter.writeXid(), 1);
        assertThat(after.sees(deleted, 0)).isTrue();
        assertThat(later.nextCommand().sees(deleted, 0)).isTrue();
        deleter.commit();
        assertThat(after.sees(deleted, 0)).isTrue();
        assertThat(later.nextCommand().sees(deleted, 0)).isFalse();
    }

    @Test
    void aTransactionSeesItsOwnEarlierCommandsOnly() {
        Transaction tx = manager.begin(Isolation.REPEATABLE_READ);
        Snapshot first = tx.nextCommand();
        long xid = tx.writeXid();
        MemorySegment mine = version(xid, 1, 0, 0);
        assertThat(first.sees(mine, 0)).isFalse();
        assertThat(first.includingOwnCommand().sees(mine, 0)).isTrue();
        Snapshot second = tx.nextCommand();
        assertThat(second.sees(mine, 0)).isTrue();
        MemorySegment gone = version(xid, 1, xid, 2);
        assertThat(second.sees(gone, 0)).isTrue();
        assertThat(tx.nextCommand().sees(gone, 0)).isFalse();
        assertThat(tx.nextCommand().sees(version(xid, 2, xid, 2), 0)).isFalse();
    }

    @Test
    void rollbackUndoesNewestFirstAndSavepointsNest() {
        Transaction tx = manager.begin(Isolation.READ_COMMITTED);
        List<String> log = new ArrayList<>();
        tx.log(step(log, "a"));
        tx.savepoint("s");
        tx.log(step(log, "b"));
        tx.savepoint("t");
        tx.log(step(log, "c"));
        tx.rollbackTo("s");
        assertThat(log).containsExactly("c", "b");
        assertThatThrownBy(() -> tx.rollbackTo("t"))
                .isInstanceOf(MimirException.class)
                .hasFieldOrPropertyWithValue("sqlState", "3B001");
        tx.log(step(log, "d"));
        tx.rollbackTo("s");
        tx.releaseSavepoint("s");
        assertThatThrownBy(() -> tx.releaseSavepoint("s")).isInstanceOf(MimirException.class);
        int mark = tx.mark();
        tx.log(step(log, "e"));
        tx.undoTo(mark);
        tx.rollback();
        tx.rollback();
        assertThat(log).containsExactly("c", "b", "d", "e", "a");
    }

    @Test
    void horizonFollowsTheOldestSnapshotAndTransaction() {
        Transaction first = manager.begin(Isolation.READ_COMMITTED);
        long xid = first.writeXid();
        assertThat(manager.inProgress(xid)).isTrue();
        assertThat(manager.inProgress()).containsExactly(first);
        assertThat(manager.horizon()).isEqualTo(xid);
        Transaction reader = manager.begin(Isolation.REPEATABLE_READ);
        Snapshot snapshot = reader.nextCommand();
        manager.pin(snapshot);
        first.commit();
        assertThat(manager.inProgress(xid)).isFalse();
        assertThat(manager.horizon()).isEqualTo(xid);
        reader.commit();
        assertThat(manager.horizon()).isEqualTo(xid);
        manager.unpin(snapshot);
        assertThat(manager.horizon()).isEqualTo(manager.nextXid()).isEqualTo(xid + 1);
        Transaction committed = manager.begin(Isolation.READ_COMMITTED);
        Snapshot perStatement = committed.nextCommand();
        committed.release(perStatement);
        assertThat(manager.horizon()).isEqualTo(xid + 1);
    }

    @Test
    void waitersWakeWhenTheOtherEndsAndCyclesAreRefused() throws Exception {
        Transaction a = manager.begin(Isolation.READ_COMMITTED);
        Transaction b = manager.begin(Isolation.READ_COMMITTED);
        long xidA = a.writeXid();
        long xidB = b.writeXid();
        manager.awaitEnd(a, manager.nextXid());
        CountDownLatch waiting = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> blocked = pool.submit(() -> {
                waiting.countDown();
                manager.awaitEnd(b, xidA);
            });
            assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();
            while (b.waitingFor() == null && !blocked.isDone()) {
                Thread.onSpinWait();
            }
            assertThatThrownBy(() -> manager.awaitEnd(a, xidB))
                    .isInstanceOf(MimirException.class)
                    .hasFieldOrPropertyWithValue("sqlState", "40P01");
            assertThat(blocked.isDone()).isFalse();
            a.rollback();
            blocked.get(5, TimeUnit.SECONDS);
        }
        manager.awaitEnd(b, xidA);
        b.commit();
    }
}
