package works.bosk.example.control;

import works.bosk.Entity;
import works.bosk.Identifier;

/**
 * One resource managed by the external service.
 */
public record ExternalResource(Identifier id, String value, Identifier revision) implements Entity {
}
