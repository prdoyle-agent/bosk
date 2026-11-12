package works.bosk.drivers.mongo.internal;

import java.util.Optional;

/**
 * An update that first attempts a single logical document write in a
 * retryable-write session.
 * <p>
 * The attempt reports whether it applied a write. An update that applies
 * nothing is ambiguous: it may have had nothing to do, or it may have missed
 * because the database format changed underneath it. The driver needs to know,
 * so that it can ask the format driver to resolve that ambiguity before
 * reporting the update as a no-op; see {@link Result}.
 * <p>
 * If the attempt applies no write and cannot complete without a transaction,
 * it also returns a {@link TransactionalUpdateOperation} that the driver runs
 * once, in a transaction, on the same session.
 * <p>
 * The operation must return a fallback only if the attempt applied no write.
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
	 *
	 * @param applied whether the attempt changed the database
	 * @param fallback present if the attempt applied nothing and the update
	 *                 needs a transaction to complete
	 */
	record Result(boolean applied, Optional<TransactionalUpdateOperation> fallback) {
		/**
		 * The attempt is complete, and {@code applied} says whether it changed
		 * anything.
		 */
		static Result of(boolean applied) {
			return new Result(applied, Optional.empty());
		}

		/**
		 * The attempt applied nothing and needs the given transaction to finish.
		 */
		static Result fallbackTo(TransactionalUpdateOperation fallback) {
			return new Result(false, Optional.of(fallback));
		}
	}
}
