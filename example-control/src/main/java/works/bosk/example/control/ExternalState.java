package works.bosk.example.control;

import works.bosk.Catalog;
import works.bosk.StateTreeNode;

/**
 * The state of the external service that the controllers manage. In a real deployment this would
 * be the service's own Bosk, reached through its maintenance endpoints.
 */
public record ExternalState(Catalog<ExternalResource> resources) implements StateTreeNode {
}
