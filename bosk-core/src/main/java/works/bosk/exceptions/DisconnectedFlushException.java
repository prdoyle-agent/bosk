package works.bosk.exceptions;

import java.time.Duration;
import works.bosk.BoskDriver;

import static java.util.Objects.requireNonNull;

/**
 * Indicates that a call to {@link BoskDriver#flush()} failed because the driver was
 * disconnected, or became disconnected while trying to flush, so it could not confirm
 * that the state reflects all prior updates.
 * <p>
 * A caller may retry later. {@link #retryAfter()} is the driver's estimate of how long
 * to wait before trying again; it is a hint, not a promise that a retry will succeed.
 * <p>
 * This is a {@link FlushFailureException} because it is still a failure to flush, but
 * it specifically describes a condition that may resolve once the driver reconnects.
 * Other {@code FlushFailureException}s, such as a malformed database collection, are
 * not necessarily retryable and are not represented by this type.
 */
public class DisconnectedFlushException extends FlushFailureException {
	private final Duration retryAfter;

	public DisconnectedFlushException(String message, Duration retryAfter) {
		super(message);
		this.retryAfter = requireNonNull(retryAfter);
	}

	public DisconnectedFlushException(String message, Throwable cause, Duration retryAfter) {
		super(message, cause);
		this.retryAfter = requireNonNull(retryAfter);
	}

	public DisconnectedFlushException(Throwable cause, Duration retryAfter) {
		super(cause);
		this.retryAfter = requireNonNull(retryAfter);
	}

	/**
	 * @return the driver's estimate of how long to wait before retrying
	 */
	public Duration retryAfter() {
		return retryAfter;
	}
}
