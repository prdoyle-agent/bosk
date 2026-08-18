package works.bosk.boson.mapping.opt;

import works.bosk.boson.mapping.TypeMap;
import works.bosk.boson.mapping.spec.ArrayNode;
import works.bosk.boson.mapping.spec.ArraySpec;
import works.bosk.boson.mapping.spec.ConstructorNode;
import works.bosk.boson.mapping.spec.FixedObjectNode;
import works.bosk.boson.mapping.spec.JsonValueSpec;
import works.bosk.boson.mapping.spec.MaybeNullSpec;
import works.bosk.boson.mapping.spec.ObjectSpec;
import works.bosk.boson.mapping.spec.ParseCallbackSpec;
import works.bosk.boson.mapping.spec.RepresentAsSpec;
import works.bosk.boson.mapping.spec.ScalarSpec;
import works.bosk.boson.mapping.spec.TypeRefNode;
import works.bosk.boson.mapping.spec.UniformMapNode;

import static works.bosk.boson.mapping.spec.SpecNode.transform;

/**
 * Identifies each {@link TypeRefNode} pointing to a {@link ScalarSpec} node,
 * and replaces it with that target node.
 * The idea is that the processing of such nodes is itself so simple (often a one-liner)
 * that implementing them directly doesn't require much more code than calling a method.
 */
public class InlineScalarRefs extends SubtreeTransformation {
	final TypeMap typeMap;

	public InlineScalarRefs(TypeMap typeMap) {
		this.typeMap = typeMap;
	}

	@Override
	protected JsonValueSpec transformed(JsonValueSpec node) {
		return switch (node) {
			case TypeRefNode n -> opt("Inline scalar type reference") ? maybeInline(n) : n; // Here's where an optimization might happen
			case MaybeNullSpec(MaybeNullSpec n) -> apply(n); // Okay, this is an optimization too

			// The rest of these cases just recurse to scan the whole graph.
			case ScalarSpec n -> n;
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
			case FixedObjectNode n -> transform(n, x ->
				new FixedObjectNode(applyMembers(x.memberSpecs()), x.finisher()));
			case ConstructorNode n -> transform(n, x ->
				new ConstructorNode(applyMembers(x.memberSpecs()), x.targetType(), x.constructorType()));
		};
	}

	/**
	 * The actual transformation.
	 * <p>
	 * At this point, we have identified a TypeRefNode and we're considering
	 * replacing it with the spec associated with its type in the {@link #typeMap}.
	 * Whether we do so depends on what that spec is:
	 *
	 * <ul>
	 *     <li>
	 *         For a {@link ScalarSpec}, we inline it; after all, that's what this optimization is for.
	 *     </li>
	 *     <li>
	 *         For structured types like {@link ArraySpec} and {@link ObjectSpec},
	 *         we leave the TypeRefNode in place to avoid quadratic code explosion.
	 *     </li>
	 *     <li>
	 *         For other types like {@link MaybeNullSpec} that have no code explosion risk,
	 *         we recursively optimize them and inline the result.
	 *         Same for {@link TypeRefNode}, which would represent a reference to a reference;
	 *         we can rely on {@link #apply} to handle that.
	 *     </li>
	 * </ul>
	 *
	 * In all cases, we're safe when we call {@link #apply} here,
	 * because that handles any cycles and memoization.
	 */
	private JsonValueSpec maybeInline(TypeRefNode original) {
		return switch (typeMap.get(original.type())) {
			case ScalarSpec target -> target;
			case ArraySpec _, ObjectSpec _ -> original; // Could cause quadratic code growth
			case TypeRefNode target -> apply(target);
			case MaybeNullSpec target -> apply(target);
			case ParseCallbackSpec target -> apply(target);
			case RepresentAsSpec target -> apply(target);
		};
	}

}
