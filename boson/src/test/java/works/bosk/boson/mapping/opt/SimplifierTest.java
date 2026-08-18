package works.bosk.boson.mapping.opt;

import java.lang.invoke.MethodHandles;
import org.junit.jupiter.api.Test;
import works.bosk.boson.mapping.TypeMap;
import works.bosk.boson.mapping.TypeScanner;
import works.bosk.boson.mapping.spec.ConstructorNode;
import works.bosk.boson.mapping.spec.FixedObjectNode;
import works.bosk.boson.mapping.spec.JsonValueSpec;
import works.bosk.boson.types.DataType;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static works.bosk.boson.mapping.TypeMap.Settings.DEFAULT;

class SimplifierTest {
	public record PublicPoint(int x, int y) {}
	record PackagePrivatePoint(int x, int y) {}

	@Test
	void publicRecordBecomesConstructorNode() {
		JsonValueSpec simplified = simplify(PublicPoint.class);
		assertInstanceOf(ConstructorNode.class, simplified);
	}

	@Test
	void nonPublicRecordStaysFixedObjectNode() {
		JsonValueSpec simplified = simplify(PackagePrivatePoint.class);
		assertInstanceOf(FixedObjectNode.class, simplified);
	}

	private static JsonValueSpec simplify(Class<?> targetClass) {
		TypeScanner scanner = new TypeScanner(DEFAULT).useLookup(MethodHandles.lookup());
		scanner.scan(DataType.of(targetClass));
		TypeMap typeMap = scanner.build();
		return new Simplifier().apply(typeMap.get(DataType.of(targetClass)));
	}
}
