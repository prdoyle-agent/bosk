package works.bosk.example.control;

import java.io.IOException;
import works.bosk.Identifier;

/**
 * The controller-side view of the external service: read the current versioned value, and attempt
 * an idempotent conditional replacement.
 */
public interface ExternalSystem {
	/**
	 * Reads the resource using a plain, possibly lagging read.
	 */
	default VersionedValue get(Identifier resourceId) throws IOException {
		return get(resourceId, false);
	}

	/**
	 * Reads the resource.
	 *
	 * @param fresh whether the read must be preceded by a flush on the serving replica
	 */
	VersionedValue get(Identifier resourceId, boolean fresh) throws IOException;

	/**
	 * Attempts to replace the resource's value if it is still at {@code expectedRevision}.
	 *
	 * @return true if a fresh read after the attempt shows the new value; false if the conditional
	 * write was a no-op, or if another writer changed the resource first
	 */
	boolean put(Identifier resourceId, Identifier expectedRevision, VersionedValue newValue) throws IOException;
}
