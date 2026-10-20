package works.bosk.drivers.mongo.internal;

import works.bosk.exceptions.FlushFailureException;

/**
 * A flush timed out waiting for a revision to be applied.
 * <p>
 * The driver treats this as a database-health event: it disconnects, waits for the
 * change stream to recover, and retries the flush. This type lets {@link MainDriver}
 * recognize the condition as a candidate for {@link works.bosk.exceptions.RetryableFlushException}.
 */
class FlushTimeoutException extends FlushFailureException {
	public FlushTimeoutException(String message) {
		super(message);
	}

	public FlushTimeoutException(String message, Throwable cause) {
		super(message, cause);
	}

	public FlushTimeoutException(Throwable cause) {
		super(cause);
	}
}
