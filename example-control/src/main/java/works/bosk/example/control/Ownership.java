package works.bosk.example.control;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import works.bosk.Identifier;

/**
 * Chooses an owner for each resource by highest-random-weight hashing, also known as rendezvous
 * hashing: each pair of a resource and a member is hashed to a score, and the member with the
 * highest score owns it.
 *
 * <p>
 * Because the hash is deterministic, every controller that sees the same live set computes the same
 * owner. Ownership is a preference used to avoid duplicate work on the fast path; it is not a veto,
 * because a lagging owner must not be able to stall a resource. The ungated sweep is the repair
 * path.
 */
public final class Ownership {
	private Ownership() {
	}

	public static List<Identifier> rank(Identifier resourceId, Collection<Identifier> liveMembers) {
		List<Identifier> result = new ArrayList<>(liveMembers);
		result.sort((a, b) -> {
			int byScore = Long.compare(score(resourceId, b), score(resourceId, a));
			if (byScore != 0) {
				return byScore;
			}
			return a.toString().compareTo(b.toString());
		});
		return result;
	}

	public static Identifier owner(Identifier resourceId, Collection<Identifier> liveMembers) {
		List<Identifier> ranked = rank(resourceId, liveMembers);
		return ranked.isEmpty() ? null : ranked.getFirst();
	}

	static long score(Identifier resourceId, Identifier member) {
		return mix64(resourceId.toString().hashCode() * 0x9E3779B97F4A7C15L ^ member.toString().hashCode());
	}

	static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
