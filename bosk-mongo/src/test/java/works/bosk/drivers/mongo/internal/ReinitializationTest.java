package works.bosk.drivers.mongo.internal;

import com.mongodb.client.MongoCollection;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.bson.BsonDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.drivers.mongo.MongoDriver;
import works.bosk.drivers.mongo.MongoDriverSettings;
import works.bosk.drivers.mongo.PandoFormat;
import works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.libtesting.BlockingGate;
import works.bosk.testing.drivers.state.TestEntity;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.slf4j.event.Level.WARN;
import static works.bosk.drivers.mongo.internal.TestParameters.SHORT_TIMESCALE;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * Tests the behaviour of a bosk whose database collection is deleted and re-initialized
 * with different content by a different process while the bosk is still running.
 * The bosk must detect that the collection has been deleted and recreated,
 * even if the new collection would otherwise look like the old one.
 */
@InjectFields
public class ReinitializationTest extends AbstractMongoDriverTest {

	@BeforeEach
	void overrideLogging() {
		// This test deliberately provokes disconnections, so log errors only
		suppressLogging(WARN, MainDriver.class, ChangeReceiver.class);
	}

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return TestParameters.driverSettings(
			Stream.of(
				MongoDriverSettings.DatabaseFormat.SEQUOIA,
				PandoFormat.oneBigDocument(),
				PandoFormat.withGraftPoints("/catalog", "/sideTable")
			),
			Stream.of(TestParameters.EventTiming.NORMAL)
		).map(b -> b.applyDriverSettings(s -> s
			.timescaleMS(SHORT_TIMESCALE)
		));
	}

	@Test
	void collectionDeletedAndReinitialized_flushLoadsNewState() throws InterruptedException, IOException {
		LOGGER.debug("Initialize the database to a 'before' state");
		TestEntity beforeState = initializeDatabase("before reinitialization");

		AtomicBoolean holdNextEvent = new AtomicBoolean();
		BlockingGate eventGate = new BlockingGate("the reinitialized collection's change event");
		CountDownLatch flushWaitingToReload = new CountDownLatch(1);
		MainDriver.setProbes(TestProbes.noop()
			.withBeforeEventProcessing(() -> {
				if (holdNextEvent.compareAndSet(true, false)) {
					eventGate.signal();
					eventGate.awaitRelease(Duration.ofSeconds(60));
				}
			})
			.withPrePublicationWaitAction(flushWaitingToReload::countDown));
		Bosk<TestEntity> bosk;
		try {
			bosk = new Bosk<>(
				boskName(getClass().getSimpleName()),
				TestEntity.class,
				AbstractMongoDriverTest::initialState,
				BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		} finally {
			MainDriver.resetProbes();
		}

		try (var _ = bosk.readSession()) {
			assertEquals(beforeState, bosk.rootReference().value());
		}

		// An operator deletes the whole collection (documents and manifest) and someone
		// reinitializes it with different content. Hold the receiver's first event so
		// the flush, rather than event processing, is what detects the new collection.
		LOGGER.debug("Delete the collection and manifest, then reinitialize with different content");
		try {
			holdNextEvent.set(true);
			MongoCollection<BsonDocument> collection = mongoService.client()
				.getDatabase(driverSettings.database())
				.getCollection(driverSettings.collection(), BsonDocument.class);
			collection.drop();
			TestEntity afterState = initializeDatabase("after reinitialization");
			eventGate.awaitSignal(Duration.ofSeconds(30));

			// A flush must detect the new epoch, reload, and load the new state.
			LOGGER.debug("Flush the bosk and check that it loads the new state");
			AtomicReference<Throwable> flushFailure = new AtomicReference<>();
			Thread flusher = Thread.ofPlatform().daemon(true).name("test-flush").start(() -> {
				try {
					bosk.driver().flush();
				} catch (Throwable e) {
					flushFailure.set(e);
				}
			});
			assertTrue(flushWaitingToReload.await(30, SECONDS),
				"flush must detect the reinitialized collection and wait to reload");
			eventGate.release();
			flusher.join(60_000);
			assertFalse(flusher.isAlive(), "flush must finish once the receiver reloads");
			assertNull(flushFailure.get(), () -> "flush must succeed after reloading: " + flushFailure.get());

			try (var _ = bosk.readSession()) {
				assertEquals(afterState, bosk.rootReference().value(),
					"flush must load the state of the reinitialized collection");
			}
		} finally {
			eventGate.release();
		}
	}

	private TestEntity initializeDatabase(String distinctiveString) {
		try {
			AtomicReference<MongoDriver> driverRef = new AtomicReference<>();
			Bosk<TestEntity> prepBosk = new Bosk<>(
				boskName("Prep " + getClass().getSimpleName()),
				TestEntity.class,
				bosk -> initialState(bosk).withString(distinctiveString),
				BoskConfig.<TestEntity>builder().driverFactory((b, d) -> {
					var mongoDriver = (MongoDriver) driverFactory.build(b, d);
					driverRef.set(mongoDriver);
					return mongoDriver;
				}).build());
			var driver = driverRef.get();
			driver.flush();
			driver.close();

			return initialRoot(prepBosk).withString(distinctiveString);
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	private static final Logger LOGGER = LoggerFactory.getLogger(ReinitializationTest.class);
}
