package works.bosk.drivers.mongo.internal;

import com.mongodb.client.model.changestream.OperationType;

/**
 * A kind of {@link UnprocessableEventException} indicating that the database's
 * {@link Manifest} now describes a different format than the one this driver loaded.
 * <p>
 * This is the expected result of a {@link works.bosk.drivers.mongo.MongoDriver#refurbish refurbish}
 * to a different format, after which the old {@link FormatDriver} no longer understands
 * the collection. Unlike an ordinary unprocessable event,
 * it is not a sign that anything has gone wrong:
 * the {@link ChangeReceiver} simply reloads the state and continues.
 */
class FormatChangedException extends UnprocessableEventException {
	FormatChangedException(String message, OperationType operationType) {
		super(message, operationType);
	}
}
