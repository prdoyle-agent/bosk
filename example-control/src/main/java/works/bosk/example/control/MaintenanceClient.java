package works.bosk.example.control;

import java.io.IOException;
import works.bosk.Identifier;

/**
 * Adapts the maintenance-shaped {@link MaintenanceApi} to the controller's {@link ExternalSystem}
 * contract.
 *
 * <p>
 * A {@code PUT} returns {@code 202 Accepted} whether or not its precondition matched, so the client
 * confirms with a fresh read. That is the "submit, flush, then read" idiom from the design notes.
 * If the confirmation read fails, the outcome is unknown and the caller should back off rather than
 * assume success.
 */
public final class MaintenanceClient implements ExternalSystem {
	private static final String BASE_PATH = "/resources";

	private final MaintenanceApi api;

	public MaintenanceClient(MaintenanceApi api) {
		this.api = api;
	}

	@Override
	public VersionedValue get(Identifier resourceId, boolean fresh) throws IOException {
		MaintenanceApi.Response response = api.get(path(resourceId), fresh);
		if (response.status() != 200) {
			throw new IOException("GET " + path(resourceId) + " returned " + response.status());
		}
		if (response.etag() == null) {
			throw new IOException("GET " + path(resourceId) + " returned no ETag");
		}
		return new VersionedValue(response.body(), Identifier.from(response.etag()));
	}

	@Override
	public boolean put(Identifier resourceId, Identifier expectedRevision, VersionedValue newValue) throws IOException {
		String body = newValue.value() + "|" + newValue.revision();
		MaintenanceApi.Response response = api.put(path(resourceId), body, expectedRevision.toString());
		if (response.status() != 202) {
			throw new IOException("PUT " + path(resourceId) + " returned " + response.status());
		}
		return get(resourceId).equals(newValue);
	}

	private static String path(Identifier resourceId) {
		return BASE_PATH + "/" + resourceId;
	}
}
