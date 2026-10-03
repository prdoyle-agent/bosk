package works.bosk.drivers.mongo.internal;

import java.io.IOException;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.drivers.mongo.MongoDriverSettings;
import works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.logback.ReplayLogsOnFailure;
import works.bosk.testing.drivers.state.TestEntity;

import static ch.qos.logback.classic.Level.ERROR;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static works.bosk.drivers.mongo.internal.MongoService.FailureMode.PARTITION;
import static works.bosk.drivers.mongo.internal.TestParameters.SHORT_TIMESCALE;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * Tests the driver's behaviour during a network partition: packets stop flowing in
 * both directions but the connections are not closed, so the driver gets no error
 * from the socket and must notice the outage some other way.
 */
@InjectFields
@ReplayLogsOnFailure
public class SilentPartitionTest extends AbstractMongoDriverTest {
	ErrorRecordingChangeListener.ErrorRecorder errorRecorder;

	@BeforeEach
	void setupErrorRecording() {
		errorRecorder = new ErrorRecordingChangeListener.ErrorRecorder();
		MainDriver.setProbes(TestProbes.noop()
			.withListenerFactory(downstream -> new ErrorRecordingChangeListener(errorRecorder, downstream)));
	}

	@AfterEach
	void resetErrorRecording() {
		MainDriver.resetProbes();
	}

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return TestParameters.driverSettings(
			Stream.of(MongoDriverSettings.DatabaseFormat.SEQUOIA),
			Stream.of(TestParameters.EventTiming.NORMAL)
		).map(b -> b.applyDriverSettings(s -> s
			.timescaleMS(SHORT_TIMESCALE)
		));
	}

	@Test
	@DisruptsMongoProxy
	void partition_isDetectedAndRecovers() throws InvalidTypeException, InterruptedException, IOException {
		// Detecting the partition is expected, so quiet the reconnect warning.
		setLogging(ERROR, ChangeReceiver.class, MainDriver.class);

		Bosk<TestEntity> bosk = new Bosk<>(
			boskName("partitioned"),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		bosk.driver().flush();

		mongoService.disruptConnection(PARTITION);
		tearDownActions.add(() -> mongoService.restoreConnection(PARTITION));

		assertTrue(awaitDisconnection(Duration.ofSeconds(20)),
			"The driver must notice that its connection has gone silent; " + errorRecorder);

		mongoService.restoreConnection(PARTITION);

		TestEntity updated = initialRoot(bosk).withString("after partition");
		bosk.driver().submitReplacement(bosk.rootReference(), updated);
		bosk.driver().flush();
		TestEntity actual;
		try (var _ = bosk.readSession()) {
			actual = bosk.rootReference().value();
		}
		assertEquals(updated, actual, "The driver must accept updates again after the partition heals");
	}

	private boolean awaitDisconnection(Duration budget) throws InterruptedException {
		long deadline = System.nanoTime() + budget.toNanos();
		while (errorRecorder.disconnections.isEmpty() && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		return !errorRecorder.disconnections.isEmpty();
	}
}
