package works.bosk.example.control;

import works.bosk.Catalog;
import works.bosk.StateTreeNode;

/**
 * The replicated state of a controller cluster: the desired state of every external resource,
 * and the membership rows from which each replica derives the live set.
 */
public record ControllerState(Catalog<DesiredEntry> desired, Catalog<Member> members) implements StateTreeNode {
}
