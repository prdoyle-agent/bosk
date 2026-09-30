package works.bosk.drivers.mongo.internal;

import works.bosk.drivers.mongo.exceptions.DisconnectedException;

/**
 * A {@link DisconnectedException} indicating that the driver's revision tracking
 * has been disrupted (see {@link RevisionDisruptedException}), so the
 * {@link ChangeReceiver} should reconnect immediately rather than waiting for its
 * next scheduled attempt.
 * <p>
 * This is an internal signal between {@link DisconnectedDriver} and
 * {@link ChangeReceiver}, not part of the public API.
 */
class ImmediateReconnectException extends DisconnectedException {
	public ImmediateReconnectException(RevisionDisruptedException cause) {
		super(cause);
	}
}
