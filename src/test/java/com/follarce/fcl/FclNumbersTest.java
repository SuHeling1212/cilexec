package com.follarce.fcl;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class FclNumbersTest {
    private FclContinuation run(String source, boolean checkpoints) {
        var program = new FclCompiler().compile(source);
        var programs = new FclProgramCodec();
        program = programs.fromBytes(programs.toBytes(program), FclProgramCodec.FORMAT_VERSION, source);
        var codec = new FclContinuationCodec();
        var state = new FclContinuation();
        var runtime = new FclRuntime(FclBuiltins.pureRegistry());
        for (int i = 0; i < 2000 && !state.halted(); i++) {
            var result = runtime.executeOne(program, state);
            assertNotEquals(FclStepResult.Status.FAILED, result.status(), () -> String.valueOf(result.value()));
            if (checkpoints) state = codec.fromJson(codec.toJson(state));
        }
        assertTrue(state.halted());
        return state;
    }

    @Test void executesExactNumbersThroughCompilationCallsObjectsAndRecovery() {
        var state = run("""
                class Box { value = 0 }
                func identity(n) { return n }
                box = new Box()
                box.value = identity(1 / 3)
                values = [box.value, 0.1 + 0.2]
                checks = [1 == 1.0, 1 == 1.00, values[1] == 0.3,
                    values[0] * 3 == 1, 1 / 2 + 1 / 3 == 5 / 6,
                    9007199254740993 == 9007199254740993,
                    9007199254740993 == 9007199254740993.0,
                    9007199254740993 != 9007199254740992.0,
                    1 != "1", 1 != true, 0 != false]
                minimum = -9223372036854775808.0
                joined = 1 + 2 + "3"
                rationalText = util.toString(1 / 3)
                decimalText = util.toString(1 / 8)
                """, true);
        assertEquals(java.util.Collections.nCopies(11, true), state.scope().get("checks"));
        assertEquals(Long.MIN_VALUE, state.scope().get("minimum"));
        assertEquals("33", state.scope().get("joined"));
        assertEquals("1/3", state.scope().get("rationalText"));
        assertEquals("0.125", state.scope().get("decimalText"));
    }

    @Test void reducesBeforeRangeChecksAndDefinesSignedRemainders() {
        assertEquals(1L, FclNumbers.arithmetic(FclNumbers.exact(Long.MAX_VALUE, 2), FclNumbers.exact(2, Long.MAX_VALUE), "*"));
        assertEquals(FclNumbers.exact(Long.MAX_VALUE, 3), FclNumbers.arithmetic(FclNumbers.exact(Long.MAX_VALUE, 6), FclNumbers.exact(Long.MAX_VALUE, 6), "+"));
        assertEquals(0L, FclNumbers.arithmetic(Long.MIN_VALUE, -1L, "%"));
        assertEquals(FclNumbers.exact(-1, 2), FclNumbers.arithmetic(FclNumbers.exact(-7, 2), FclNumbers.exact(3, 2), "%"));
        assertEquals(FclNumbers.exact(1, 2), FclNumbers.arithmetic(FclNumbers.exact(7, 2), FclNumbers.exact(-3, 2), "%"));
        assertEquals(0L, FclNumbers.exact(0, -7));
        assertEquals(FclNumbers.exact(-1, 2), FclNumbers.exact(2, -4));
        assertThrows(FclRuntimeException.class, () -> FclNumbers.exact(1, 0));
        assertThrows(FclRuntimeException.class, () -> FclNumbers.arithmetic(Long.MIN_VALUE, -1L, "/"));
        assertThrows(FclRuntimeException.class, () -> FclNumbers.negate(Long.MIN_VALUE));
        assertThrows(FclCompileException.class, () -> new FclCompiler().compile("a = 9223372036854775808"));
        assertThrows(FclCompileException.class, () -> new FclCompiler().compile("a = 0.00000000000000000001"));
    }

    @Test void overflowDoesNotChangeAssignedValue() {
        var state = run("""
                a = 9223372036854775807
                caught = false
                try { a = a + 1 } catch (e) { caught = e.message == "Number overflow" }
                b = 1 / 3
                try { b = b / 0 } catch (e) { }
                """, true);
        assertEquals(Long.MAX_VALUE, state.scope().get("a"));
        assertEquals(true, state.scope().get("caught"));
        assertEquals(FclNumbers.exact(1, 3), state.scope().get("b"));
    }

    @Test void comparesBinaryApproximationsExactlySymmetricallyAndTransitively() {
        List<Number> values = List.of(Long.MIN_VALUE, -1L, 0L, FclNumbers.exact(1, 10), 0.1d,
                FclNumbers.exact(1, 2), 0.5d, 9007199254740992d, 9007199254740993L, Long.MAX_VALUE, 0x1p63);
        for (Number a : values) for (Number b : values) {
            assertEquals(Integer.signum(FclNumbers.compare(a, b)), -Integer.signum(FclNumbers.compare(b, a)));
            for (Number c : values) if (FclNumbers.compare(a, b) <= 0 && FclNumbers.compare(b, c) <= 0)
                assertTrue(FclNumbers.compare(a, c) <= 0);
        }
        assertNotEquals(0, FclNumbers.compare(9007199254740993L, 9007199254740992d));
        assertEquals(1.0d, FclNumbers.arithmetic(9007199254740993L, 9007199254740992d, "-"));
        assertEquals(4503599627370497L, FclNumbers.round(4503599627370497d, "round"));
        assertTrue(FclNumbers.compare(FclNumbers.exact(1, 10), 0.1d) < 0);
        assertThrows(FclRuntimeException.class, () -> FclNumbers.finite(Double.NaN));
        assertThrows(FclRuntimeException.class, () -> FclNumbers.finite(Double.POSITIVE_INFINITY));
        assertThrows(FclRuntimeException.class, () -> FclNumbers.integer(0x1p63));
    }

    @Test void preservesNumbersInJsonAndTypedValuesIncludingLegacyLongs() {
        var codec = new FclContinuationCodec();
        Object original = Map.of("numbers", List.of(FclNumbers.exact(1, 3), 9007199254740993L, 0.1d));
        assertEquals(original, codec.valueFromJson(codec.valueToJson(original)));
        assertEquals(original, FclJson.fromJson(FclJson.toJson(original)));
        assertEquals(9007199254740993L, codec.valueFromJson("{\"type\":\"long\",\"value\":\"9007199254740993\"}"));
        assertEquals(FclNumbers.exact(1, 10), FclJson.fromJson("0.1"));
        assertThrows(FclRuntimeException.class, () -> FclJson.fromJson("9223372036854775808"));
        Object reserved = Map.of("$cilexec.number", List.of("rational", "1", "3"));
        assertEquals(reserved, FclJson.fromJson(FclJson.toJson(reserved)));
    }

    @Test void numericContainersAndKeysUseTheSameEqualityAsScalarNumbers() {
        var functions = FclBuiltins.pureRegistry();
        Object approximateHalf = 0.5d;
        Object exactHalf = FclNumbers.exact(1, 2);
        assertEquals(true, FclValues.binary("==", List.of(approximateHalf), List.of(exactHalf)));
        assertEquals(true, FclValues.binary("==", Map.of("n", approximateHalf), Map.of("n", exactHalf)));
        assertEquals(true, FclValues.binary("==", new FclObjectValue("Box", Map.of("n", approximateHalf)),
                new FclObjectValue("Box", Map.of("n", exactHalf))));
        var state = run("answer = {math.cos(0): 7}[1]", false);
        assertEquals(7L, state.scope().get("answer"));
        assertEquals(approximateHalf, functions.invoke("util.fromJson", List.of(FclJson.toJson(approximateHalf))));
    }

    @Test void mathKeepsExactResultsAndMarksApproximations() {
        var functions = FclBuiltins.pureRegistry();
        assertEquals(2L, functions.invoke("math.sqrt", List.of(4L)));
        assertInstanceOf(Double.class, functions.invoke("math.sqrt", List.of(2L)));
        assertEquals(FclNumbers.exact(1, 3), functions.invoke("math.sqrt", List.of(FclNumbers.exact(1, 9))));
        assertEquals(FclNumbers.exact(1, 8), functions.invoke("math.pow", List.of(2L, -3L)));
        assertEquals(9007199254740993L, functions.invoke("math.max", List.of(9007199254740993L, 9007199254740992d)));
        assertEquals(-2L, functions.invoke("math.floor", List.of(FclNumbers.exact(-3, 2))));
        assertEquals(-1L, functions.invoke("math.round", List.of(FclNumbers.exact(-3, 2))));
    }
}
