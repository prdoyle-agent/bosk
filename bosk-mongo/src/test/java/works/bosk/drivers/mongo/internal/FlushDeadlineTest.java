package works.bosk.drivers.mongo.internal;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.bson.BsonDocument;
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

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static works.bosk.drivers.mongo.internal.TestParameters.SHORT_TIMESCALE;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * The epoch reads are part of the flush's deadline. A read that outlasts the
 * deadline must end the attempt there rather than earn a fresh budget for the
 * probe: the timeout takes the reload path, and the retried flush succeeds.
 * <p>
 * Before the deadline covered these reads, the held read would simply delay the
 * flush; no reload would happen.
 */
@InjectFields
@ReplayLogsOnFailure
class FlushDeadlineTest extends AbstractMongoDriverTest {
	private final AtomicInteger receiverConnections = new AtomicInteger();
	private final AtomicBoolean holdManifestRead = new AtomicBoolean();
	private final CountDownLatch manifestReadStarted = new CountDownLatch(1);
	private final CountDownLatch releaseManifestRead = new CountDownLatch(1);

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return Stream.of(new ParameterSet(
			"FlushDeadlineTest",
			MongoDriverSettings.builder()
				.preferredDatabaseFormat(MongoDriverSettings.DatabaseFormat.SEQUOIA)
				.timescaleMS(SHORT_TIMESCALE)
				.database("FlushDeadlineTest")));
	}

	@Test
	void epochReadThatOutlastsTheDeadlineTakesTheReloadPath() throws InvalidTypeException, IOException, InterruptedException {
		MainDriver.setProbes(TestProbes.noop()
			.withListenerFactory(listener -> new ForwardingChangeListener(listener) {
				@Override
				public void onConnectionSucceeded() throws UnrecognizedFormatException, InterruptedException, IOException, InitialStateException, TimeoutException, FailedMongoClientSessionException, InvalidCollectionContentsException {
					receiverConnections.incrementAndGet();
					super.onConnectionSucceeded();
				}
			})
			.withFindInterceptor((filter, options, cursor) -> {
				if (holdManifestRead.get()
					&& filter instanceof BsonDocument document
					&& MainDriver.MANIFEST_ID.equals(document.get("_id"))) {
					manifestReadStarted.countDown();
					awaitQuietly(releaseManifestRead);
				}
				return cursor;
			}));
		Bosk<TestEntity> bosk;
		try {
			bosk = new Bosk<>(
				boskName(),
				TestEntity.class,
				AbstractMongoDriverTest::initialState,
				BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		} finally {
			MainDriver.resetProbes();
		}
		int connectionsBefore = receiverConnections.get();
		holdManifestRead.set(true);

		AtomicReference<Throwable> flushFailure = new AtomicReference<>();
		Thread flusher = Thread.ofPlatform().daemon(true).name("test-flush").start(() -> {
			try {
				bosk.driver().flush();
			} catch (Throwable e) {
				flushFailure.set(e);
			}
		});
		assertTrue(manifestReadStarted.await(10, SECONDS),
			"The flush must read the manifest");
		// Deliberately let the flush's budget expire while the read is held.
		Thread.sleep(2L * 4 * SHORT_TIMESCALE);
		releaseManifestRead.countDown();

		flusher.join(20_000);
		assertFalse(flusher.isAlive(), "The flush must finish after the read is released");
		assertNull(flushFailure.get(), () -> "The flush must succeed on its retry: " + flushFailure.get());
		assertTrue(receiverConnections.get() > connectionsBefore,
			"An epoch read that outlasts the deadline must take the reload path");
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
