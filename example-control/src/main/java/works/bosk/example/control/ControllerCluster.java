package works.bosk.example.control;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.Catalog;
import works.bosk.Identifier;
import works.bosk.drivers.ReplicaSet;
import works.bosk.exceptions.InvalidTypeException;

/**
 * An in-JVM controller replica set. All replicas receive every desired-state update through the
 * {@link ReplicaSet}; each replica's hook enqueues the affected resources, and ownership determines
 * which replica performs the external write.
 */
public final class ControllerCluster {
	private final List<Controller> controllers;
	private final Controller primary;

	public ControllerCluster(
		List<Identifier> memberIds,
		List<DesiredEntry> initialDesired,
		FaultPlan faults,
		FallbackSchedule schedule,
		LongSupplier clockMillis,
		long memberTtlMillis
	) throws InvalidTypeException {
		if (memberIds.isEmpty()) {
			throw new IllegalArgumentException("At least one controller is required");
		}

		Catalog<DesiredEntry> desired = Catalog.of(initialDesired);
		Catalog<Member> members = Catalog.of(memberIds.stream()
			.map(id -> new Member(id, 0))
			.toList());

		ReplicaSet<ControllerState> replicaSet = new ReplicaSet<>();
		BoskConfig<ControllerState> config = BoskConfig.<ControllerState>builder()
			.driverFactory(replicaSet.driverFactory())
			.build();

		List<Controller> result = new ArrayList<>();
		for (Identifier memberId : memberIds) {
			Bosk<ControllerState> bosk = new Bosk<>(
				memberId + "-controller",
				ControllerState.class,
				_ -> new ControllerState(desired, members),
				config
			);
			Controller controller = new Controller(
				bosk,
				faults.forCaller(memberId),
				memberId,
				schedule,
				clockMillis,
				memberTtlMillis
			);
			bosk.hookRegistrar().registerHook(
				"enqueue desired change",
				controller.refs().desiredEntry(),
				ref -> {
					DesiredEntry entry = ref.valueIfExists();
					if (entry != null) {
						controller.enqueue(entry.id());
					}
				}
			);
			result.add(controller);
		}
		this.controllers = List.copyOf(result);
		this.primary = result.getFirst();
	}

	public List<Controller> controllers() {
		return controllers;
	}

	public Controller primary() {
		return primary;
	}

	/**
	 * Simulates the controller's HTTP PUT: submit a new desired state, which broadcasts to every
	 * replica and triggers every replica's hook.
	 *
	 * <p>
	 * The ingress enforces forward-only desired revisions and a conditional replacement on the
	 * revision the client last saw. Without the forward-only check, an out-of-order or stale HTTP
	 * request could regress the desired state; without the conditional replacement, concurrent
	 * requests could race.
	 *
	 * @return true if the request passed the forward-only and precondition checks
	 */
	public boolean putDesired(Identifier resourceId, String value, long revision, long expectedRevision) {
		DesiredEntry current;
		try (var _ = primary.bosk().readSession()) {
			current = primary.refs().desired().then(resourceId).valueIfExists();
		}
		if (current == null) {
			return false;
		}

		Identifier newRevision = Revisions.of(revision);
		Identifier expected = Revisions.of(expectedRevision);
		if (Revisions.compare(newRevision, current.revision()) <= 0) {
			return false;
		}
		if (Revisions.compare(current.revision(), expected) != 0) {
			return false;
		}

		DesiredEntry entry = new DesiredEntry(resourceId, value, newRevision);
		primary.bosk().driver().submitConditionalReplacement(
			primary.refs().desired().then(resourceId),
			entry,
			primary.refs().desiredRevision().boundTo(resourceId),
			expected
		);
		return true;
	}

	public void runFastPasses() {
		controllers.forEach(Controller::drain);
	}

	public void runSweeps(long nowMillis) {
		controllers.forEach(controller -> controller.sweep(nowMillis));
	}
}
