package works.bosk.example.control;

import works.bosk.Entity;
import works.bosk.Identifier;

/**
 * The desired state of one external resource. This is the setpoint the controllers converge on.
 */
public record DesiredEntry(Identifier id, String value, Identifier revision) implements Entity {
}
