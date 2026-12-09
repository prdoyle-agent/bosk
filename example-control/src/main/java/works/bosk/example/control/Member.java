package works.bosk.example.control;

import works.bosk.Entity;
import works.bosk.Identifier;

/**
 * One controller replica, and the time at which it last recorded a heartbeat.
 */
public record Member(Identifier id, long lastHeartbeatMillis) implements Entity {
}
