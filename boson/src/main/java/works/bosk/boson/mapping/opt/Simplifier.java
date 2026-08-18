package works.bosk.boson.mapping.opt;

import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.SequencedMap;
import works.bosk.boson.mapping.spec.ArrayNode;
import works.bosk.boson.mapping.spec.ConstructorNode;
import works.bosk.boson.mapping.spec.FixedObjectNode;
import works.bosk.boson.mapping.spec.JsonValueSpec;
import works.bosk.boson.mapping.spec.MaybeNullSpec;
import works.bosk.boson.mapping.spec.ParseCallbackSpec;
import works.bosk.boson.mapping.spec.RecognizedMember;
import works.bosk.boson.mapping.spec.RepresentAsSpec;
import works.bosk.boson.mapping.spec.ScalarSpec;
import works.bosk.boson.mapping.spec.TypeRefNode;
import works.bosk.boson.mapping.spec.UniformMapNode;
import works.bosk.boson.types.DataType;

import static works.bosk.boson.mapping.spec.SpecNode.transform;

/**
 * A {@link SubtreeTransformation} that rewrites each spec node into a more
 * specific form when a local condition holds on that node and its children.
 * <p>
 * Each rewrite is an optional transformation guarded by {@link #opt}: for now
 * every rewrite is applied, but the guard is where a counter would attach so
 * that a rewrite that changes behavior could be found by bisection.
 */
public class Simplifier extends SubtreeTransformation {
	@Override
	protected JsonValueSpec transformed(JsonValueSpec node) {
		return switch (node) {
			case ScalarSpec n -> n;
			case TypeRefNode n -> n; // Targets are transformed via the TypeMap
			case MaybeNullSpec n -> transform(n, x ->
				new MaybeNullSpec(apply(x.child())));
			case ParseCallbackSpec n -> transform(n, x ->
				new ParseCallbackSpec(x.before(), apply(x.child()), x.after()));
			case RepresentAsSpec n -> transform(n, x ->
				new RepresentAsSpec(apply(x.representation()), x.toRepresentation(), x.fromRepresentation()));
			case ArrayNode n -> transform(n, x ->
				new ArrayNode(apply(x.elementNode()), x.accumulator(), x.emitter()));
			case UniformMapNode n -> transform(n, x ->
				new UniformMapNode(apply(x.keyNode()), apply(x.valueNode()), x.accumulator(), x.emitter()));
			case FixedObjectNode n -> simplifyFixedObject(n);
			case ConstructorNode n -> transform(n, x ->
				new ConstructorNode(applyMembers(x.memberSpecs()), x.targetType(), x.constructorType()));
		};
	}

	private JsonValueSpec simplifyFixedObject(FixedObjectNode n) {
		var members = applyMembers(n.memberSpecs());
		if (opt("Rewrite fixed object to a direct constructor call")) {
			ConstructorNode constructor = toConstructorNode(n, members);
			if (constructor != null) {
				return constructor;
			}
		}
		if (members.equals(n.memberSpecs())) {
			return n;
		}
		return new FixedObjectNode(members, n.finisher());
	}

	/**
	 * @return a {@link ConstructorNode} for the given fixed object if its finisher
	 * is the {@code public} canonical constructor of a {@code public} record,
	 * and the members are its components in order; otherwise {@code null}
	 */
	private static ConstructorNode toConstructorNode(
		FixedObjectNode n,
		SequencedMap<String, RecognizedMember> members
	) {
		DataType targetType = n.finisher().returnType();
		Class<?> targetClass = targetType.leastUpperBoundClass();
		if (!Record.class.isAssignableFrom(targetClass) || !Modifier.isPublic(targetClass.getModifiers())) {
			return null;
		}
		RecordComponent[] components = targetClass.getRecordComponents();
		if (components.length != members.size()) {
			return null;
		}
		int i = 0;
		for (var entry : members.sequencedEntrySet()) {
			if (!entry.getKey().equals(components[i++].getName())) {
				return null;
			}
		}
		Class<?>[] paramTypes = Arrays.stream(components)
			.map(RecordComponent::getType)
			.toArray(Class<?>[]::new);
		try {
			if (!Modifier.isPublic(targetClass.getDeclaredConstructor(paramTypes).getModifiers())) {
				return null;
			}
		} catch (NoSuchMethodException e) {
			return null;
		}
		return new ConstructorNode(members, targetType, MethodType.methodType(targetClass, paramTypes));
	}
}
