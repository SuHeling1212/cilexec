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
    @Test void rationalPowersFollowRealDomainsAndSurviveRecovery() {
        var state = run("""
                func cubeRoot(n) { return math.pow(n, 1 / 3) }
                checks = [cubeRoot(-8) == -2, math.pow(-8, 2 / 3) == 4,
                    math.pow(-8, -1 / 3) == -1 / 2, cubeRoot(27) == 3,
                    math.pow(-8 / 27, 1 / 3) == -2 / 3,
                    math.pow(64 / 729, 2 / 3) == 16 / 81,
                    math.pow(-8, 2 / 6) == -2,
                    math.pow(-9223372036854775808, 1 / 63) == -2,
                    math.pow(-8, 21) == -9223372036854775808,
                    math.pow(0, 0) == 1, math.pow(-8, 0) == 1,
                    math.pow(0, 1 / 3) == 0,
                    math.pow(16, -1 / 2) == 1 / 4]
                value = 7
                domain = false
                try { value = math.pow(-8, 1 / 2) } catch (e) { domain = e.type == "NumericDomain" }
                division = false
                try { value = math.pow(0, -1 / 3) } catch (e) { division = e.message == "Division by zero" }
                """, true);
        assertEquals(java.util.Collections.nCopies(13, true), state.scope().get("checks"));
        assertEquals(true, state.scope().get("domain"));
        assertEquals(true, state.scope().get("division"));
        assertEquals(7L, state.scope().get("value"));
    }

    @Test void rationalPowersKeepApproximationAndBoundLargeDegrees() {
        Number third = FclNumbers.exact(1, 3);
        Number result = FclNumbers.pow(-9L, third);
        assertInstanceOf(Double.class, result);
        assertEquals(-Math.pow(9, 1.0 / 3), result.doubleValue());
        assertEquals(Math.pow(9, -2.0 / 3), FclNumbers.pow(-9L, FclNumbers.exact(-2, 3)).doubleValue());
        assertEquals(-2.0d, FclNumbers.pow(-8.0d, third));
        assertEquals(2.0d, FclNumbers.pow(8L, 1.0d / 3));
        assertEquals(-1.0d, FclNumbers.pow(-1.0d, Long.MAX_VALUE));
        assertEquals(-0.0d, FclNumbers.pow(-0.0d, Long.MAX_VALUE));
        assertEquals(-0.0d, FclNumbers.pow(-0.0d, third));
        assertEquals(0.0d, FclNumbers.pow(-0.0d, FclNumbers.exact(2, 3)));
        assertEquals(1L, FclNumbers.pow(-1L, Long.MIN_VALUE));
        assertEquals("NumericDomain", assertThrows(FclRuntimeException.class,
                () -> FclNumbers.pow(-8L, 1.0d / 3)).type());
        assertEquals("NumericDomain", assertThrows(FclRuntimeException.class,
                () -> FclNumbers.pow(-8L, FclNumbers.exact(-1, 4))).type());
        assertEquals("NumericOverflow", assertThrows(FclRuntimeException.class,
                () -> FclNumbers.pow(-8L, FclNumbers.exact(64, 3))).type());
        assertEquals("NumericOverflow", assertThrows(FclRuntimeException.class,
                () -> FclNumbers.pow(2L, Long.MAX_VALUE)).type());
        assertThrows(FclRuntimeException.class, () -> FclNumbers.pow(-2L, FclNumbers.exact(Long.MAX_VALUE, 3)));
        assertEquals("Division by zero", assertThrows(FclRuntimeException.class,
                () -> FclNumbers.pow(0.0d, FclNumbers.exact(-1, 3))).getMessage());
        assertTimeout(java.time.Duration.ofSeconds(2), () -> {
            assertEquals(-1.0d, FclNumbers.pow(-2L, FclNumbers.exact(1, Long.MAX_VALUE)));
            assertEquals(-1L, FclNumbers.pow(-1L, FclNumbers.exact(Long.MAX_VALUE - 2, Long.MAX_VALUE)));
            assertEquals(0L, FclNumbers.pow(0L, FclNumbers.exact(1, Long.MAX_VALUE)));
        });
    }

    @Test void mapDecodersNormalizeNumericKeysRecursivelyWithLastInsertionWinning() {
        var keys = new java.util.LinkedHashMap<Object, Object>();
        keys.put(FclNumbers.exact(1, 2), "exact half");
        keys.put(0.5d, "last half");
        keys.put(1L, "exact one");
        keys.put(1.0d, "last one");
        keys.put("1", "string");
        keys.put(true, "boolean");
        keys.put(FclNumbers.exact(1, 10), "decimal tenth");
        keys.put(0.1d, "binary tenth");
        Map<Object, Object> expected = Map.of(FclNumbers.exact(1, 2), "last half", 1L, "last one",
                "1", "string", true, "boolean", FclNumbers.exact(1, 10), "decimal tenth",
                FclValues.normalizeKey(0.1d), "binary tenth");
        Object nested = List.of(keys, Map.of("nested", List.of(keys)));
        Object expectedNested = List.of(expected, Map.of("nested", List.of(expected)));
        var codec = new FclContinuationCodec();
        assertEquals(expected, FclJson.fromJson(FclJson.toJson(keys)));
        assertEquals(expected, codec.valueFromJson(codec.valueToJson(keys)));
        assertEquals(expectedNested, FclJson.fromJson(FclJson.toJson(nested)));
        assertEquals(expectedNested, codec.valueFromJson(codec.valueToJson(nested)));
        var continuation = new FclContinuation();
        continuation.scope().put("nested", codec.valueFromJson(codec.valueToJson(nested)));
        assertEquals(expectedNested, codec.fromJson(codec.toJson(continuation)).scope().get("nested"));
        var literal = run("answer = {1 / 2: \"exact half\", math.sqrt(0.25) + math.sin(0): \"last half\"}", false);
        assertEquals(Map.of(FclNumbers.exact(1, 2), "last half"), literal.scope().get("answer"));
    }

    @Test void jsonRejectsMalformedOrNoncanonicalReservedEncodings() {
        List<String> invalid = List.of(
                "{\"$cilexec.number\":[\"rational\",\"1\",\"0\"]}",
                "{\"$cilexec.number\":[\"rational\",\"1\",\"-2\"]}",
                "{\"$cilexec.number\":[\"rational\",\"2\",\"4\"]}",
                "{\"$cilexec.number\":[\"rational\",\"0\",\"2\"]}",
                "{\"$cilexec.number\":[\"rational\",\"9223372036854775808\",\"1\"]}",
                "{\"$cilexec.number\":[\"rational\",\"01\",\"2\"]}",
                "{\"$cilexec.number\":[\"rational\",\"-0\",\"1\"]}",
                "{\"$cilexec.number\":[\"rational\",\"+1\",\"2\"]}",
                "{\"$cilexec.number\":[\"rational\",1,2]}",
                "{\"$cilexec.number\":[\"rational\",true,\"2\"]}",
                "{\"$cilexec.number\":[\"rational\",null,\"2\"]}",
                "{\"$cilexec.number\":[\"rational\",[],\"2\"]}",
                "{\"$cilexec.number\":[\"approximate\",\"NaN\"]}",
                "{\"$cilexec.number\":[\"approximate\",\"Infinity\"]}",
                "{\"$cilexec.number\":[\"approximate\",\"-Infinity\"]}",
                "{\"$cilexec.number\":[\"approximate\",\"1.0\"]}",
                "{\"$cilexec.number\":[\"approximate\",0.5]}",
                "{\"$cilexec.number\":[\"other\",\"1\"]}",
                "{\"$cilexec.number\":[0,\"1\"]}",
                "{\"$cilexec.number\":[]}",
                "{\"$cilexec.number\":[\"rational\",\"1\"]}",
                "{\"$cilexec.number\":[\"rational\",\"1\",\"2\",0]}",
                "{\"$cilexec.number\":[\"approximate\",\"0x1.0p0\",0]}",
                "{\"$cilexec.number\":{}}", "{\"$cilexec.number\":null}",
                "{\"$cilexec.number\":[\"rational\",\"1\",\"2\"],\"extra\":1}",
                "{\"$cilexec.map\":{}}", "{\"$cilexec.map\":null}",
                "{\"$cilexec.map\":[null]}", "{\"$cilexec.map\":[{}]}",
                "{\"$cilexec.map\":[[]]}", "{\"$cilexec.map\":[[1,2,3]]}",
                "{\"$cilexec.map\":[],\"extra\":1}");
        for (String json : invalid) assertThrows(FclRuntimeException.class, () -> FclJson.fromJson(json), json);
    }

    @Test void canonicalJsonNumbersAndEscapedUserMapsRemainReadable() {
        assertEquals(Long.MIN_VALUE, FclJson.fromJson("{\"$cilexec.number\":[\"rational\",\"-9223372036854775808\",\"1\"]}"));
        assertEquals(0L, FclJson.fromJson("{\"$cilexec.number\":[\"rational\",\"0\",\"1\"]}"));
        Object values = List.of(FclNumbers.exact(Long.MIN_VALUE, Long.MAX_VALUE),
                FclNumbers.exact(1, Long.MAX_VALUE), 0.0d, -0.0d, Double.MIN_VALUE, Double.MAX_VALUE,
                Map.of("$cilexec.number", List.of("not a tag")), Map.of("$cilexec.map", "user data"));
        assertEquals(values, FclJson.fromJson(FclJson.toJson(values)));
    }

}
