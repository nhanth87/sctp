package org.mobicents.protocols.api;

import static org.junit.Assert.assertEquals;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import org.junit.Test;

/**
 * One Management, one pool, one event loop per association: the pool is acquired from
 * by several threads at once. A PayloadData must never be handed to two of them — with
 * an MPSC queue it was, and one message released the other's ByteBuf
 * (IllegalReferenceCountException, association closed under load).
 *
 * <p>Detection is lock-free so it does not serialise the threads it watches: each
 * thread acquires with its own ByteBuf and checks, after a short pause, that the object
 * still carries it — a second owner's {@code reset} would have replaced it.
 */
public class PayloadDataPoolConcurrencyTest {

    @Test
    public void aPooledObjectIsNeverHeldByTwoThreadsAtOnce() throws Exception {
        PayloadDataPool pool = new PayloadDataPool(16, true, false);
        AtomicLong sharedHandOuts = new AtomicLong();
        int threads = Math.max(4, Runtime.getRuntime().availableProcessors() * 2);
        int rounds = 1_000_000;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        ByteBuf mine = Unpooled.buffer(1);
                        PayloadData data = pool.acquire(1, mine, true, false, 3, 0);
                        for (int spin = 0; spin < 8; spin++) {
                            Thread.onSpinWait();
                        }
                        if (data.getByteBuf() != mine) {
                            sharedHandOuts.incrementAndGet();
                        }
                        pool.release(data);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException e) {
                    // IllegalReferenceCountException: another thread released our ByteBuf.
                    sharedHandOuts.incrementAndGet();
                } finally {
                    done.countDown();
                }
            }, "event-loop-" + t);
            worker.start();
        }
        start.countDown();
        done.await();
        assertEquals("PayloadData handed to two threads at once", 0L, sharedHandOuts.get());
    }
}
