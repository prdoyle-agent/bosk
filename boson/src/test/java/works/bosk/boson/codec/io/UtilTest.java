package works.bosk.boson.codec.io;

import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UtilTest {

	@ParameterizedTest
	@MethodSource
	void parseByte_acceptsFullRange(String text, byte expected) {
		assertEquals(expected, Util.parseByte(text));
	}

	static Stream<Arguments> parseByte_acceptsFullRange() {
		return Stream.of(
			Arguments.of("-128", (byte) -128),
			Arguments.of("-1", (byte) -1),
			Arguments.of("0", (byte) 0),
			Arguments.of("1", (byte) 1),
			Arguments.of("127", (byte) 127)
		);
	}

	@ParameterizedTest
	@MethodSource
	void parseByte_rejectsOutOfRange(String text) {
		assertThrows(NumberFormatException.class, () -> Util.parseByte(text));
	}

	static Stream<Arguments> parseByte_rejectsOutOfRange() {
		return Stream.of(
			Arguments.of("-129"),
			Arguments.of("128")
		);
	}

	@ParameterizedTest
	@MethodSource
	void parseShort_acceptsFullRange(String text, short expected) {
		assertEquals(expected, Util.parseShort(text));
	}

	static Stream<Arguments> parseShort_acceptsFullRange() {
		return Stream.of(
			Arguments.of("-32768", (short) -32768),
			Arguments.of("-1", (short) -1),
			Arguments.of("0", (short) 0),
			Arguments.of("1", (short) 1),
			Arguments.of("32767", (short) 32767)
		);
	}

	@ParameterizedTest
	@MethodSource
	void parseShort_rejectsOutOfRange(String text) {
		assertThrows(NumberFormatException.class, () -> Util.parseShort(text));
	}

	static Stream<Arguments> parseShort_rejectsOutOfRange() {
		return Stream.of(
			Arguments.of("-32769"),
			Arguments.of("32768")
		);
	}

}
