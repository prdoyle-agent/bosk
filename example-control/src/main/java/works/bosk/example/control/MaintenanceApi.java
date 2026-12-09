package works.bosk.example.control;

import java.io.IOException;

/**
 * The external control surface, shaped like the {@code bosk-spring-boot} maintenance endpoints.
 * A real adapter would implement this over HTTP; the prototype implements it in process.
 *
 * <p>
 * A {@code PUT} is a conditional replacement guarded by {@code If-Match}. Like the real
 * maintenance endpoint, it returns {@code 202 Accepted} whether or not the precondition matched, so
 * the caller must re-read to learn the outcome.
 */
public interface MaintenanceApi {
	Response get(String path, boolean noCache) throws IOException;

	Response put(String path, String body, String ifMatch) throws IOException;

	Response delete(String path, String ifMatch) throws IOException;

	record Response(int status, String body, String etag) {
		public static Response ok(String body, String etag) {
			return new Response(200, body, etag);
		}

		public static Response accepted() {
			return new Response(202, "", null);
		}

		public static Response notFound() {
			return new Response(404, "", null);
		}

		public static Response badRequest() {
			return new Response(400, "", null);
		}
	}
}
