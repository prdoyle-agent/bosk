package works.bosk.drivers.mongo.internal;

import works.bosk.drivers.mongo.exceptions.DisconnectedException;

/**
 * A {@link DisconnectedException} indicating that the driver's revision tracking
 * has been disrupted (see {@link RevisionDisruptedException}). Such a disruption can
 * be a symptom of a refurbish, which leaves the driver's cached revision numbers
 * stale and can only be repaired by reloading the database state; a reconnect is what
 * triggers that reload, so the {@link ChangeReceiver} should try one right away rather
 * than waiting for its next scheduled attempt. If the disruption has some other cause
 * that a reconnect cannot fix, the reconnect simply fails and is handled by the usual
 * wait-and-retry logic, so there is no risk of a busy loop.
 * <p>
 * This is an internal signal between {@link DisconnectedDriver} and
 * {@link ChangeReceiver}, not part of the public API.
 */
class ImmediateReconnectException extends DisconnectedException {
	public ImmediateReconnectException(RevisionDisruptedException cause) {
		super(cause);
	}
}
