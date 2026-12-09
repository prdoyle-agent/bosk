package works.bosk.example.control;

import java.io.IOException;
import works.bosk.Identifier;

/**
 * The controller-side view of the external service: read the current versioned value, and attempt
 * an idempotent conditional replacement.
 */
public interface ExternalSystem {
	VersionedValue get(Identifier resourceId) throws IOException;

	/**
	 * Attempts to replace the resource's value if it is still at {@code expectedRevision}.
	 *
	 * @return true if a fresh read after the attempt shows the new value; false if the conditional
	 * write was a no-op, or if another writer changed the resource first
	 */
	boolean put(Identifier resourceId, Identifier expectedRevision, VersionedValue newValue) throws IOException;
}
