package works.bosk.drivers.mongo.internal;

import java.util.Optional;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.types.ObjectId;

/**
 * The role a write plays in its transaction, which the writer records in the
 * {@code writeId} field of the document it writes. The receiver reads the role
 * from each change event to find the transaction's final event and to gather
 * the documents written before it.
 */
enum WriteRole {
	/**
	 * The write that changes the transaction's topmost document. It is the
	 * transaction's final event.
	 */
	TOPMOST("top:"),

	/**
	 * A write of a document other than the transaction's topmost one.
	 */
	PART("part:");

	private final String prefix;

	WriteRole(String prefix) {
		this.prefix = prefix;
	}

	/**
	 * A new marker for a write in this role. The receiver only reads the prefix;
	 * the rest of the value just makes each write distinguishable.
	 */
	BsonString newWriteId() {
		return new BsonString(prefix + new ObjectId().toHexString());
	}

	/**
	 * @return the role encoded by {@code writeId}, or empty if {@code writeId}
	 * is absent or is not a marker this driver wrote
	 */
	static Optional<WriteRole> of(BsonValue writeId) {
		if (writeId instanceof BsonString s) {
			for (WriteRole role : values()) {
				if (s.getValue().startsWith(role.prefix)) {
					return Optional.of(role);
				}
			}
		}
		return Optional.empty();
	}

	@Override
	public String toString() {
		return prefix;
	}
}
