package works.bosk.drivers.mongo.internal;

import works.bosk.drivers.mongo.exceptions.DisconnectedException;

/**
 * A {@link DisconnectedException} indicating that the driver's revision tracking
 * has been disrupted (see {@link RevisionDisruptedException}), so the
 * {@link ChangeReceiver} should reconnect immediately rather than waiting for its
 * next scheduled attempt.
 * <p>
 * The disruption is often a symptom of a refurbish, after which waiting would
 * accomplish nothing; only a reconnect that reloads the state will help. Even when
 * it turns out not to be a refurbish, the reconnect falls back on the usual
 * wait-and-retry logic, so reconnecting now costs nothing.
 * <p>
 * This is an internal signal between {@link DisconnectedDriver} and
 * {@link ChangeReceiver}, not part of the public API.
 */
class ImmediateReconnectException extends DisconnectedException {
	public ImmediateReconnectException(RevisionDisruptedException cause) {
		super(cause);
	}
}
