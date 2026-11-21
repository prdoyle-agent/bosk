package works.bosk.drivers.mongo.internal;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.changestream.ChangeStreamDocument;
import com.mongodb.client.model.changestream.OperationType;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.bson.BsonDocument;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import works.bosk.Bosk;
import works.bosk.BoskConfig;
import works.bosk.Catalog;
import works.bosk.Reference;
import works.bosk.drivers.mongo.MongoDriverSettings;
import works.bosk.drivers.mongo.PandoFormat;
import works.bosk.drivers.mongo.internal.BsonFormatter.DocumentFields;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.junit.InjectFields;
import works.bosk.junit.InjectorMethod;
import works.bosk.logback.ReplayLogsOnFailure;
import works.bosk.testing.drivers.state.TestEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static works.bosk.drivers.mongo.internal.AbstractFormatDriver.PART_WRITE_ID_PREFIX;
import static works.bosk.drivers.mongo.internal.AbstractFormatDriver.TOPMOST_WRITE_ID_PREFIX;
import static works.bosk.drivers.mongo.internal.TestParameters.LONG_TIMESCALE;
import static works.bosk.drivers.mongo.internal.TestParameters.ParameterSet;
import static works.bosk.testing.BoskTestUtils.boskName;

/**
 * The {@code writeId} roles are what the receiver uses to assemble transactions,
 * so check them directly: exactly one {@code top:} per transaction, a fresh
 * {@code part:} for an unchanged sub-part, and a reconnect for a malformed role.
 */
@ReplayLogsOnFailure
@InjectFields
class WriteIdProtocolTest extends AbstractMongoDriverTest {

	@InjectorMethod
	static Stream<ParameterSet> parameterSets() {
		return Stream.of(new ParameterSet(
			"WriteIdProtocolTest",
			MongoDriverSettings.builder()
				.preferredDatabaseFormat(PandoFormat.withGraftPoints("/catalog", "/sideTable"))
				.timescaleMS(LONG_TIMESCALE)
				.database("WriteIdProtocolTest")));
	}

	private final List<ChangeStreamDocument<BsonDocument>> events = new CopyOnWriteArrayList<>();
	private final List<Throwable> disconnections = new CopyOnWriteArrayList<>();

	@AfterEach
	void resetProbes() {
		MainDriver.resetProbes();
	}

	@Test
	void oneTopWritePerTransaction() throws Exception {
		Bosk<TestEntity> bosk = newRecordingBosk();
		Refs refs = bosk.buildReferences(Refs.class);
		events.clear();

		bosk.driver().submitReplacement(refs.catalog(), Catalog.of(
			TestEntity.empty(entity123, refs.childCatalog(entity123)).withString("first"),
			TestEntity.empty(entity124, refs.childCatalog(entity124)).withString("second")));
		bosk.driver().flush();

		List<String> roles = events.stream()
			.map(WriteIdProtocolTest::roleOf)
			.filter(role -> role != null)
			.toList();
		assertEquals(1, roles.stream().filter(role -> role.startsWith(TOPMOST_WRITE_ID_PREFIX)).count(),
			"Exactly one topmost write per transaction: " + describe(events));
		assertTrue(roles.stream().anyMatch(role -> role.startsWith(PART_WRITE_ID_PREFIX)),
			"Sub-part writes must carry part: markers: " + describe(events));
		assertTrue(roles.getLast().startsWith(TOPMOST_WRITE_ID_PREFIX),
			"The topmost write must be the last marker in the transaction: " + describe(events));
	}

	@Test
	void unchangedSubPartStillProducesAnEvent() throws Exception {
		Bosk<TestEntity> bosk = newRecordingBosk();
		Refs refs = bosk.buildReferences(Refs.class);
		Catalog<TestEntity> current;
		try (var _ = bosk.readSession()) {
			current = refs.catalog().value();
		}
		events.clear();

		bosk.driver().submitReplacement(refs.catalog(), current);
		bosk.driver().flush();

		assertTrue(events.stream().anyMatch(event ->
				event.getOperationType() == OperationType.REPLACE
					&& "|catalog|123".equals(documentIdOf(event))
					&& roleStartsWith(event, PART_WRITE_ID_PREFIX)),
			"An unchanged sub-part must still produce a fresh part: event: " + describe(events));
	}

	@Test
	void diagnosticsGoOnTopmostDocumentNotRoot() throws Exception {
		Bosk<TestEntity> bosk = newRecordingBosk();
		Refs refs = bosk.buildReferences(Refs.class);

		try (var _ = bosk.context().withAttribute("test", "sub-document")) {
			bosk.driver().submitReplacement(
				refs.catalog().then(entity123).then(String.class, "string"), "changed");
		}
		bosk.driver().flush();

		assertEquals("sub-document", diagnosticsOf(stateDocument("|catalog|123")),
			"The topmost document must carry the transaction's diagnostics");
		assertNull(diagnosticsOf(stateDocument("|")),
			"The root must not carry diagnostics for a sub-document update");
	}

	@Test
	void partMarkedUpdate_reconnectsAndReloads() throws Exception {
		Bosk<TestEntity> bosk = newRecordingBosk();

		try (var session = mongoService.client().startSession()) {
			session.startTransaction();
			collection().updateOne(session, rootDocumentsFilter(),
				new BsonDocument("$set", new BsonDocument()
					.append("state.string", new BsonString("part-marked update"))
					.append(DocumentFields.writeId.name(),
						new BsonString(PART_WRITE_ID_PREFIX + new ObjectId().toHexString()))));
			session.commitTransaction();
		}

		assertEventually(
			() -> disconnections.stream().anyMatch(t -> String.valueOf(t).contains("A sub-part write must be a REPLACE")),
			"A malformed writeId role must disconnect the receiver: " + disconnections);
		assertEventually(
			() -> "part-marked update".equals(rootString(bosk)),
			"The reconnect must reload the operator's edit");
	}

	private Bosk<TestEntity> newRecordingBosk() throws InvalidTypeException, IOException, InterruptedException {
		MainDriver.setProbes(TestProbes.noop().withListenerFactory(downstream ->
			new ForwardingChangeListener(downstream) {
				@Override
				public void onEvent(ChangeStreamDocument<BsonDocument> event) throws UnprocessableEventException, FormatChangedException {
					events.add(event);
					super.onEvent(event);
				}

				@Override
				public void onDisconnect(Throwable e) {
					disconnections.add(e);
					super.onDisconnect(e);
				}
			}));
		Bosk<TestEntity> bosk = new Bosk<>(
			boskName(),
			TestEntity.class,
			AbstractMongoDriverTest::initialState,
			BoskConfig.<TestEntity>builder().driverFactory(driverFactory).build());
		bosk.driver().flush();
		events.clear();
		disconnections.clear();
		return bosk;
	}

	private MongoCollection<BsonDocument> collection() {
		return mongoService.client()
			.getDatabase(driverSettings.database())
			.getCollection(driverSettings.collection(), BsonDocument.class);
	}

	private BsonDocument stateDocument(String id) {
		try (var cursor = collection().find(new BsonDocument("_id", new BsonString(id))).cursor()) {
			return cursor.next();
		}
	}

	private static String diagnosticsOf(BsonDocument document) {
		BsonDocument diagnostics = document.getDocument(DocumentFields.diagnostics.name(), null);
		if (diagnostics == null) {
			return null;
		}
		BsonDocument attributes = diagnostics.getDocument("attributes", null);
		if (attributes == null) {
			return null;
		}
		BsonString value = attributes.getString("test", null);
		return value == null ? null : value.getValue();
	}

	private static String rootString(Bosk<TestEntity> bosk) {
		try (var _ = bosk.readSession()) {
			Reference<String> rootString = bosk.rootReference().then(String.class, "string");
			return rootString.value();
		} catch (InvalidTypeException e) {
			throw new AssertionError(e);
		}
	}

	private static void assertEventually(BooleanSupplier condition, String description) throws InterruptedException {
		long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
		while (System.nanoTime() < deadline) {
			if (condition.getAsBoolean()) {
				return;
			}
			Thread.sleep(10);
		}
		assertTrue(condition.getAsBoolean(), description);
	}

	private static @Nullable String roleOf(ChangeStreamDocument<BsonDocument> event) {
		BsonValue value = switch (event.getOperationType()) {
			case UPDATE -> event.getUpdateDescription() == null
				? null
				: event.getUpdateDescription().getUpdatedFields().get(DocumentFields.writeId.name());
			case INSERT, REPLACE -> event.getFullDocument() == null
				? null
				: event.getFullDocument().get(DocumentFields.writeId.name());
			default -> null;
		};
		return value instanceof BsonString s ? s.getValue() : null;
	}

	private static boolean roleStartsWith(ChangeStreamDocument<BsonDocument> event, String prefix) {
		String role = roleOf(event);
		return role != null && role.startsWith(prefix);
	}

	private static @Nullable String documentIdOf(ChangeStreamDocument<BsonDocument> event) {
		if (event.getDocumentKey() == null) {
			return null;
		}
		BsonValue id = event.getDocumentKey().get("_id");
		return id instanceof BsonString s ? s.getValue() : null;
	}

	private static String describe(List<ChangeStreamDocument<BsonDocument>> events) {
		return events.stream()
			.map(event -> event.getOperationType() + " " + documentIdOf(event) + " " + roleOf(event))
			.toList()
			.toString();
	}
}
