package works.bosk.drivers.mongo.internal;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.Listing;
import works.bosk.ListingReference;
import works.bosk.drivers.mongo.MongoDriverSettings;
import works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.logback.ReplayLogsOnFailure;
import works.bosk.testing.drivers.state.TestEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.slf4j.event.Level.WARN;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * A step-down during a flush must not surface as an exception. The flush
 * already runs under the driver's one-retry policy: the failed attempt
 * disconnects, the receiver reloads from the new primary, and the retry waits
 * for the state loaded there.
 * <p>
 * The receiver delays each event, so the update submitted before the step-down
 * cannot be visible when the step-down happens. That makes the flush's wait
 * observable rather than a race the test might win by accident.
 */
@InjectFields
@MultiNodeMongo
@ReplayLogsOnFailure
class MultiNodeFailoverTest extends AbstractMultiNodeMongoDriverTest {

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return TestParameters.multiNodeDriverSettings().map(b -> b.applyDriverSettings(s -> s
			.testing(MongoDriverSettings.Testing.builder()
				.eventDelayMS(EVENT_DELAY_MS)
				.build())));
	}

	@BeforeEach
	void suppressExpectedWarnings() {
		// The step-down disconnects the receiver, which is the point of the test.
		suppressLogging(WARN, MainDriver.class, ChangeReceiver.class);
	}

	@Test
	void flushInProgressSurvivesPrimaryStepDown() throws InvalidTypeException, IOException, InterruptedException {
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName(),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		AbstractMongoDriverTest.Refs refs = bosk.buildReferences(AbstractMongoDriverTest.Refs.class);
		ListingReference<TestEntity> listing = refs.listing();
		Listing<TestEntity> expected = Listing.of(refs.catalog(), AbstractMongoDriverTest.entity123, AbstractMongoDriverTest.entity124);

		flushUntilSuccess(bosk, INITIAL_FLUSH_BUDGET_MS);
		bosk.driver().submitReplacement(listing, expected);

		AtomicReference<Throwable> flushFailure = new AtomicReference<>();
		Thread flusher = Thread.ofPlatform().name("test-flush").start(() -> {
			try {
				bosk.driver().flush();
			} catch (Throwable e) {
				flushFailure.set(e);
			}
		});

		// The receiver holds the update for a couple of seconds, so the flush
		// cannot have finished by now; it is waiting for the barrier to advance.
		Thread.sleep(FLUSH_SETTLE_MS);
		assertTrue(flusher.isAlive(), "The flush must still be waiting for the delayed update");

		multiNodeService.stepDown(STEP_DOWN_SECONDS);

		flusher.join(FLUSH_JOIN_TIMEOUT_MS);
		assertFalse(flusher.isAlive(), "The flush must finish once the new primary is elected");
		assertNull(flushFailure.get(), "The step-down must not fail the flush");

		try (var _ = bosk.readSession()) {
			assertEquals(expected, listing.value(),
				"The update acknowledged before the step-down must be visible when the flush returns");
		}
	}

	/**
	 * Long enough that the receiver cannot submit the update before the
	 * step-down, and short enough that the flush still completes well within
	 * its budget.
	 */
	private static final long EVENT_DELAY_MS = 2000;
	private static final long FLUSH_SETTLE_MS = 500;
	private static final int STEP_DOWN_SECONDS = 5;
	private static final long FLUSH_JOIN_TIMEOUT_MS = 45_000;

	private static final long INITIAL_FLUSH_BUDGET_MS = 20_000;
}
