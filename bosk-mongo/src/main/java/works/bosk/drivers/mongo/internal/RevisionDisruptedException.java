package works.bosk.drivers.mongo.internal;

import works.bosk.exceptions.FlushFailureException;

/**
 * A kind of {@link FlushFailureException} indicating that the driver's revision
 * tracking has been disrupted. There are two ways this can happen:
 * <ul>
 *     <li>
 *         the {@link Formatter.DocumentFields#revision revision} field has become
 *         unreliable, for example if it has disappeared; or
 *     </li>
 *     <li>
 *         the collection's {@link Formatter.DocumentFields#epoch epoch} has changed,
 *         rendering revision numbers incomparable.
 *     </li>
 * </ul>
 * Either way, the {@link FlushLock} can no longer be trusted,
 * so the driver must reconnect and reload the state from the database.
 * <p>
 * These disruptions are only ever detected by {@link AbstractFormatDriver#flush},
 * the only driver method that reads the revision number.
 * Consequently, a reconnect cannot encounter one of these,
 * so it is safe to reconnect immediately rather than waiting before retrying.
 */
abstract class RevisionDisruptedException extends FlushFailureException {
	public RevisionDisruptedException(String message) {
		super(message);
	}

	public RevisionDisruptedException(String message, Throwable cause) {
		super(message, cause);
	}

	public RevisionDisruptedException(Throwable cause) {
		super(cause);
	}
}
