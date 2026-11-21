package works.bosk.drivers.mongo.internal;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.bson.BsonTimestamp;
import org.junit.jupiter.api.Test;
import works.bosk.drivers.mongo.exceptions.DisconnectedException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlushBarrierTest {
	private static final Duration TIMEOUT = Duration.ofMillis(500);

	private static BsonTimestamp ts(int seconds) {
		return new BsonTimestamp(seconds, 0);
	}

	@Test
	void unloadedBarrierDoesNotReportTheLoadTime() {
		FlushBarrier barrier = new FlushBarrier(TIMEOUT);
		barrier.install(ts(10));

		assertThrows(FlushTimeoutException.class, barrier::awaitSubmittedThrough);
	}

	@Test
	void onHasBeenAppliedPromotesTheLoadTime() throws Exception {
		FlushBarrier barrier = new FlushBarrier(TIMEOUT);
		barrier.install(ts(10));
		barrier.onHasBeenApplied();

		assertEquals(ts(10), barrier.awaitSubmittedThrough());
	}

	@Test
	void markSubmittedAdvancesAndWakesWaiters() throws Exception {
		FlushBarrier barrier = new FlushBarrier(TIMEOUT);
		barrier.install(ts(10));
		barrier.onHasBeenApplied();

		CountDownLatch done = new CountDownLatch(1);
		Thread waiter = Thread.ofPlatform().start(() -> {
			try {
				barrier.awaitThrough(ts(20));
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
		FlushBarrier barrier = new FlushBarrier(TIMEOUT);
		barrier.install(ts(10));
		barrier.onHasBeenApplied();
		barrier.markSubmitted(ts(20));
		barrier.markSubmitted(ts(15));

		assertEquals(ts(20), barrier.awaitSubmittedThrough());
		barrier.awaitThrough(ts(20));
		assertThrows(FlushTimeoutException.class, () -> barrier.awaitThrough(ts(21)));
	}

	@Test
	void markSubmittedBeforeLoadDoesNotReleaseAwaitSubmittedThrough() {
		FlushBarrier barrier = new FlushBarrier(TIMEOUT);
		barrier.install(ts(10));
		barrier.markSubmitted(ts(20));

		assertThrows(FlushTimeoutException.class, barrier::awaitSubmittedThrough);
	}

	@Test
	void closeWakesWaitersWithDisconnectedException() throws Exception {
		FlushBarrier barrier = new FlushBarrier(Duration.ofSeconds(30));
		barrier.install(ts(10));
		barrier.onHasBeenApplied();

		CountDownLatch failed = new CountDownLatch(1);
		Thread waiter = Thread.ofPlatform().start(() -> {
			try {
				barrier.awaitThrough(ts(20));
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

	@Test
	void onHasBeenAppliedBeforeInstallStillLoads() throws Exception {
		// This is the order used by MainDriver.doInitialState for a loaded collection:
		// onHasBeenApplied, then publishFormatDriver installs the load time.
		FlushBarrier barrier = new FlushBarrier(TIMEOUT);
		barrier.onHasBeenApplied();
		barrier.install(ts(10));

		assertEquals(ts(10), barrier.awaitSubmittedThrough());
		barrier.awaitThrough(ts(10));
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
	void awaitThroughReturnsImmediatelyWhenAlreadySatisfied() throws Exception {
		FlushBarrier barrier = new FlushBarrier(TIMEOUT);
		barrier.install(ts(10));
		barrier.onHasBeenApplied();
		barrier.markSubmitted(ts(30));

		barrier.awaitThrough(ts(20));
		barrier.awaitThrough(ts(30));
	}
}
