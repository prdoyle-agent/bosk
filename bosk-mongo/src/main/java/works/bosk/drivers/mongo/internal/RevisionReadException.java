package works.bosk.drivers.mongo.internal;

import works.bosk.exceptions.FlushFailureException;

/**
 * A flush could not read the revision number from the database.
 * <p>
 * The driver treats this as a database-health event: it disconnects, waits for the
 * change stream to recover, and retries the flush. This type lets {@link MainDriver}
 * recognize the condition as a candidate for {@code DisconnectedFlushException}.
 */
class RevisionReadException extends FlushFailureException {
	public RevisionReadException(String message) {
		super(message);
	}

	public RevisionReadException(String message, Throwable cause) {
		super(message, cause);
	}

	public RevisionReadException(Throwable cause) {
		super(cause);
	}
}
