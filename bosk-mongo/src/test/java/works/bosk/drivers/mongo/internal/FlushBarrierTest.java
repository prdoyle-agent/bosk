package works.bosk.drivers.mongo.internal;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.bson.BsonTimestamp;
import org.junit.jupiter.api.Test;
import works.bosk.drivers.mongo.exceptions.DisconnectedException;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlushBarrierTest {
	private static final Duration TIMEOUT = Duration.ofMillis(500);

	private static BsonTimestamp ts(int seconds) {
		return new BsonTimestamp(seconds, 0);
	}

	private static long deadline() {
		return System.nanoTime() + TIMEOUT.toNanos();
	}

	private static long longDeadline() {
		return System.nanoTime() + SECONDS.toNanos(5);
	}

	@Test
	void noPositionUntilMarked() {
		FlushBarrier barrier = new FlushBarrier();

		assertThrows(FlushTimeoutException.class, () -> barrier.awaitSubmitted(deadline()));
	}

	@Test
	void markSubmittedSetsThePosition() throws Exception {
		FlushBarrier barrier = new FlushBarrier();
		barrier.markSubmitted(ts(10));

		assertEquals(ts(10), barrier.awaitSubmitted(deadline()));
	}

	@Test
	void markSubmittedAdvancesAndWakesWaiters() throws Exception {
		FlushBarrier barrier = new FlushBarrier();
		barrier.markSubmitted(ts(10));

		CountDownLatch done = new CountDownLatch(1);
		Thread waiter = Thread.ofPlatform().start(() -> {
			try {
				barrier.awaitSubmittedThrough(ts(20), longDeadline());
				done.countDown();
			} catch (Exception e) {
				throw new AssertionError(e);
			}
		});

		awaitWaiterEnqueued(barrier);

		barrier.markSubmitted(ts(20));
		assertTrue(done.await(1, TimeUnit.SECONDS));
		waiter.join();
	}

	@Test
	void markSubmittedIsMonotone() throws Exception {
		FlushBarrier barrier = new FlushBarrier();
		barrier.markSubmitted(ts(10));
		barrier.markSubmitted(ts(20));
		barrier.markSubmitted(ts(15));

		assertEquals(ts(20), barrier.awaitSubmitted(deadline()));
		barrier.awaitSubmittedThrough(ts(20), deadline());
		assertThrows(FlushTimeoutException.class, () -> barrier.awaitSubmittedThrough(ts(21), deadline()));
	}

	@Test
	void closeWakesWaitersWithDisconnectedException() throws Exception {
		FlushBarrier barrier = new FlushBarrier();
		barrier.markSubmitted(ts(10));

		CountDownLatch failed = new CountDownLatch(1);
		Thread waiter = Thread.ofPlatform().start(() -> {
			try {
				barrier.awaitSubmittedThrough(ts(20), longDeadline());
				throw new AssertionError("Should have thrown");
			} catch (DisconnectedException e) {
				failed.countDown();
			} catch (Exception e) {
				throw new AssertionError(e);
			}
		});

		awaitWaiterEnqueued(barrier);
		barrier.close();
		assertTrue(failed.await(1, TimeUnit.SECONDS));
		waiter.join();
	}

	private static void awaitWaiterEnqueued(FlushBarrier barrier) throws InterruptedException {
		long deadline = System.nanoTime() + SECONDS.toNanos(5);
		while (barrier.waiterCount() == 0) {
			if (System.nanoTime() > deadline) {
				throw new AssertionError("Timed out waiting for a flush waiter to block");
			}
			Thread.sleep(1);
		}
	}

	@Test
	void awaitSubmittedThroughReturnsImmediatelyWhenAlreadySatisfied() throws Exception {
		FlushBarrier barrier = new FlushBarrier();
		barrier.markSubmitted(ts(10));
		barrier.markSubmitted(ts(30));

		barrier.awaitSubmittedThrough(ts(20), deadline());
		barrier.awaitSubmittedThrough(ts(30), deadline());
	}
}
