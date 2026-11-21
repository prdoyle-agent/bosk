package works.bosk.drivers.mongo.internal;

import com.mongodb.client.model.changestream.ChangeStreamDocument;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bson.BsonDocument;
import org.bson.BsonInt64;
import org.jspecify.annotations.Nullable;

import static java.util.Objects.requireNonNull;

/**
 * De-interlaces change stream events associated with different transactions.
 */
class Demultiplexer {
	private final Map<TransactionID, List<ChangeStreamDocument<BsonDocument>>> transactionsInProgress = new ConcurrentHashMap<>();

	public void add(ChangeStreamDocument<BsonDocument> event) {
		TransactionID key = TransactionID.from(requireNonNull(event));
		transactionsInProgress
			.computeIfAbsent(key, _ -> new ArrayList<>())
			.add(event);
	}

	/**
	 * Returns a list of the change stream documents from the same transaction as {@code finalEvent}.
	 * Clears those events from the internal state so the same event is never returned twice.
	 * Can be called multiple times for the same transaction.
	 *
	 * @return the events in the order they were added.
	 */
	public List<ChangeStreamDocument<BsonDocument>> pop(ChangeStreamDocument<BsonDocument> finalEvent) {
		return transactionsInProgress.remove(TransactionID.from(finalEvent));
	}

	/**
	 * @return true if any transaction has state changes queued
	 */
	public boolean hasQueuedEvents() {
		return transactionsInProgress.values().stream().anyMatch(events -> !events.isEmpty());
	}

	/**
	 * @return the last queued event of a transaction that has not yet received
	 * its final event, or null if every queued transaction is complete. A
	 * non-null result means that transaction can only be completed by an event
	 * that has not arrived.
	 */
	@Nullable ChangeStreamDocument<BsonDocument> lastEventOfUnfinishedTransaction() {
		return transactionsInProgress.values().stream()
			.filter(events -> !events.isEmpty())
			.map(List::getLast)
			.findFirst()
			.orElse(null);
	}

	private record TransactionID(BsonDocument lsid, BsonInt64 txnNumber) {
		private TransactionID {
			requireNonNull(lsid);
			requireNonNull(txnNumber);
		}

		public static TransactionID from(ChangeStreamDocument<?> event) {
			return new TransactionID(event.getLsid(), event.getTxnNumber());
		}
	}
}
