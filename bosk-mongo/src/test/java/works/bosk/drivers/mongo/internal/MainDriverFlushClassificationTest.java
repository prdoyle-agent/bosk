package works.bosk.drivers.mongo.internal;

import com.mongodb.MongoTimeoutException;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import works.bosk.drivers.mongo.exceptions.DisconnectedException;
import works.bosk.exceptions.FlushFailureException;
import works.bosk.exceptions.RetryableFlushException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainDriverFlushClassificationTest {
	private static final Duration RETRY_AFTER = Duration.ofSeconds(42);

	@Test
	void flushTimeout_becomesRetryableFlush() {
		FlushTimeoutException e = new FlushTimeoutException("Timed out");
		RetryableFlushException result = assertInstanceOf(RetryableFlushException.class,
			MainDriver.classifyFlushFailure(e, RETRY_AFTER));
		assertEquals(RETRY_AFTER, result.retryAfter());
	}

	@Test
	void flushFailureWithMongoCause_becomesRetryableFlush() {
		FlushFailureException e = new FlushFailureException("Probe failed", new MongoTimeoutException("No primary"));
		RetryableFlushException result = assertInstanceOf(RetryableFlushException.class,
			MainDriver.classifyFlushFailure(e, RETRY_AFTER));
		assertEquals(RETRY_AFTER, result.retryAfter());
	}

	@Test
	void mongoException_becomesRetryableFlush() {
		MongoTimeoutException e = new MongoTimeoutException("No primary");
		RetryableFlushException result = assertInstanceOf(RetryableFlushException.class,
			MainDriver.classifyFlushFailure((RuntimeException) e, RETRY_AFTER));
		assertEquals(RETRY_AFTER, result.retryAfter());
	}

	@Test
	void timeoutNeedsReload() {
		assertTrue(MainDriver.flushNeedsReload(new FlushTimeoutException("Timed out")));
	}

	@Test
	void formatChangeNeedsReload() {
		assertTrue(MainDriver.flushNeedsReload(new FormatChangedDuringFlushException("Format changed")));
	}

	@Test
	void oplogHistoryLostNeedsReload() {
		assertTrue(MainDriver.flushNeedsReload(
			new OplogHistoryLostException("Outside the oplog", new MongoTimeoutException("Aged out"))));
	}

	@Test
	void probeDatabaseFailureDoesNotNeedReload() {
		assertFalse(MainDriver.flushNeedsReload(
			new FlushFailureException("Probe failed", new MongoTimeoutException("No primary"))));
	}

	@Test
	void mongoExceptionDoesNotNeedReload() {
		assertFalse(MainDriver.flushNeedsReload(new MongoTimeoutException("No primary")));
	}

	@Test
	void unexpectedExceptionNeedsReload() {
		assertTrue(MainDriver.flushNeedsReload(new IllegalStateException("Bug")));
	}

	@Test
	void plainFlushFailure_staysFlushFailure() {
		FlushFailureException e = new FlushFailureException("Read failed");
		assertSame(e, MainDriver.classifyFlushFailure(e, RETRY_AFTER));
	}

	@Test
	void retryableFlush_staysRetryableFlush() {
		RetryableFlushException e = new RetryableFlushException("Retry later", RETRY_AFTER);
		assertSame(e, MainDriver.classifyFlushFailure(e, RETRY_AFTER));
	}

	@Test
	void plainIOException_staysIOException() {
		IOException e = new IOException("I/O");
		assertSame(e, MainDriver.classifyFlushFailure(e, RETRY_AFTER));
	}

	@Test
	void disconnectedException_becomesRetryableFlush() {
		DisconnectedException e = new DisconnectedException("Disconnected");
		RetryableFlushException result = assertInstanceOf(RetryableFlushException.class,
			MainDriver.classifyFlushFailure(e, RETRY_AFTER));
		assertEquals(RETRY_AFTER, result.retryAfter());
	}

	@Test
	void immediateReconnect_staysFlushFailure() {
		ImmediateReconnectException e = new ImmediateReconnectException(new IllegalStateException("Disrupted"));
		FlushFailureException result = assertInstanceOf(FlushFailureException.class,
			MainDriver.classifyFlushFailure(e, RETRY_AFTER));
		assertFalse(result instanceof RetryableFlushException,
			"An immediate-reconnect condition must not become a retryable flush");
	}

	@Test
	void otherRuntimeException_becomesFlushFailure() {
		IllegalStateException e = new IllegalStateException("Bug");
		FlushFailureException result = assertInstanceOf(FlushFailureException.class,
			MainDriver.classifyFlushFailure(e, RETRY_AFTER));
		assertFalse(result instanceof RetryableFlushException,
			"A programming error must not become a retryable flush");
	}
}
