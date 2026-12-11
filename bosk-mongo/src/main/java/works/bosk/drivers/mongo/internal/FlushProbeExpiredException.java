package works.bosk.drivers.mongo.internal;

import works.bosk.exceptions.FlushFailureException;

/**
 * The flush probe could not start because its position has aged out of the
 * oplog. Retrying against the same barrier cannot succeed; the receiver must
 * reload, which advances its frontier, before a flush can work again.
 */
class FlushProbeExpiredException extends FlushFailureException {
	public FlushProbeExpiredException(String message) {
		super(message);
	}

	public FlushProbeExpiredException(String message, Throwable cause) {
		super(message, cause);
	}

	public FlushProbeExpiredException(Throwable cause) {
		super(cause);
	}
}
