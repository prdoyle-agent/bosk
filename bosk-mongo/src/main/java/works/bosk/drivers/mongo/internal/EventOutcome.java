package works.bosk.drivers.mongo.internal;

import org.bson.BsonTimestamp;
import org.jspecify.annotations.Nullable;

import static java.util.Objects.requireNonNull;

/**
 * What a {@link FormatDriver#onEvent} call did with an event's position: either
 * nothing is ready to be recorded as submitted, or the caller should pass the
 * given cluster time to {@link FormatDriver#markSubmitted}.
 */
public sealed interface EventOutcome permits EventOutcome.None, EventOutcome.SubmittedDownstream {
	/**
	 * Nothing is ready to be recorded: the event was queued in a transaction, or
	 * its position is deferred until no tree is pending.
	 */
	record None() implements EventOutcome { }

	/**
	 * Everything through {@code position} has been submitted downstream.
	 */
	record SubmittedDownstream(BsonTimestamp position) implements EventOutcome {
		public SubmittedDownstream {
			requireNonNull(position);
		}
	}

	static EventOutcome of(@Nullable BsonTimestamp position) {
		return position == null ? new None() : new SubmittedDownstream(position);
	}
}
