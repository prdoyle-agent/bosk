package works.bosk.exceptions;

import java.time.Duration;
import works.bosk.BoskDriver;

import static java.util.Objects.requireNonNull;

/**
 * Indicates that a call to {@link BoskDriver#flush()} failed because the driver
 * could not currently confirm that the state reflects all prior updates, and the
 * caller should back off before trying again.
 * <p>
 * {@link #retryAfter()} is the driver's estimate of how long to wait before
 * retrying; it is a hint, not a promise that a retry will succeed.
 * <p>
 * This is a {@link FlushFailureException} because it is still a failure to flush,
 * but it is specifically the kind where waiting may help. Drivers with a more
 * specific condition can throw a subtype of this exception.
 */
public class FlushBackoffException extends FlushFailureException {
	private final Duration retryAfter;

	public FlushBackoffException(String message, Duration retryAfter) {
		super(message);
		this.retryAfter = requireNonNull(retryAfter);
	}

	public FlushBackoffException(String message, Throwable cause, Duration retryAfter) {
		super(message, cause);
		this.retryAfter = requireNonNull(retryAfter);
	}

	public FlushBackoffException(Throwable cause, Duration retryAfter) {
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
