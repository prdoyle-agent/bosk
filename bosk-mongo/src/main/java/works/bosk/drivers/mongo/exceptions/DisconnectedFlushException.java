package works.bosk.drivers.mongo.exceptions;

import java.time.Duration;
import works.bosk.exceptions.FlushBackoffException;

/**
 * A {@link FlushBackoffException} indicating that the Mongo driver was disconnected,
 * or became disconnected while flushing, so it could not confirm that the state
 * reflects all prior updates.
 * <p>
 * The driver has already attempted recovery. A later request may succeed;
 * {@link #retryAfter()} is the driver's estimate of when that might be.
 */
public class DisconnectedFlushException extends FlushBackoffException {
	public DisconnectedFlushException(String message, Duration retryAfter) {
		super(message, retryAfter);
	}

	public DisconnectedFlushException(String message, Throwable cause, Duration retryAfter) {
		super(message, cause, retryAfter);
	}

	public DisconnectedFlushException(Throwable cause, Duration retryAfter) {
		super(cause, retryAfter);
	}
}
