package works.bosk.example.control;

import java.util.Collection;
import java.util.List;
import works.bosk.Identifier;

/**
 * A deterministic fallback schedule for repairing resources that the fast path missed.
 *
 * <p>
 * For each resource, candidates are ranked by {@link Ownership}. Round {@code r} has a window
 * {@code min(max, base << r)}. Within a round, candidates take turns in slot order, so every
 * candidate gets a bounded first chance and the whole ladder backs off exponentially between
 * rounds. The same candidate reappears one round later, so its own retry interval grows.
 *
 * <p>
 * A per-attempt jitter keeps candidates from lining up at slot boundaries. The prototype uses the
 * jitter in {@link #attemptDelayMillis} and in {@link #slotAt}; a production scheduler would also
 * add a per-resource phase to decorrelate different resources' rounds.
 */
public final class FallbackSchedule {
	private final long baseWindowMillis;
	private final long maxWindowMillis;

	public FallbackSchedule(long baseWindowMillis, long maxWindowMillis) {
		if (baseWindowMillis <= 0) {
			throw new IllegalArgumentException("baseWindowMillis must be positive");
		}
		if (maxWindowMillis < baseWindowMillis) {
			throw new IllegalArgumentException("maxWindowMillis must be at least baseWindowMillis");
		}
		this.baseWindowMillis = baseWindowMillis;
		this.maxWindowMillis = maxWindowMillis;
	}

	public long baseWindowMillis() {
		return baseWindowMillis;
	}

	public long maxWindowMillis() {
		return maxWindowMillis;
	}

	public long windowMillis(int round) {
		long window = baseWindowMillis;
		for (int i = 0; i < round; i++) {
			if (window >= maxWindowMillis) {
				return maxWindowMillis;
			}
			window = Math.min(maxWindowMillis, window * 2);
		}
		return window;
	}

	public List<Identifier> rank(Identifier resourceId, Collection<Identifier> liveMembers) {
		return Ownership.rank(resourceId, liveMembers);
	}

	public Slot slotAt(Identifier resourceId, Collection<Identifier> liveMembers, long nowMillis) {
		List<Identifier> order = rank(resourceId, liveMembers);
		if (order.isEmpty()) {
			return null;
		}

		long now = Math.max(0, nowMillis);
		long window = baseWindowMillis;
		int round = 0;
		long offset = now;
		while (offset >= window && window < maxWindowMillis) {
			offset -= window;
			window = Math.min(maxWindowMillis, window * 2);
			round++;
		}
		if (window == maxWindowMillis && offset >= window) {
			long fullRounds = offset / window;
			offset %= window;
			round = (int) Math.min(Integer.MAX_VALUE, round + fullRounds);
		}

		long slot = Math.max(1, window / order.size());
		int rank = (int) Math.min(order.size() - 1, offset / slot);
		Identifier member = order.get(rank);
		long roundStart = now - offset;
		long slotStart = roundStart + rank * slot;
		long jitter = jitterMillis(resourceId, member, round, slot);
		return new Slot(round, window, rank, slotStart, slotStart + jitter, member);
	}

	public Identifier currentMember(Identifier resourceId, Collection<Identifier> liveMembers, long nowMillis) {
		Slot slot = slotAt(resourceId, liveMembers, nowMillis);
		return slot == null ? null : slot.member();
	}

	public long attemptDelayMillis(Identifier resourceId, Identifier member, Collection<Identifier> liveMembers, int round) {
		List<Identifier> order = rank(resourceId, liveMembers);
		int rank = order.indexOf(member);
		if (rank < 0) {
			throw new IllegalArgumentException("Member " + member + " is not in the live set");
		}
		long slot = Math.max(1, windowMillis(round) / order.size());
		return rank * slot + jitterMillis(resourceId, member, round, slot);
	}

	public long jitterMillis(Identifier resourceId, Identifier member, int round, long slotMillis) {
		if (slotMillis <= 1) {
			return 0;
		}
		long hash = resourceId.toString().hashCode() * 0x9E3779B97F4A7C15L
			^ member.toString().hashCode()
			^ round * 0xC2B2AE3D27D4EB4FL;
		return Math.floorMod(Ownership.mix64(hash), slotMillis);
	}

	public record Slot(
		int round,
		long windowMillis,
		int rank,
		long slotStartMillis,
		long attemptTimeMillis,
		Identifier member
	) {
	}
}
