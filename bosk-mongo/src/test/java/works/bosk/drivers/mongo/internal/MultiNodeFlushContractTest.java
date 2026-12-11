package works.bosk.drivers.mongo.internal;

import com.mongodb.MongoClientSettings;
import com.mongodb.ReadPreference;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.DriverFactory;
import works.bosk.DriverStack;
import works.bosk.Entity;
import works.bosk.Reference;
import works.bosk.drivers.mongo.BsonSerializer;
import works.bosk.drivers.mongo.MongoDriver;
import works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.exceptions.RetryableFlushException;
import works.bosk.exceptions.RetryableUpdateException;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.logback.BoskLogFilter;
import works.bosk.logback.ReplayLogsOnFailure;
import works.bosk.testing.drivers.state.TestEntity;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.slf4j.event.Level.WARN;
import static works.bosk.drivers.mongo.internal.TestParameters.MULTI_NODE_TIMESCALE;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * Runs the flush contract under a step-down every few seconds. A writer thread
 * submits a sequence of absolute values, and flusher threads assert that,
 * whenever a flush returns, the state reflects every value acknowledged before
 * that flush began. A step-down may legitimately make a flush fail with
 * {@link RetryableFlushException}; a successful flush with a missing update, or
 * any other exception, is a bug.
 * <p>
 * The updates are absolute, so a retried write is harmless, and the final flush
 * checks that everything acknowledged by the end is visible.
 * <p>
 * The receiver follows a secondary, which is a supported configuration: a
 * secondary can trail the primary, so the receiver may be behind when the
 * step-down happens. The flush must still report every acknowledged update when
 * it returns.
 */
@InjectFields
@MultiNodeMongo
@ReplayLogsOnFailure
class MultiNodeFlushContractTest extends AbstractMultiNodeMongoDriverTest {

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return TestParameters.multiNodeDriverSettings().map(b -> b.applyDriverSettings(s -> s
			// Elections must settle within a flush's budget often enough to make
			// retries the exception rather than the rule.
			.timescaleMS(MULTI_NODE_TIMESCALE / 2)
		));
	}

	@BeforeEach
	void suppressExpectedWarnings() {
		// The step-downs disconnect the receiver, which is the point of the test.
		suppressLogging(WARN, MainDriver.class, ChangeReceiver.class);
	}

	@Override
	protected <E extends Entity> DriverFactory<E> createDriverFactory(BoskLogFilter.LogController logController, TestInfo testInfo) {
		MongoClientSettings clientSettings = MongoClientSettings
			.builder(service().clientSettings(testInfo))
			.readPreference(ReadPreference.secondaryPreferred())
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

	@Test
	void flushContractSurvivesStepDowns() throws InvalidTypeException, IOException, InterruptedException {
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName(),
			TestEntity.class,
			MultiNodeFlushContractTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		Reference<String> field = bosk.rootReference().then(String.class, TestEntity.Fields.string);
		bosk.driver().flush();

		AtomicLong acknowledged = new AtomicLong();
		AtomicInteger stepDowns = new AtomicInteger();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		AtomicBoolean stop = new AtomicBoolean();
		CountDownLatch stopSignal = new CountDownLatch(1);

		ScheduledExecutorService chaos = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().daemon(true).name("chaos").factory());
		chaos.scheduleAtFixedRate(() -> {
			try {
				multiNodeService.stepDown(STEP_DOWN_SECONDS);
				stepDowns.incrementAndGet();
			} catch (RuntimeException e) {
				// No primary at this instant; the next round will find one.
			}
		}, CHAOS_INTERVAL_MS, CHAOS_INTERVAL_MS, MILLISECONDS);
		chaos.schedule(() -> {
			stop.set(true);
			stopSignal.countDown();
		}, STRESS_DURATION_MS, MILLISECONDS);

		ExecutorService workers = Executors.newFixedThreadPool(1 + FLUSHER_COUNT,
			Thread.ofPlatform().daemon(true).name("stress-", 0).factory());

		workers.submit(() -> {
			long next = 1;
			while (!stop.get()) {
				try {
					bosk.driver().submitReplacement(field, String.valueOf(next));
					acknowledged.set(next);
					next++;
				} catch (RetryableUpdateException e) {
					// An election can fail a submit; the value is absolute, so
					// submitting it again is safe after a short backoff.
					backOffQuietly();
				} catch (Throwable e) {
					if (!stop.get()) {
						failure.compareAndSet(null, e);
						stop.set(true);
					}
				}
			}
		});

		for (int i = 0; i < FLUSHER_COUNT; i++) {
			workers.submit(() -> {
				while (!stop.get()) {
					long before = acknowledged.get();
					try {
						bosk.driver().flush();
						assertVisibleAtLeast(bosk, field, before);
					} catch (RetryableFlushException e) {
						// The election outlasted the flush's budget. That's a
						// permitted outcome; the final flush covers visibility.
					} catch (InterruptedException e) {
						return;
					} catch (Throwable e) {
						if (!stop.get()) {
							failure.compareAndSet(null, e);
							stop.set(true);
						}
					}
				}
			});
		}

		assertTrue(stopSignal.await(STRESS_DURATION_MS + GRACE_MS, MILLISECONDS),
			"The stress run must finish within its budget");
		chaos.shutdownNow();
		workers.shutdownNow();
		assertTrue(workers.awaitTermination(GRACE_MS, MILLISECONDS),
			"The stress threads must stop when asked");

		assertNull(failure.get(), () -> "The stress run failed: " + failure.get());
		assertTrue(stepDowns.get() >= 1, "The test must actually step down the primary");
		assertTrue(acknowledged.get() > 0, "The writer must have submitted updates");
		flushUntilSuccess(bosk);
		assertVisibleAtLeast(bosk, field, acknowledged.get());
	}

	private static TestEntity initialState(Bosk<TestEntity> bosk) throws InvalidTypeException {
		return AbstractMongoDriverTest.initialRoot(bosk).withString("0");
	}

	/**
	 * Reads the field and asserts that it names a later value than the last one
	 * acknowledged before {@code minimum}, if any.
	 */
	private static void assertVisibleAtLeast(Bosk<TestEntity> bosk, Reference<String> field, long minimum) {
		try (var _ = bosk.readSession()) {
			assertTrue(Long.parseLong(field.value()) >= minimum,
				"The state must reflect every update acknowledged before the flush, but showed "
					+ field.value() + " and expected at least " + minimum);
		}
	}

	/**
	 * A step-down can make the first flush attempt fail; keep trying until one
	 * succeeds, so the final visibility check always runs.
	 */
	private static void flushUntilSuccess(Bosk<TestEntity> bosk) throws InterruptedException {
		long deadlineNanos = System.nanoTime() + FINAL_FLUSH_BUDGET_MS * 1_000_000L;
		while (true) {
			try {
				bosk.driver().flush();
				return;
			} catch (RetryableFlushException e) {
				if (System.nanoTime() - deadlineNanos >= 0) {
					throw new AssertionError("The final flush did not succeed within " + FINAL_FLUSH_BUDGET_MS + "ms", e);
				}
				Thread.sleep(retryDelay(e));
			} catch (IOException e) {
				throw new AssertionError("The final flush failed", e);
			}
		}
	}

	private static long retryDelay(RetryableFlushException e) {
		Duration retryAfter = e.retryAfter();
		return Math.min(Math.max(1, retryAfter.toMillis()), FINAL_FLUSH_BUDGET_MS);
	}

	private static void backOffQuietly() {
		try {
			Thread.sleep(WRITER_RETRY_BACKOFF_MS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static final long STRESS_DURATION_MS = 15_000;
	private static final long CHAOS_INTERVAL_MS = 7_000;
	private static final int STEP_DOWN_SECONDS = 5;
	private static final int FLUSHER_COUNT = 2;
	private static final long GRACE_MS = 10_000;
	private static final long WRITER_RETRY_BACKOFF_MS = 50;
	private static final long FINAL_FLUSH_BUDGET_MS = 20_000;
}
