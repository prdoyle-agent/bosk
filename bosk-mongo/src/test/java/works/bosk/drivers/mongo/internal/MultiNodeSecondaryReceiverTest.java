package works.bosk.drivers.mongo.internal;

import com.mongodb.MongoClientSettings;
import com.mongodb.ReadPreference;
import com.mongodb.ServerAddress;
import com.mongodb.Tag;
import com.mongodb.TagSet;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.DriverFactory;
import works.bosk.DriverStack;
import works.bosk.Entity;
import works.bosk.Listing;
import works.bosk.ListingReference;
import works.bosk.drivers.mongo.BsonSerializer;
import works.bosk.drivers.mongo.MongoDriver;
import works.bosk.drivers.mongo.MongoDriverSettings;
import works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.logback.BoskLogFilter;
import works.bosk.logback.ReplayLogsOnFailure;
import works.bosk.testing.drivers.state.TestEntity;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static works.bosk.drivers.mongo.internal.MultiNodeMongoService.MEMBER_TAG;
import static works.bosk.drivers.mongo.internal.MultiNodeMongoService.SECONDARY_MEMBER;
import static works.bosk.drivers.mongo.internal.TestParameters.MULTI_NODE_TIMESCALE;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * A receiver is allowed to follow a secondary. That costs flush latency,
 * because the receiver sees a write only once its member has applied it, but it
 * must not cost correctness: the flush waits for the receiver and then reports
 * the write as visible.
 * <p>
 * The receiver's events are delayed, so the flush is observably waiting for it
 * rather than racing it. (A delayed replica is not an option here: MongoDB
 * omits delayed members from {@code hello}, so no replica-set client can select
 * one.)
 */
@InjectFields
@MultiNodeMongo
@ReplayLogsOnFailure
class MultiNodeSecondaryReceiverTest extends AbstractMultiNodeMongoDriverTest {
	private final AtomicReference<ServerAddress> receiverAddress = new AtomicReference<>();

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return TestParameters.multiNodeDriverSettings().map(b -> b.applyDriverSettings(s -> s
			// Room for the flush to outlast the delayed events.
			.timescaleMS(3 * MULTI_NODE_TIMESCALE)
			.testing(MongoDriverSettings.Testing.builder()
				.eventDelayMS(RECEIVER_DELAY_MS)
				.build())));
	}

	@Test
	void flushWaitsForAReceiverFollowingASecondary() throws InvalidTypeException, IOException, InterruptedException {
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName(),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		AbstractMongoDriverTest.Refs refs = bosk.buildReferences(AbstractMongoDriverTest.Refs.class);
		ListingReference<TestEntity> listing = refs.listing();
		Listing<TestEntity> expected = Listing.of(refs.catalog(), AbstractMongoDriverTest.entity123, AbstractMongoDriverTest.entity124);

		assertEquals(multiNodeService.memberAddress(SECONDARY_MEMBER), receiverAddress.get(),
			"The receiver must follow the secondary");
		bosk.driver().flush();

		long start = System.nanoTime();
		bosk.driver().submitReplacement(listing, expected);
		bosk.driver().flush();
		long elapsedMillis = MILLISECONDS.convert(System.nanoTime() - start, NANOSECONDS);

		try (var _ = bosk.readSession()) {
			assertEquals(expected, listing.value(),
				"The update must be visible when the flush returns");
		}
		assertTrue(elapsedMillis >= RECEIVER_DELAY_MS - TIMING_SLACK_MS,
			"The flush must wait for the delayed receiver, but took only " + elapsedMillis + "ms");
		assertTrue(elapsedMillis < 4L * driverSettings.timescaleMS(),
			"The flush must finish on its first attempt, not by timing out and reloading; it took " + elapsedMillis + "ms");
	}

	@Override
	protected <E extends Entity> DriverFactory<E> createDriverFactory(BoskLogFilter.LogController logController, TestInfo testInfo) {
		CommandListener recorder = new CommandListener() {
			@Override
			public void commandStarted(CommandStartedEvent event) {
				// The receiver's stream has only the $changeStream stage; a
				// flush's probe adds a $match after it.
				BsonDocument command = event.getCommand();
				BsonArray pipeline = command.getArray("pipeline", new BsonArray());
				if (pipeline.size() == 1 && pipeline.get(0).asDocument().containsKey("$changeStream")) {
					receiverAddress.compareAndSet(null, event.getConnectionDescription().getServerAddress());
				}
			}
		};
		MongoClientSettings clientSettings = MongoClientSettings
			.builder(service().clientSettings(testInfo))
			.readPreference(ReadPreference.secondary(List.of(
				new TagSet(List.of(new Tag(MEMBER_TAG, String.valueOf(SECONDARY_MEMBER)))))))
			.addCommandListener(recorder)
			.build();
		DriverFactory<E> mongoDriverFactory = (boskInfo, downstream) -> {
			MongoDriver driver = MongoDriver.<E>factory(
				clientSettings,
				driverSettings,
				new BsonSerializer()
			).build(boskInfo, downstream);
			tearDownActions.addFirst(driver::close);
			return driver;
		};
		return DriverStack.of(
			BoskLogFilter.withController(logController),
			mongoDriverFactory
		);
	}

	/**
	 * How long the receiver holds each event before applying it.
	 */
	private static final long RECEIVER_DELAY_MS = 2000;
	/**
	 * Allows for the receiver starting its delay before the flush calls.
	 */
	private static final long TIMING_SLACK_MS = 500;
}
