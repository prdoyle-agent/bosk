package works.bosk.drivers.mongo.internal;

import com.mongodb.MongoClientSettings;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.bson.BsonDocument;
import org.bson.BsonValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.DriverFactory;
import works.bosk.DriverStack;
import works.bosk.Entity;
import works.bosk.drivers.mongo.BsonSerializer;
import works.bosk.drivers.mongo.MongoDriver;
import works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.logback.BoskLogFilter;
import works.bosk.logback.ReplayLogsOnFailure;
import works.bosk.testing.drivers.state.TestEntity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * {@code flushTimeout} bounds a whole flush attempt. The epoch reads that open
 * a flush are part of that attempt, so they carry a {@code maxTimeMS} derived
 * from the same deadline; otherwise a slow database could spend the entire
 * budget before the probe and the barrier wait even start.
 */
@InjectFields
@MultiNodeMongo
@ReplayLogsOnFailure
class MultiNodeFlushDeadlineTest extends AbstractMultiNodeMongoDriverTest {
	private final List<Long> epochReadMaxTimes = new CopyOnWriteArrayList<>();

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return TestParameters.multiNodeDriverSettings();
	}

	@Test
	void flushEpochReadsAreBoundedByTheFlushBudget() throws InvalidTypeException, IOException, InterruptedException {
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName(),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());

		epochReadMaxTimes.clear();
		bosk.driver().flush();

		assertFalse(epochReadMaxTimes.isEmpty(),
			"The flush must read the manifest and the root");
		long flushTimeoutMS = 4L * driverSettings.timescaleMS();
		for (long maxTimeMS : epochReadMaxTimes) {
			assertTrue(maxTimeMS > 0 && maxTimeMS <= flushTimeoutMS,
				"Each epoch read must be bounded by the flush budget, but one carried maxTimeMS=" + maxTimeMS);
		}
	}

	@Override
	protected <E extends Entity> DriverFactory<E> createDriverFactory(BoskLogFilter.LogController logController, TestInfo testInfo) {
		CommandListener recorder = new CommandListener() {
			@Override
			public void commandStarted(CommandStartedEvent event) {
				// The command document is backed by a buffer that is only valid
				// during this callback, so extract what we need right away.
				BsonDocument command = event.getCommand();
				if (event.getCommandName().equals("find")) {
					BsonValue maxTimeMS = command.get("maxTimeMS");
					if (maxTimeMS != null && maxTimeMS.isNumber()) {
						epochReadMaxTimes.add(maxTimeMS.asNumber().longValue());
					}
				}
			}
		};
		MongoClientSettings clientSettings = MongoClientSettings
			.builder(service().clientSettings(testInfo))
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
}
