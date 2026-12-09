package works.bosk.example.control;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.Catalog;
import works.bosk.Identifier;
import works.bosk.exceptions.InvalidTypeException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static works.bosk.Identifier.from;

/**
 * Exercises the control model against a Bosk-backed external service.
 *
 * <p>
 * The goal is not just to show convergence. Several tests deliberately document the boundaries of
 * the model, especially the difference between a controller that is ahead and one that is behind.
 */
class ControlLoopTest {
	private static final long MEMBER_TTL_MILLIS = 1_000_000;
	private static final long BASE_WINDOW_MILLIS = 1_000;
	private static final long MAX_WINDOW_MILLIS = 8_000;
	private static final List<Identifier> CONTROLLERS = List.of(from("c1"), from("c2"), from("c3"));
	private static final Identifier RESOURCE_1 = from("r1");
	private static final Identifier RESOURCE_2 = from("r2");
	private static final Identifier RESOURCE_3 = from("r3");

	@Test
	void updateConvergesAndOnlyOwnerWrites() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1, RESOURCE_2));

		fixture.cluster.putDesired(RESOURCE_1, "v1", 1, 0);
		fixture.cluster.runFastPasses();

		assertEquals(new VersionedValue("v1", Revisions.of(1)), fixture.client.get(RESOURCE_1));
		assertEquals(new VersionedValue("initial", Revisions.of(0)), fixture.client.get(RESOURCE_2));
		assertEquals(1, fixture.faults.putAttempts(RESOURCE_1), "Only the owner should attempt the write");
		assertEquals(0, fixture.faults.putAttempts(RESOURCE_2), "An unchanged resource should not be written");
	}

	@Test
	void everyChangedResourceHasExactlyOneWriter() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1, RESOURCE_2, RESOURCE_3));

		fixture.cluster.putDesired(RESOURCE_1, "v1", 1, 0);
		fixture.cluster.putDesired(RESOURCE_2, "v2", 1, 0);
		fixture.cluster.putDesired(RESOURCE_3, "v3", 1, 0);
		fixture.cluster.runFastPasses();

		for (var resource : List.of(RESOURCE_1, RESOURCE_2, RESOURCE_3)) {
			assertEquals(1, fixture.faults.putAttempts(resource), "Exactly one replica should write " + resource);
		}
	}

	@Test
	void laggingControllerCannotRevertAdvancedResource() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1));
		fixture.api.put("/resources/r1", "v2|2", "0");
		assertEquals(new VersionedValue("v2", Revisions.of(2)), fixture.client.get(RESOURCE_1));

		Controller stale = staleController(fixture, new DesiredEntry(RESOURCE_1, "v1", Revisions.of(1)));
		stale.enqueue(RESOURCE_1);
		stale.drain();

		assertEquals(new VersionedValue("v2", Revisions.of(2)), fixture.client.get(RESOURCE_1));
		assertEquals(0, fixture.faults.putAttempts(RESOURCE_1), "A controller behind the resource must not write");
	}

	@Test
	void laggingControllerCanTemporarilyApplyOlderDesiredStateToLaggingResource() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1));
		fixture.cluster.putDesired(RESOURCE_1, "v2", 2, 0);

		Controller stale = staleController(fixture, new DesiredEntry(RESOURCE_1, "v1", Revisions.of(1)));
		stale.enqueue(RESOURCE_1);
		stale.drain();

		assertEquals(new VersionedValue("v1", Revisions.of(1)), fixture.client.get(RESOURCE_1),
			"The stale controller advances a behind resource to an older desired state");

		fixture.cluster.runFastPasses();
		assertEquals(new VersionedValue("v2", Revisions.of(2)), fixture.client.get(RESOURCE_1),
			"A current controller then advances the resource to the latest desired state");
	}

	@Test
	void failedReadDoesNotCauseWrite() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1));
		fixture.faults.failGets(RESOURCE_1, 1);

		fixture.cluster.putDesired(RESOURCE_1, "v1", 1, 0);
		fixture.cluster.runFastPasses();

		assertEquals(new VersionedValue("initial", Revisions.of(0)), fixture.client.get(RESOURCE_1));
		assertEquals(0, fixture.faults.putAttempts(RESOURCE_1), "A failed read is not evidence that a write is needed");

		long retryAt = timeWhen(fixture.schedule, RESOURCE_1, CONTROLLERS, Ownership.owner(RESOURCE_1, CONTROLLERS));
		fixture.cluster.runSweeps(retryAt);
		assertEquals(new VersionedValue("v1", Revisions.of(1)), fixture.client.get(RESOURCE_1));
	}

	@Test
	void failedOwnerFallsBackToAnotherCandidate() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1));
		Identifier owner = Ownership.owner(RESOURCE_1, CONTROLLERS);
		Identifier fallback = CONTROLLERS.stream()
			.filter(id -> !id.equals(owner))
			.findFirst()
			.orElseThrow();
		fixture.faults.setUnreachable(owner, true);

		fixture.cluster.putDesired(RESOURCE_1, "v1", 1, 0);
		fixture.cluster.runFastPasses();
		assertEquals(new VersionedValue("initial", Revisions.of(0)), fixture.client.get(RESOURCE_1));

		long fallbackAt = timeWhen(fixture.schedule, RESOURCE_1, CONTROLLERS, fallback);
		fixture.cluster.runSweeps(fallbackAt);
		assertEquals(new VersionedValue("v1", Revisions.of(1)), fixture.client.get(RESOURCE_1));
	}

	@Test
	void lostResponseAfterApplyConvergesWithoutDuplicateWrite() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1));
		fixture.faults.loseNextResponses(RESOURCE_1, 1);

		fixture.cluster.putDesired(RESOURCE_1, "v1", 1, 0);
		fixture.cluster.runFastPasses();

		assertEquals(new VersionedValue("v1", Revisions.of(1)), fixture.client.get(RESOURCE_1));
		assertEquals(1, fixture.faults.putAttempts(RESOURCE_1));
		assertEquals(1, fixture.faults.putSuccesses(RESOURCE_1));

		long later = timeWhen(fixture.schedule, RESOURCE_1, CONTROLLERS, Ownership.owner(RESOURCE_1, CONTROLLERS));
		fixture.cluster.runSweeps(later);
		assertEquals(1, fixture.faults.putAttempts(RESOURCE_1), "A current resource must not be written again");
	}

	@Test
	void conditionalPutReturnsAcceptedEvenWhenPreconditionFails() throws InvalidTypeException, IOException {
		Fixture fixture = fixture(List.of(RESOURCE_1));
		assertEquals(202, fixture.api.put("/resources/r1", "v1|1", "0").status());
		assertEquals(202, fixture.api.put("/resources/r1", "v2|2", "0").status());
		assertEquals(new VersionedValue("v1", Revisions.of(1)), fixture.client.get(RESOURCE_1),
			"The second write was a silent no-op");
	}

	@Test
	void updateEnqueuesOnlyTheChangedResource() throws InvalidTypeException {
		Fixture fixture = fixture(List.of(RESOURCE_1, RESOURCE_2, RESOURCE_3));
		fixture.cluster.runFastPasses();

		fixture.cluster.putDesired(RESOURCE_1, "v1", 1, 0);

		for (Controller controller : fixture.cluster.controllers()) {
			assertEquals(Set.of(RESOURCE_1), controller.pendingResources(),
				"Each replica should enqueue only the resource whose desired state changed");
		}
	}

	@Test
	void staleDesiredPutDoesNotRegressDesiredState() throws InvalidTypeException {
		Fixture fixture = fixture(List.of(RESOURCE_1));

		assertTrue(fixture.cluster.putDesired(RESOURCE_1, "v2", 2, 0));
		assertFalse(fixture.cluster.putDesired(RESOURCE_1, "v1", 1, 2),
			"An older desired revision must be rejected");
		assertEquals(new DesiredEntry(RESOURCE_1, "v2", Revisions.of(2)), desired(fixture.cluster, RESOURCE_1));

		assertFalse(fixture.cluster.putDesired(RESOURCE_1, "v3", 3, 1),
			"A stale expected revision must be rejected");
		assertEquals(new DesiredEntry(RESOURCE_1, "v2", Revisions.of(2)), desired(fixture.cluster, RESOURCE_1));

		assertTrue(fixture.cluster.putDesired(RESOURCE_1, "v3", 3, 2));
		assertEquals(new DesiredEntry(RESOURCE_1, "v3", Revisions.of(3)), desired(fixture.cluster, RESOURCE_1));
	}

	@Test
	void thirdAttemptUsesFreshRead() throws InvalidTypeException {
		Identifier controllerId = from("solo");
		Bosk<ControllerState> bosk = new Bosk<>(
			"solo-controller",
			ControllerState.class,
			_ -> new ControllerState(
				Catalog.of(new DesiredEntry(RESOURCE_1, "v1", Revisions.of(1))),
				Catalog.of(new Member(controllerId, 0))
			),
			BoskConfig.simple()
		);
		RecordingExternalSystem external = new RecordingExternalSystem();
		Controller controller = new Controller(
			bosk,
			external,
			controllerId,
			new FallbackSchedule(BASE_WINDOW_MILLIS, MAX_WINDOW_MILLIS),
			() -> 0,
			MEMBER_TTL_MILLIS
		);

		for (int i = 0; i < 3; i++) {
			controller.enqueue(RESOURCE_1);
			controller.drain();
		}

		assertEquals(List.of(false, false, true), external.freshFlags);
		assertEquals(3, external.putCalls);
	}

	@Test
	void fallbackScheduleRotatesCandidatesAndBacksOff() {
		FallbackSchedule schedule = new FallbackSchedule(900, 3600);
		Identifier resource = from("r1");
		List<Identifier> order = schedule.rank(resource, CONTROLLERS);

		FallbackSchedule.Slot first = schedule.slotAt(resource, CONTROLLERS, 0);
		assertNotNull(first);
		assertEquals(order.getFirst(), first.member());
		assertEquals(0, first.round());
		assertEquals(900, first.windowMillis());

		FallbackSchedule.Slot second = schedule.slotAt(resource, CONTROLLERS, 400);
		assertNotNull(second);
		assertEquals(order.get(1), second.member());
		assertEquals(1, second.rank());
		assertTrue(second.attemptTimeMillis() >= second.slotStartMillis());
		assertTrue(second.attemptTimeMillis() < second.slotStartMillis() + second.windowMillis() / CONTROLLERS.size());

		FallbackSchedule.Slot nextRound = schedule.slotAt(resource, CONTROLLERS, 900);
		assertNotNull(nextRound);
		assertEquals(order.getFirst(), nextRound.member());
		assertEquals(1, nextRound.round());
		assertEquals(1800, nextRound.windowMillis());

		assertEquals(3600, schedule.windowMillis(2));
		assertEquals(3600, schedule.windowMillis(10));

		long d0 = schedule.attemptDelayMillis(resource, order.get(0), CONTROLLERS, 0);
		long d1 = schedule.attemptDelayMillis(resource, order.get(1), CONTROLLERS, 0);
		long d2 = schedule.attemptDelayMillis(resource, order.get(2), CONTROLLERS, 0);
		assertTrue(d0 < d1);
		assertTrue(d1 < d2);
	}

	private static Fixture fixture(List<Identifier> resources) throws InvalidTypeException {
		Catalog<ExternalResource> initialResources = Catalog.of(resources.stream()
			.map(id -> new ExternalResource(id, "initial", Revisions.of(0)))
			.toList());
		Bosk<ExternalState> externalBosk = new Bosk<>(
			"external",
			ExternalState.class,
			_ -> new ExternalState(initialResources),
			BoskConfig.simple()
		);

		BoskMaintenanceApi api = new BoskMaintenanceApi(externalBosk);
		MaintenanceClient client = new MaintenanceClient(api);
		FaultPlan faults = new FaultPlan(client);
		FallbackSchedule schedule = new FallbackSchedule(BASE_WINDOW_MILLIS, MAX_WINDOW_MILLIS);
		List<DesiredEntry> initialDesired = resources.stream()
			.map(id -> new DesiredEntry(id, "initial", Revisions.of(0)))
			.toList();
		ControllerCluster cluster = new ControllerCluster(
			CONTROLLERS,
			initialDesired,
			faults,
			schedule,
			() -> 0,
			MEMBER_TTL_MILLIS
		);
		return new Fixture(api, client, faults, schedule, cluster);
	}

	private static Controller staleController(Fixture fixture, DesiredEntry desired) throws InvalidTypeException {
		Identifier staleId = from("stale");
		Bosk<ControllerState> bosk = new Bosk<>(
			"stale-controller",
			ControllerState.class,
			_ -> new ControllerState(
				Catalog.of(desired),
				Catalog.of(new Member(staleId, 0))
			),
			BoskConfig.simple()
		);
		return new Controller(
			bosk,
			fixture.faults.forCaller(staleId),
			staleId,
			fixture.schedule,
			() -> 0,
			MEMBER_TTL_MILLIS
		);
	}

	private static DesiredEntry desired(ControllerCluster cluster, Identifier resourceId) {
		try (var _ = cluster.primary().bosk().readSession()) {
			return cluster.primary().refs().desired().then(resourceId).value();
		}
	}

	private static long timeWhen(FallbackSchedule schedule, Identifier resource, List<Identifier> live, Identifier member) {
		for (long now = 0; now < 100_000; now++) {
			FallbackSchedule.Slot slot = schedule.slotAt(resource, live, now);
			if (slot != null && slot.member().equals(member) && now >= slot.attemptTimeMillis()) {
				return now;
			}
		}
		throw new AssertionError("No schedule slot found for " + member);
	}

	private record Fixture(
		BoskMaintenanceApi api,
		MaintenanceClient client,
		FaultPlan faults,
		FallbackSchedule schedule,
		ControllerCluster cluster
	) {
	}

	private static final class RecordingExternalSystem implements ExternalSystem {
		final List<Boolean> freshFlags = new ArrayList<>();
		int putCalls;

		@Override
		public VersionedValue get(Identifier resourceId, boolean fresh) {
			freshFlags.add(fresh);
			return new VersionedValue("initial", Revisions.of(0));
		}

		@Override
		public boolean put(Identifier resourceId, Identifier expectedRevision, VersionedValue newValue) {
			putCalls++;
			return false;
		}
	}
}
