package works.bosk.example.control;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import works.bosk.Identifier;

/**
 * Fault injection for the network between a controller and the external service.
 *
 * <p>
 * Faults are configured per resource and, for unreachability, per calling controller. The goal is
 * to exercise the failure modes the control model claims to survive: failed reads, failed writes,
 * and a write that lands but whose response never reaches the caller.
 */
public final class FaultPlan {
	private final ExternalSystem delegate;
	private final Set<Identifier> unreachableCallers = ConcurrentHashMap.newKeySet();
	private final Map<Identifier, AtomicInteger> getFailures = new ConcurrentHashMap<>();
	private final Map<Identifier, AtomicInteger> putFailures = new ConcurrentHashMap<>();
	private final Map<Identifier, AtomicInteger> lostResponses = new ConcurrentHashMap<>();
	private final Map<Identifier, AtomicInteger> putAttempts = new ConcurrentHashMap<>();
	private final Map<Identifier, AtomicInteger> putSuccesses = new ConcurrentHashMap<>();

	public FaultPlan(ExternalSystem delegate) {
		this.delegate = delegate;
	}

	public void setUnreachable(Identifier caller, boolean unreachable) {
		if (unreachable) {
			unreachableCallers.add(caller);
		} else {
			unreachableCallers.remove(caller);
		}
	}

	public void failGets(Identifier resourceId, int count) {
		getFailures.put(resourceId, new AtomicInteger(count));
	}

	public void failPuts(Identifier resourceId, int count) {
		putFailures.put(resourceId, new AtomicInteger(count));
	}

	public void loseNextResponses(Identifier resourceId, int count) {
		lostResponses.put(resourceId, new AtomicInteger(count));
	}

	public int putAttempts(Identifier resourceId) {
		AtomicInteger counter = putAttempts.get(resourceId);
		return counter == null ? 0 : counter.get();
	}

	public int putSuccesses(Identifier resourceId) {
		AtomicInteger counter = putSuccesses.get(resourceId);
		return counter == null ? 0 : counter.get();
	}

	public ExternalSystem forCaller(Identifier caller) {
		return new ExternalSystem() {
			@Override
			public VersionedValue get(Identifier resourceId, boolean fresh) throws IOException {
				if (unreachableCallers.contains(caller)) {
					throw new IOException("Controller " + caller + " cannot reach the external service");
				}
				if (consume(getFailures, resourceId)) {
					throw new IOException("Injected GET failure for " + resourceId);
				}
				return delegate.get(resourceId, fresh);
			}

			@Override
			public boolean put(Identifier resourceId, Identifier expectedRevision, VersionedValue newValue) throws IOException {
				putAttempts.computeIfAbsent(resourceId, _ -> new AtomicInteger()).incrementAndGet();
				if (unreachableCallers.contains(caller)) {
					throw new IOException("Controller " + caller + " cannot reach the external service");
				}
				if (consume(putFailures, resourceId)) {
					throw new IOException("Injected PUT failure for " + resourceId);
				}
				boolean applied = delegate.put(resourceId, expectedRevision, newValue);
				if (applied) {
					putSuccesses.computeIfAbsent(resourceId, _ -> new AtomicInteger()).incrementAndGet();
					if (consume(lostResponses, resourceId)) {
						throw new IOException("Injected lost response after " + resourceId + " was updated");
					}
				}
				return applied;
			}
		};
	}

	private static boolean consume(Map<Identifier, AtomicInteger> counters, Identifier resourceId) {
		AtomicInteger counter = counters.get(resourceId);
		return counter != null && counter.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0;
	}
}
