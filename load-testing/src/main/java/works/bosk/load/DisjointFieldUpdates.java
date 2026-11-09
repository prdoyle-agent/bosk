package works.bosk.load;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import works.bosk.Bosk;
import works.bosk.BoskDriver;
import works.bosk.Catalog;
import works.bosk.CatalogReference;
import works.bosk.Identifier;
import works.bosk.Reference;
import works.bosk.exceptions.InvalidTypeException;
import works.bosk.testing.drivers.state.TestEntity;

/**
 * A conflict-free workload: each worker owns a disjoint slice of the root catalog and repeatedly
 * replaces the {@code string} field of those entities.
 *
 * <p>Because no two workers write the same entity, the expected final state is deterministic
 * regardless of scheduling. Each worker remembers the last value it wrote for each of its
 * entities, and {@link #verify} rebuilds the expected catalog from those values.
 */
public final class DisjointFieldUpdates implements Workload {
	private final int entityCount;
	private final int threads;
	private final int valueBytes;
	private final Identifier[] ids;
	private final String[] lastValues;
	private List<List<Reference<String>>> targets;
	private List<Reference<String>> allTargets;
	private List<Reference<TestEntity>> allEntityTargets;
	private int[][] globalIndices;
	private int[] cursors;
	private final boolean randomPicks = "random".equals(System.getenv().getOrDefault("LOAD_PICK", "disjoint"));
	private final boolean replaceWholeEntity = "replace".equals(System.getenv().getOrDefault("LOAD_WORKLOAD", "field"));
	private CatalogReference<TestEntity> catalogRef;

	public DisjointFieldUpdates(int entityCount, int threads, int valueBytes) {
		this.entityCount = entityCount;
		this.threads = threads;
		this.valueBytes = valueBytes;
		this.ids = new Identifier[entityCount];
		this.lastValues = new String[entityCount];
		for (int i = 0; i < entityCount; i++) {
			ids[i] = Identifier.from("entity" + i);
			lastValues[i] = initialValue(i);
		}
	}

	@Override
	public TestEntity initialRoot(Bosk<TestEntity> bosk) throws InvalidTypeException {
		CatalogReference<TestEntity> catalogRef = catalogRef(bosk);
		Catalog<TestEntity> catalog = Catalog.of(IntStream.range(0, entityCount)
			.mapToObj(i -> TestEntity.empty(ids[i], catalogRef).withString(lastValues[i])));
		return TestEntity.empty(ROOT_ID, catalogRef).withCatalog(catalog);
	}

	@Override
	public void initialize(Bosk<TestEntity> bosk) throws InvalidTypeException {
		CatalogReference<TestEntity> catalogRef = catalogRef(bosk);
		this.catalogRef = catalogRef;
		List<List<Reference<String>>> threadTargets = new ArrayList<>(threads);
		int[][] indices = new int[threads][];
		for (int thread = 0; thread < threads; thread++) {
			int start = (int) ((long) entityCount * thread / threads);
			int end = (int) ((long) entityCount * (thread + 1) / threads);
			List<Reference<String>> targetsForThread = new ArrayList<>(end - start);
			int[] indicesForThread = new int[end - start];
			for (int i = start; i < end; i++) {
				targetsForThread.add(catalogRef.then(ids[i]).then(String.class, TestEntity.Fields.string));
				indicesForThread[i - start] = i;
			}
			threadTargets.add(List.copyOf(targetsForThread));
			indices[thread] = indicesForThread;
		}
		this.targets = List.copyOf(threadTargets);
		List<Reference<String>> all = new ArrayList<>(entityCount);
		List<Reference<TestEntity>> allEntities = new ArrayList<>(entityCount);
		for (int i = 0; i < entityCount; i++) {
			all.add(catalogRef.then(ids[i]).then(String.class, TestEntity.Fields.string));
			allEntities.add(catalogRef.then(ids[i]));
		}
		this.allTargets = List.copyOf(all);
		this.allEntityTargets = List.copyOf(allEntities);
		this.globalIndices = indices;
		this.cursors = new int[threads];
	}

	@Override
	public void submit(BoskDriver driver, int threadIndex, long iteration) {
		String value = updateValue(threadIndex, iteration);
		if (randomPicks) {
			int index = ThreadLocalRandom.current().nextInt(entityCount);
			submit(driver, index, value);
			// The final value depends on scheduling, so record it only for diagnostics.
			lastValues[index] = value;
		} else {
			List<Reference<String>> threadTargets = targets.get(threadIndex);
			if (!threadTargets.isEmpty()) {
				int cursor = cursors[threadIndex];
				int index = globalIndices[threadIndex][cursor];
				submit(driver, index, value);
				lastValues[index] = value;
				cursors[threadIndex] = (cursor + 1) % threadTargets.size();
			}
		}
	}

	private void submit(BoskDriver driver, int index, String value) {
		if (replaceWholeEntity) {
			driver.submitReplacement(allEntityTargets.get(index), TestEntity.empty(ids[index], catalogRef).withString(value));
		} else {
			driver.submitReplacement(allTargets.get(index), value);
		}
	}

	@Override
	public void verify(Bosk<TestEntity> bosk) {
		try {
			CatalogReference<TestEntity> catalogRef = catalogRef(bosk);
			TestEntity actualRoot;
			try (var _ = bosk.readSession()) {
				actualRoot = bosk.rootReference().value();
			}
			if (randomPicks) {
				// Concurrent random picks mean we cannot know which write landed last.
				// Check that every entity survived and holds a well-formed value from this workload.
				Catalog<TestEntity> actualCatalog = actualRoot.catalog();
				if (actualCatalog.size() != entityCount) {
					throw new AssertionError("Expected " + entityCount + " entities, found " + actualCatalog.size());
				}
				for (int i = 0; i < entityCount; i++) {
					TestEntity entity = actualCatalog.get(ids[i]);
					if (entity == null) {
						throw new AssertionError("Missing entity " + ids[i]);
					}
					String value = entity.string();
					if (value == null || value.length() != valueBytes || value.indexOf('-') <= 0) {
						throw new AssertionError("Unexpected value for " + ids[i] + ": " + value);
					}
				}
				return;
			}
			Catalog<TestEntity> expectedCatalog = Catalog.of(IntStream.range(0, entityCount)
				.mapToObj(i -> TestEntity.empty(ids[i], catalogRef).withString(lastValues[i])));
			TestEntity expectedRoot = TestEntity.empty(ROOT_ID, catalogRef).withCatalog(expectedCatalog);
			if (!expectedRoot.equals(actualRoot)) {
				throw new AssertionError("Final state does not match the expected state");
			}
		} catch (InvalidTypeException e) {
			throw new AssertionError("Unable to build the expected state", e);
		}
	}

	private static CatalogReference<TestEntity> catalogRef(Bosk<TestEntity> bosk) throws InvalidTypeException {
		return bosk.rootReference().thenCatalog(TestEntity.class, TestEntity.Fields.catalog);
	}

	private String initialValue(int entityIndex) {
		return padded("init-" + entityIndex);
	}

	private String updateValue(int threadIndex, long iteration) {
		return padded((threadIndex + 1) + "-" + iteration);
	}

	private String padded(String value) {
		if (value.length() >= valueBytes) {
			return value.substring(0, valueBytes);
		} else {
			return value + "x".repeat(valueBytes - value.length());
		}
	}

	private static final Identifier ROOT_ID = Identifier.from("root");
}
