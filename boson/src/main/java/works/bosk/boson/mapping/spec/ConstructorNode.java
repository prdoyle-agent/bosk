package works.bosk.boson.mapping.spec;

import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SequencedMap;
import works.bosk.boson.types.DataType;

/**
 * A {@link FixedObjectNode} that is constructed via its {@code public} canonical
 * constructor on a {@code public} class. Because the constructor is public and
 * the class is public, the generated code can construct the object with a
 * plain {@code new} and {@code invokespecial} instruction, which the JIT can
 * inline in more situations than a method handle invocation can be.
 * <p>
 * The compiler is the only consumer that treats this node differently from a
 * {@link FixedObjectNode}; the interpreter constructs the object by deriving
 * the constructor method handle, and the generator emits the same JSON.
 * <p>
 * This node is produced by the {@code Simplifier} pass, which rewrites a
 * {@link FixedObjectNode} into this form when its finisher is the canonical
 * constructor of a public record.
 *
 * @param memberSpecs the members, in constructor parameter order
 * @param targetType the type to construct; its raw class is a {@code public} record
 * @param constructorType the signature of the {@code public} canonical constructor
 */
public record ConstructorNode(
	SequencedMap<String, RecognizedMember> memberSpecs,
	DataType targetType,
	MethodType constructorType
) implements ObjectSpec {
	public ConstructorNode {
		Class<?> targetClass = targetType.leastUpperBoundClass();
		if (!Record.class.isAssignableFrom(targetClass) || !Modifier.isPublic(targetClass.getModifiers())) {
			throw new IllegalArgumentException("ConstructorNode requires a public record, but got " + targetClass);
		}
		if (constructorType.returnType() != targetClass) {
			throw new IllegalArgumentException("Constructor type " + constructorType +
				" must return the target class " + targetClass);
		}
		try {
			if (!Modifier.isPublic(targetClass.getDeclaredConstructor(constructorType.parameterArray()).getModifiers())) {
				throw new IllegalArgumentException("ConstructorNode requires a public canonical constructor for " + targetClass);
			}
		} catch (NoSuchMethodException e) {
			throw new IllegalArgumentException("No canonical constructor " + constructorType + " for " + targetClass, e);
		}
	}

	@Override
	public DataType dataType() {
		return targetType;
	}

	@Override
	public String briefIdentifier() {
		return "Constructor_" + targetType.leastUpperBoundClass().getSimpleName();
	}

	@Override
	public ConstructorNode specialize(Map<String, DataType> actualArguments) {
		var memberSpecs = new LinkedHashMap<String, RecognizedMember>();
		this.memberSpecs.forEach((name, member) ->
			memberSpecs.put(name, member.substitute(actualArguments)));
		return new ConstructorNode(
			memberSpecs,
			this.targetType.substitute(actualArguments),
			this.constructorType
		);
	}
}
