package works.bosk.example.control;

import works.bosk.Identifier;

/**
 * Revision tokens are opaque {@link Identifier}s, but the reconciliation fence needs to compare
 * them for order. The prototype generates them from a monotonically increasing integer, so a
 * numeric comparison recovers the intended order.
 *
 * <p>
 * This is a deliberate simplification. A production binding would want either an ordered revision
 * type or a store-side ordered conditional write ("apply iff incoming revision is greater than
 * stored"), which the design notes flag as an open question.
 */
public final class Revisions {
	private Revisions() {
	}

	public static Identifier of(long value) {
		return Identifier.from(Long.toString(value));
	}

	public static int compare(Identifier a, Identifier b) {
		return Long.compare(Long.parseLong(a.toString()), Long.parseLong(b.toString()));
	}
}
