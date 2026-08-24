package works.bosk.boson.exceptions;

/**
 * The JSON input is well-formed but does not match the expected content.
 * <p>
 * JsonReader implementations never throw this exception. They validate the
 * shape of the input, and throw {@link JsonSyntaxException} when the input
 * is not valid JSON, but they do not know what content the parser expects.
 * It is the parser's job to check that a value is of the right kind, and to
 * throw this exception when it is not. For example, a string where a boolean
 * is expected is well-formed JSON, so it reaches the parser and fails here.
 */
public final class JsonContentException extends JsonFormatException {
	public JsonContentException(String message) {
		super(message);
	}

	public JsonContentException(Throwable cause) {
		super(cause);
	}

	public JsonContentException(String message, Throwable cause) {
		super(message, cause);
	}
}
