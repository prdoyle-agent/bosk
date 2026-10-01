package works.bosk.drivers.mongo.internal;

import works.bosk.drivers.mongo.MongoDriver;
import works.bosk.drivers.mongo.exceptions.DisconnectedException;

/**
 * A {@link DisconnectedException} indicating that the driver's revision tracking
 * has been disrupted (see {@link RevisionDisruptedException}).
 * Such a disruption can be a symptom of a {@link MongoDriver#refurbish() refurbish} to a different format,
 * for which an immediate reconnection is the best response;
 * and if the disruption has some other cause that a reconnect cannot fix,
 * the reconnect simply fails, which leads to the usual wait-and-retry logic,
 * so there is no risk of a busy loop.
 * <p>
 * This is an internal signal between {@link DisconnectedDriver} and
 * {@link ChangeReceiver}, not part of the public API.
 */
class ImmediateReconnectException extends DisconnectedException {
	public ImmediateReconnectException(RevisionDisruptedException cause) {
		super(cause);
	}
}
