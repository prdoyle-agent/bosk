package works.bosk.boson.mapping.opt;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import works.bosk.boson.mapping.spec.ComputedSpec;
import works.bosk.boson.mapping.spec.JsonValueSpec;
import works.bosk.boson.mapping.spec.MaybeAbsentSpec;
import works.bosk.boson.mapping.spec.RecognizedMember;
import works.bosk.boson.mapping.spec.SpecNode;

import static java.util.Collections.newSetFromMap;
import static works.bosk.boson.mapping.spec.SpecNode.transform;

/**
 * A bottom-up transformation of a spec subtree.
 * <p>
 * {@link #apply(JsonValueSpec)} walks a spec, and at each node calls the
 * subclass's {@link #transformed(JsonValueSpec) transformed} method, which
 * sees the node whose children have already been transformed. Subclasses do
 * their own switch over the node types; the base class only handles the
 * bookkeeping: memoizing results, and avoiding infinite recursion on
 * recursive specs (which reference themselves through {@link SpecNode}s).
 * <p>
 * Subclasses are expected to perform <em>transformations</em>: they may make
 * the spec larger or smaller, more or less efficient, or merely different.
 */
public abstract class SubtreeTransformation {
	private final Set<JsonValueSpec> inProgress = newSetFromMap(new IdentityHashMap<>());
	private final Map<JsonValueSpec, JsonValueSpec> memo = new HashMap<>();

	/**
	 * Transforms the given node, memoizing the result.
	 * May be called recursively by {@link #transformed} to transform children.
	 */
	public final JsonValueSpec apply(JsonValueSpec node) {
		JsonValueSpec memoized = memo.get(node);
		if (memoized != null) {
			return memoized;
		}
		if (inProgress.add(node)) {
			JsonValueSpec result = transformed(node);
			inProgress.remove(node);
			memo.put(node, result);
			return result;
		} else {
			// We're already processing this node further up the stack,
			// so it is its own (not yet transformed) result.
			return node;
		}
	}

	/**
	 * Transforms the given node.
	 * <p>
	 * The {@code SpecNode} cases that are not {@link JsonValueSpec}s are
	 * handled here; {@link ComputedSpec} is returned unchanged, and a
	 * {@link MaybeAbsentSpec} has its {@link MaybeAbsentSpec#ifPresent}
	 * transformed.
	 */
	public final SpecNode apply(SpecNode node) {
		return switch (node) {
			case JsonValueSpec n -> apply(n);
			case ComputedSpec n -> n;
			case MaybeAbsentSpec n -> transform(n, x ->
				new MaybeAbsentSpec(apply(x.ifPresent()), x.ifAbsent(), x.presenceCondition()));
		};
	}

	/**
	 * Returns the transformed form of the given node, given that its children
	 * have already been transformed (via {@link #apply}).
	 */
	protected abstract JsonValueSpec transformed(JsonValueSpec node);

	/**
	 * Rebuilds the given member specs with each member's value spec transformed.
	 */
	protected final SequencedMap<String, RecognizedMember> applyMembers(
		SequencedMap<String, RecognizedMember> memberSpecs) {
		var result = new LinkedHashMap<String, RecognizedMember>();
		memberSpecs.forEach((k, v) ->
			result.put(k, new RecognizedMember(apply(v.valueSpec()), v.accessor())));
		return result;
	}

	/**
	 * Records an optional transformation, to be applied if the description says so.
	 * <p>
	 * For now every transformation is applied unconditionally. Eventually this
	 * will consult a counter so that a transformation that breaks something can
	 * be found by bisecting the optional transformations.
	 */
	protected static boolean opt(String description) {
		return true;
	}

}
