package works.bosk.drivers.mongo.internal;

import works.bosk.exceptions.FlushFailureException;

/**
 * A kind of {@link FlushFailureException} indicating that the database collection's
 * epoch does not match the one {@link AbstractFormatDriver} was created for,
 * meaning that the documents it was tracking have been replaced.
 * The state must be reloaded from the database and the {@link ChangeReceiver}
 * reinitialized.
 */
class EpochMismatchException extends FlushFailureException {
	public EpochMismatchException(String message) {
		super(message);
	}
}
