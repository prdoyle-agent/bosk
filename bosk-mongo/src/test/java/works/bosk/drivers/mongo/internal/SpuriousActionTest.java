package works.bosk.drivers.mongo.internal;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.stream.Stream;
import org.bson.BsonString;
import org.bson.Document;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.Reference;
import works.bosk.drivers.BufferingDriver;
import works.bosk.drivers.mongo.MongoDriverSettings;
import works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.logback.ReplayLogsOnFailure;
import works.bosk.testing.drivers.state.TestEntity;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static works.bosk.testing.BoskTestUtils.boskName;


/**
 * Tests that the driver takes no spurious actions: it emits no errors while
 * idle, flushes nothing before it is told to, and ignores changes to unrelated
 * databases, collections, and documents.
 */
@InjectFields
@ReplayLogsOnFailure
public class SpuriousActionTest extends AbstractMongoDriverTest {
	ErrorRecordingChangeListener.ErrorRecorder errorRecorder;

	@BeforeEach
	void setupErrorRecording() {
		errorRecorder = new ErrorRecordingChangeListener.ErrorRecorder();
		MainDriver.setProbes(TestProbes.noop()
			.withListenerFactory(downstream -> new ErrorRecordingChangeListener(errorRecorder, downstream))
			.withFailOnDisruption());
	}

	@AfterEach
	void resetErrorRecording() {
		MainDriver.resetProbes();
	}

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return TestParameters.standardDriverSettings();
	}

	@Test
	void quiescent_noErrors() throws InvalidTypeException, InterruptedException, IOException {
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName("quiescent"),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		errorRecorder.assertAllClear("after initialization");

		// Use an observed update as a fence: any spurious action before it
		// completes would have been recorded by the error listener.
		Reference<String> stringRef = bosk.rootReference().then(String.class, "string");
		TestEntity expected = initialRoot(bosk).withString("after fence");
		CountDownLatch updateApplied = new CountDownLatch(1);
		bosk.hookRegistrar().registerHook("updateApplied", bosk.rootReference(), ref -> {
			if (expected.equals(ref.value())) {
				updateApplied.countDown();
			}
		});
		bosk.driver().submitReplacement(stringRef, "after fence");
		assertTrue(updateApplied.await(30, SECONDS), "The update must be applied to the bosk");
		errorRecorder.assertAllClear("after an update");
	}

	@Test
	void noPrematureFlush() throws InvalidTypeException, InterruptedException, IOException {
		// Set up MongoDriver writing to a modified BufferingDriver that lets us
		// have tight control over all the comings and goings from MongoDriver.
		BlockingQueue<Reference<?>> replacementsSeen = new LinkedBlockingDeque<>();
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName(),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory((b, d) -> driverFactory.build(b, new BufferingDriver(d, b.context()) {
				@Override
				public <T> void submitReplacement(Reference<T> target, T newValue) {
					super.submitReplacement(target, newValue);
					replacementsSeen.add(target);
				}
			})).build());

		Reference<String> stringRef = bosk.rootReference().then(String.class, TestEntity.Fields.string);

		// Make a change. Wait for the resulting change to reach downstream so
		// the assertion below checks that it is buffered rather than merely
		// not delivered yet.
		replacementsSeen.clear();
		bosk.driver().submitReplacement(stringRef, "changed");
		Reference<?> updatedRef = replacementsSeen.poll(30, SECONDS);
		assertNotNull(updatedRef, "MongoDriver should have forwarded the change to downstream");

		try (var _ = bosk.readSession()) {
			TestEntity expected = initialRoot(bosk);
			TestEntity actual = bosk.rootReference().value();
			assertEquals(expected, actual, "MongoDriver should not have called downstream.flush() yet");
		}

		bosk.driver().flush();

		try (var _ = bosk.readSession()) {
			TestEntity expected = initialRoot(bosk).withString("changed");
			TestEntity actual = bosk.rootReference().value();
			assertEquals(expected, actual, "MongoDriver.flush() should reliably update the bosk");
		}

		errorRecorder.assertAllClear("after test");
	}

	@Test
	void unrelatedDatabase_ignored() throws InvalidTypeException, IOException, InterruptedException {
		tearDownActions.addFirst(mongoService.client().getDatabase("unrelated")::drop);
		doUnrelatedChangeTest("unrelated", driverSettings.collection(), plausibleRootDocumentID().getValue());
	}

	@Test
	void unrelatedCollection_ignored() throws InvalidTypeException, IOException, InterruptedException {
		doUnrelatedChangeTest(driverSettings.database(), "unrelated", plausibleRootDocumentID().getValue());
	}

	@Test
	void unrelatedDoc_ignored() throws InvalidTypeException, IOException, InterruptedException {
		doUnrelatedChangeTest(driverSettings.database(), driverSettings.collection(), "unrelated");
	}

	private void doUnrelatedChangeTest(String databaseName, String collection, String docID) throws IOException, InterruptedException, InvalidTypeException {
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName(),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		int connectionsBefore = errorRecorder.connectionSuccessCount;

		MongoCollection<Document> counterfeitCollection = mongoService.client()
			.getDatabase(databaseName)
			.getCollection(collection);

		// Make a realistic-looking doc to try to fool the driver
		MongoCollection<Document> actualCollection = mongoService.client()
			.getDatabase(driverSettings.database())
			.getCollection(driverSettings.collection());
		Document doc;
		try (MongoCursor<Document> cursor = actualCollection.find().limit(1).cursor()) {
			doc = cursor.next();
		}
		doc.put("_id", docID);
		doc.get("state", Document.class).put("string", "counterfeit");
		counterfeitCollection.insertOne(doc);

		bosk.driver().flush();
		assertEquals(connectionsBefore, errorRecorder.connectionSuccessCount,
			"Ignoring an unrelated event must not force a reconnect");
		TestEntity expected = initialRoot(bosk);
		try (var _ = bosk.readSession()) {
			TestEntity actual = bosk.rootReference().value();
			assertEquals(expected, actual);
		}

		errorRecorder.assertAllClear("after test");
	}

	@NonNull
	private BsonString plausibleRootDocumentID() {
		return (MongoDriverSettings.DatabaseFormat.SEQUOIA == driverSettings.preferredDatabaseFormat())
			? SequoiaFormatDriver.DOCUMENT_ID
			: new BsonString("|"); // Not every PANDO mode uses this, but hey, it's plausible
	}


	private static final Logger LOGGER = LoggerFactory.getLogger(SpuriousActionTest.class);
}
