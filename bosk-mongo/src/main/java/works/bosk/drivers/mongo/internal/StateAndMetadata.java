package works.bosk.drivers.mongo.internal;

import works.bosk.StateTreeNode;

/**
 * The state loaded from (or written to) the database.
 */
public record StateAndMetadata<R extends StateTreeNode>(
	R state
) { }
