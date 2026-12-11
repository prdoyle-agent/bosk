package works.bosk.drivers.mongo.internal;

import works.bosk.exceptions.FlushFailureException;

/**
 * A flush found that the collection has been rewritten or reinitialized into
 * something this driver cannot follow. Retrying the flush against the same
 * driver cannot help; the receiver must reload first.
 * <p>
 * It exists so {@link MainDriver#flush} can tell this from a transient database
 * failure: this takes the reload path, while a database failure retries without
 * disconnecting.
 */
class FormatChangedDuringFlushException extends FlushFailureException {
	public FormatChangedDuringFlushException(String message) {
		super(message);
	}

	public FormatChangedDuringFlushException(String message, Throwable cause) {
		super(message, cause);
	}

	public FormatChangedDuringFlushException(Throwable cause) {
		super(cause);
	}
}
