package works.bosk.example.control;

import java.io.IOException;
import works.bosk.Bosk;
import works.bosk.CatalogReference;
import works.bosk.Identifier;
import works.bosk.Reference;
import works.bosk.annotations.ReferencePath;
import works.bosk.exceptions.InvalidTypeException;

/**
 * An in-process implementation of the maintenance surface over a Bosk that represents the external
 * service.
 *
 * <p>
 * The resource body is encoded as {@code value|revision}. That stands in for the JSON body a real
 * maintenance endpoint would carry; the important part for the prototype is the conditional-write
 * and ETag semantics, not the encoding.
 */
public final class BoskMaintenanceApi implements MaintenanceApi {
	private static final String RESOURCE_PREFIX = "/resources/";

	private final Bosk<ExternalState> bosk;
	private final Refs refs;

	public interface Refs {
		@ReferencePath("/resources")
		CatalogReference<ExternalResource> resources();

		@ReferencePath("/resources/-id-/revision")
		Reference<Identifier> revision();
	}

	public BoskMaintenanceApi(Bosk<ExternalState> bosk) throws InvalidTypeException {
		this.bosk = bosk;
		this.refs = bosk.buildReferences(Refs.class);
	}

	@Override
	public Response get(String path, boolean noCache) throws IOException {
		Identifier id = resourceId(path);
		if (id == null) {
			return Response.notFound();
		}
		if (noCache) {
			flush();
		}
		try (var _ = bosk.readSession()) {
			ExternalResource resource = refs.resources().then(id).valueIfExists();
			if (resource == null) {
				return Response.notFound();
			}
			return Response.ok(resource.value(), resource.revision().toString());
		}
	}

	@Override
	public Response put(String path, String body, String ifMatch) throws IOException {
		Identifier id = resourceId(path);
		if (id == null) {
			return Response.notFound();
		}
		if (ifMatch == null) {
			return Response.badRequest();
		}

		String[] parts = body.split("\\|", 2);
		if (parts.length != 2) {
			return Response.badRequest();
		}
		Identifier expectedRevision;
		Identifier newRevision;
		try {
			expectedRevision = Identifier.from(ifMatch);
			newRevision = Identifier.from(parts[1]);
		} catch (IllegalArgumentException e) {
			return Response.badRequest();
		}

		try (var _ = bosk.readSession()) {
			if (!refs.resources().then(id).exists()) {
				return Response.notFound();
			}
		}

		bosk.driver().submitConditionalReplacement(
			refs.resources().then(id),
			new ExternalResource(id, parts[0], newRevision),
			refs.revision().boundTo(id),
			expectedRevision
		);
		flush();
		return Response.accepted();
	}

	@Override
	public Response delete(String path, String ifMatch) throws IOException {
		Identifier id = resourceId(path);
		if (id == null) {
			return Response.notFound();
		}
		if (ifMatch == null) {
			return Response.badRequest();
		}
		Identifier expectedRevision;
		try {
			expectedRevision = Identifier.from(ifMatch);
		} catch (IllegalArgumentException e) {
			return Response.badRequest();
		}

		try (var _ = bosk.readSession()) {
			if (!refs.resources().then(id).exists()) {
				return Response.notFound();
			}
		}

		bosk.driver().submitConditionalDeletion(
			refs.resources().then(id),
			refs.revision().boundTo(id),
			expectedRevision
		);
		flush();
		return Response.accepted();
	}

	public Bosk<ExternalState> bosk() {
		return bosk;
	}

	private void flush() throws IOException {
		try {
			bosk.driver().flush();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while flushing the external service", e);
		}
	}

	private static Identifier resourceId(String path) {
		if (path == null || !path.startsWith(RESOURCE_PREFIX)) {
			return null;
		}
		String id = path.substring(RESOURCE_PREFIX.length());
		if (id.isEmpty() || id.contains("/")) {
			return null;
		}
		try {
			return Identifier.from(id);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}
}
