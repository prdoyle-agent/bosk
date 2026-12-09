package works.bosk.example.control;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import works.bosk.Bosk;
import works.bosk.CatalogReference;
import works.bosk.Identifier;
import works.bosk.Reference;
import works.bosk.annotations.ReferencePath;
import works.bosk.exceptions.InvalidTypeException;

/**
 * One controller replica.
 *
 * <p>
 * The hook side only enqueues resource ids; it performs no external I/O. {@link #drain()} is the
 * fast pass: it handles the resources this replica owns according to {@link Ownership}.
 * {@link #sweep(long)} is the fallback: it repairs whichever resource's {@link FallbackSchedule}
 * slot belongs to this replica.
 *
 * <p>
 * Both paths are read-driven and forward-only. The controller reads the external resource, compares
 * its revision with the desired revision, and issues a conditional replacement only if the resource
 * is behind. A failed read is an unknown, not evidence that the resource needs a write, so it backs
 * off rather than repairing.
 */
public final class Controller {
	private final Bosk<ControllerState> bosk;
	private final Refs refs;
	private final ExternalSystem external;
	private final Identifier instanceId;
	private final FallbackSchedule schedule;
	private final LongSupplier clockMillis;
	private final long memberTtlMillis;
	private final WorkQueue workQueue = new WorkQueue();
	private final Map<Identifier, AtomicInteger> failedAttempts = new ConcurrentHashMap<>();

	public interface Refs {
		@ReferencePath("/desired")
		CatalogReference<DesiredEntry> desired();

		@ReferencePath("/desired/-id-")
		Reference<DesiredEntry> desiredEntry();

		@ReferencePath("/desired/-id-/revision")
		Reference<Identifier> desiredRevision();

		@ReferencePath("/members")
		CatalogReference<Member> members();
	}

	public Controller(
		Bosk<ControllerState> bosk,
		ExternalSystem external,
		Identifier instanceId,
		FallbackSchedule schedule,
		LongSupplier clockMillis,
		long memberTtlMillis
	) throws InvalidTypeException {
		this.bosk = bosk;
		this.refs = bosk.buildReferences(Refs.class);
		this.external = external;
		this.instanceId = instanceId;
		this.schedule = schedule;
		this.clockMillis = clockMillis;
		this.memberTtlMillis = memberTtlMillis;
	}

	public Identifier instanceId() {
		return instanceId;
	}

	public Refs refs() {
		return refs;
	}

	public Bosk<ControllerState> bosk() {
		return bosk;
	}

	public void enqueue(Identifier resourceId) {
		workQueue.add(resourceId);
	}

	public void enqueueAll(Collection<Identifier> resourceIds) {
		workQueue.addAll(resourceIds);
	}

	/**
	 * @return the resources currently waiting for a fast pass, for tests and diagnostics
	 */
	public Set<Identifier> pendingResources() {
		return workQueue.pending();
	}

	/**
	 * Drains the work queued by the hook, handling only the resources this replica owns.
	 */
	public void drain() {
		Identifier resourceId;
		while ((resourceId = workQueue.poll()) != null) {
			DesiredEntry desired;
			List<Identifier> live;
			try (var _ = bosk.readSession()) {
				desired = refs.desired().then(resourceId).valueIfExists();
				live = liveMembers();
			}
			if (desired == null) {
				continue;
			}
			if (instanceId.equals(Ownership.owner(resourceId, live))) {
				reconcile(desired);
			}
		}
	}

	/**
	 * Runs the fallback for the resources whose schedule slot belongs to this replica.
	 */
	public void sweep(long nowMillis) {
		List<DesiredEntry> desired;
		List<Identifier> live;
		try (var _ = bosk.readSession()) {
			desired = refs.desired().value().asCollection().stream().toList();
			live = liveMembers();
		}
		for (DesiredEntry entry : desired) {
			FallbackSchedule.Slot slot = schedule.slotAt(entry.id(), live, nowMillis);
			if (slot != null
				&& instanceId.equals(slot.member())
				&& nowMillis >= slot.attemptTimeMillis()) {
				reconcile(entry);
			}
		}
	}

	private void reconcile(DesiredEntry desired) {
		boolean freshRead = failureCount(desired.id()) >= FRESH_READ_AFTER_FAILURES;
		VersionedValue current;
		try {
			current = external.get(desired.id(), freshRead);
		} catch (IOException e) {
			// A failed observation is not evidence that a write is needed.
			recordFailure(desired.id());
			return;
		}
		if (Revisions.compare(current.revision(), desired.revision()) >= 0) {
			clearFailures(desired.id());
			return;
		}
		try {
			if (external.put(desired.id(), current.revision(), new VersionedValue(desired.value(), desired.revision()))) {
				clearFailures(desired.id());
			} else {
				recordFailure(desired.id());
			}
		} catch (IOException e) {
			// The next fast pass or sweep will retry.
			recordFailure(desired.id());
		}
	}

	private int failureCount(Identifier resourceId) {
		AtomicInteger counter = failedAttempts.get(resourceId);
		return counter == null ? 0 : counter.get();
	}

	private void recordFailure(Identifier resourceId) {
		failedAttempts.computeIfAbsent(resourceId, _ -> new AtomicInteger()).incrementAndGet();
	}

	private void clearFailures(Identifier resourceId) {
		failedAttempts.remove(resourceId);
	}

	private List<Identifier> liveMembers() {
		long now = clockMillis.getAsLong();
		return refs.members().value().stream()
			.filter(member -> now - member.lastHeartbeatMillis() < memberTtlMillis)
			.map(Member::id)
			.toList();
	}

	/**
	 * After this many failed attempts, the next read is a get-with-flush. Two plain attempts keep
	 * normal operation flush-free; the third escapes a persistently stale read view.
	 */
	private static final int FRESH_READ_AFTER_FAILURES = 2;

	private static final class WorkQueue {
		private final Queue<Identifier> queue = new ConcurrentLinkedQueue<>();
		private final Set<Identifier> pending = ConcurrentHashMap.newKeySet();

		void add(Identifier resourceId) {
			if (pending.add(resourceId)) {
				queue.add(resourceId);
			}
		}

		void addAll(Collection<Identifier> resourceIds) {
			resourceIds.forEach(this::add);
		}

		Set<Identifier> pending() {
			return Set.copyOf(pending);
		}

		Identifier poll() {
			Identifier resourceId = queue.poll();
			if (resourceId != null) {
				pending.remove(resourceId);
			}
			return resourceId;
		}
	}
}
