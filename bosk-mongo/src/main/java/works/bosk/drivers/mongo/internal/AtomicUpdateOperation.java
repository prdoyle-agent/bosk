package works.bosk.drivers.mongo.internal;

/**
 * An update that first attempts a single logical document write in a
 * retryable-write session.
 * <p>
 * The attempt reports what it did in a {@link Result}. An update that changes
 * nothing is ambiguous: it may have had nothing to do, or it may have missed
 * because the database format changed underneath it. The driver needs to know,
 * so that it can ask the format driver to resolve that ambiguity before
 * reporting the update as a no-op.
 * <p>
 * If the attempt changes nothing and cannot complete without a transaction, it
 * returns a {@link Result.Fallback} that the driver runs once, in a
 * transaction, on the same session.
 * <p>
 * The operation must return a fallback only if the attempt changed nothing.
 * The fallback must re-check its conditions inside the transaction, because
 * another writer may change the database between the attempt and the fallback.
 * <p>
 * The operation must be safe for the client library to retry as a retryable
 * write. In practice this means the attempt must consist of a single database
 * write to a document identified by {@code _id}, with no read-then-write
 * decision that would be invalid on a second attempt.
 */
@FunctionalInterface
non-sealed interface AtomicUpdateOperation extends UpdateOperation {
	Result execute(SessionCollection collection);

	/**
	 * What an atomic attempt did.
	 */
	sealed interface Result {
		/**
		 * The attempt changed the database.
		 */
		static Result changed() {
			return new Changed();
		}

		/**
		 * The attempt left the database unchanged.
		 */
		static Result unchanged() {
			return new Unchanged();
		}

		/**
		 * The attempt changed nothing and needs the given transaction to finish.
		 */
		static Result fallbackTo(TransactionalUpdateOperation operation) {
			return new Fallback(operation);
		}

		record Changed() implements Result { }

		record Unchanged() implements Result { }

		record Fallback(TransactionalUpdateOperation operation) implements Result { }
	}
}
