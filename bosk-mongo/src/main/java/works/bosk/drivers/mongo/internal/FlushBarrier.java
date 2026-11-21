package works.bosk.drivers.mongo.internal;

import java.time.Duration;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.bson.BsonTimestamp;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import works.bosk.drivers.mongo.exceptions.DisconnectedException;

import static java.lang.System.identityHashCode;

/**
 * Tracks the cluster time through which this driver has submitted change events,
 * and lets {@link AbstractFormatDriver#flush() flush} wait for the receiver to
 * pass a given position.
 * <p>
 * The receiver publishes a position only after it has submitted the changes for
 * the event at that position. An event that needs nothing submitted is
 * trivially submitted through. For a transaction, that means the position of
 * the final event, once the whole tree's changes have been submitted.
 *
 * @see <a href="https://github.com/boskworks/bosk/issues/567">issue #567</a>
 */
class FlushBarrier {
	private final Duration flushTimeout;
	private final ReentrantLock lock = new ReentrantLock();
	private final Condition changed = lock.newCondition();

	// Guarded by lock
	private @Nullable BsonTimestamp loadTime;
	private @Nullable BsonTimestamp submittedThrough;
	private boolean loaded;
	private boolean closed;
	private int waiters;

	FlushBarrier(Duration flushTimeout) {
		LOGGER.debug("New flush barrier [{}]", identityHashCode(this));
		this.flushTimeout = flushTimeout;
	}

	/**
	 * Records the position of the snapshot this driver is loading.
	 * {@link #awaitSubmittedThrough} blocks until {@link #onHasBeenApplied}
	 * promotes it, so a flush cannot mistake a loaded-but-not-yet-applied
	 * snapshot for an applied one.
	 */
	void install(BsonTimestamp loadTime) {
		lock.lock();
		try {
			LOGGER.debug("Installing load time {} [{}]", loadTime, identityHashCode(this));
			this.loadTime = loadTime;
			if (loaded) {
				// onHasBeenApplied already ran: MainDriver.doInitialState calls it
				// before publishFormatDriver, so the load completion arrives before
				// the load time. Promote now rather than waiting for a second call.
				if (submittedThrough == null || loadTime.compareTo(submittedThrough) > 0) {
					submittedThrough = loadTime;
				}
				changed.signalAll();
			}
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Records that the snapshot passed to {@link #install} has been applied
	 * to the local Bosk state.
	 */
	void onHasBeenApplied() {
		lock.lock();
		try {
			if (closed) {
				LOGGER.debug("Closed FlushBarrier ignoring load completion [{}]", identityHashCode(this));
				return;
			}
			loaded = true;
			if (loadTime != null && (submittedThrough == null || loadTime.compareTo(submittedThrough) > 0)) {
				submittedThrough = loadTime;
			}
			LOGGER.debug("Loaded through {} [{}]", submittedThrough, identityHashCode(this));
			changed.signalAll();
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Records that the receiver has submitted every event at or before
	 * {@code submittedThrough}, waking any flush waiting for such a position.
	 */
	void markSubmitted(BsonTimestamp submittedThrough) {
		lock.lock();
		try {
			if (closed) {
				LOGGER.debug("Closed FlushBarrier ignoring position {} [{}]", submittedThrough, identityHashCode(this));
				return;
			}
			if (this.submittedThrough == null || submittedThrough.compareTo(this.submittedThrough) > 0) {
				LOGGER.trace("Submitted through {} [{}]", submittedThrough, identityHashCode(this));
				this.submittedThrough = submittedThrough;
				changed.signalAll();
			}
		} finally {
			lock.unlock();
		}
	}

	/**
	 * @return true if {@link #install} has been called, meaning this driver was
	 * published with a known load position
	 */
	boolean isInstalled() {
		lock.lock();
		try {
			return loadTime != null;
		} finally {
			lock.unlock();
		}
	}

	/**
	 * @return the position through which the receiver has submitted events, or null
	 * if the loaded state has not been applied yet
	 */
	@Nullable BsonTimestamp submittedThrough() {
		lock.lock();
		try {
			return submittedThrough;
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Waits until the loaded snapshot has been applied, then returns the
	 * position through which the receiver has submitted events.
	 */
	BsonTimestamp awaitSubmittedThrough() throws InterruptedException, FlushTimeoutException {
		long deadline = System.nanoTime() + flushTimeout.toNanos();
		lock.lock();
		try {
			while (!loaded || submittedThrough == null) {
				throwIfClosed();
				awaitUntil(deadline, "the loaded state to be applied");
			}
			return submittedThrough;
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Waits until the receiver has submitted every event at or before {@code target}.
	 */
	void awaitThrough(BsonTimestamp target) throws InterruptedException, FlushTimeoutException {
		long deadline = System.nanoTime() + flushTimeout.toNanos();
		lock.lock();
		try {
			while (submittedThrough == null || submittedThrough.compareTo(target) < 0) {
				throwIfClosed();
				awaitUntil(deadline, "submitted cluster time " + target + " (seen: " + submittedThrough + ")");
			}
			LOGGER.debug("Position {} is satisfied by {} [{}]", target, submittedThrough, identityHashCode(this));
		} finally {
			lock.unlock();
		}
	}

	private void awaitUntil(long deadline, String description) throws InterruptedException, FlushTimeoutException {
		long remainingNanos = deadline - System.nanoTime();
		if (remainingNanos <= 0) {
			throw new FlushTimeoutException("Timed out waiting for " + description);
		}
		waiters++;
		try {
			changed.awaitNanos(remainingNanos);
		} finally {
			waiters--;
		}
	}

	private void throwIfClosed() {
		if (closed) {
			throw new DisconnectedException("FlushBarrier was closed while waiting");
		}
	}

	void close() {
		lock.lock();
		try {
			LOGGER.debug("Closing [{}]", identityHashCode(this));
			closed = true;
			changed.signalAll();
		} finally {
			lock.unlock();
		}
	}

	/**
	 * @return the number of threads currently blocked in this barrier
	 */
	int waiterCount() {
		lock.lock();
		try {
			return waiters;
		} finally {
			lock.unlock();
		}
	}

	private static final Logger LOGGER = LoggerFactory.getLogger(FlushBarrier.class);
}
