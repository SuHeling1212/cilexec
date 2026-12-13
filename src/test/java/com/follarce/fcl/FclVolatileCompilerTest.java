package com.follarce.fcl;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FclVolatileCompilerTest {
    @Test void onlyVolatileBodiesCompileAndCheckpointedCallersResume() {
        String source = """
                volatile func sum(n) {
                    total = 0
                    while n > 0 {
                        n = n - 1
                        if n == 3 { continue }
                        if n == 1 { break }
                        total = total + n
                    }
                    return total
                }
                func ordinary(n) {
                    a = sum(n)
                    return a + 7
                }
                persistent func durable(n) {
                    b = ordinary(n)
                    return b + sum(4)
                }
                answer = durable(6)
                """;
        var program = new FclCompiler().compile(source);
        assertNull(FclVolatileCompiler.lookup(program, program.function("ordinary")));
        assertNull(FclVolatileCompiler.lookup(program, program.function("durable")));
        var body = FclVolatileCompiler.lookup(program, program.function("sum"));
        assertNotNull(body);
        assertSame(body, FclVolatileCompiler.lookup(program, program.function("sum")));
        var codec = new FclContinuationCodec();
        var programCodec = new FclProgramCodec();
        byte[] bytes = programCodec.toBytes(program);
        var state = new FclContinuation();
        int depth = 0;
        for (int i=0; i<100 && !state.halted(); i++) {
            new FclRuntime(FclBuiltins.pureRegistry()).executeOne(program,state);
            assertFalse(state.failed(), String.valueOf(state.result()));
            depth = Math.max(depth,state.callDepth());
            String saved = codec.toJson(state);
            program = programCodec.fromBytes(bytes,FclProgramCodec.FORMAT_VERSION,source);
            state = codec.fromJson(saved);
        }
        assertEquals(2,depth);
        assertTrue(state.halted());
        assertEquals(20L,state.variable("answer"));
    }

    @Test void indexedReadsDoNotAliasOrChangeTheCaller() {
        var p = new FclCompiler().compile("""
                volatile func sample(a) {
                    row = a[0]
                    row[0] = 42
                    return [a[0][0],row[0]]
                }
                """);
        var f = p.function("sample");
        assertNotNull(FclVolatileCompiler.lookup(p,f));
        var input = List.of(List.of(7L));
        assertEquals(List.of(7L,42L),FclVolatileFunction.call(p,f,List.of(input)));
        assertEquals(7L,input.getFirst().getFirst());
    }

    @Test void interpreterHandlesMixedCallsAndExceptionHandlers() {
        var p = new FclCompiler().compile("""
                func plain() { return 4 }
                volatile func mixed() { return plain() }
                volatile func guarded() { try { return 1/0 } catch (e) { return 5 } }
                """);
        assertNull(FclVolatileCompiler.lookup(p,p.function("mixed")));
        assertNull(FclVolatileCompiler.lookup(p,p.function("guarded")));
        assertEquals(4L,FclVolatileFunction.call(p,p.function("mixed"),List.of()));
        assertEquals(5L,FclVolatileFunction.call(p,p.function("guarded"),List.of()));
    }

    @Test void cachedJsonNeverSharesMutableResults() {
        String json = "["+"42,".repeat(400)+"7]";
        var program = new FclCompiler().compile("""
                volatile func sample() {
                    data = util.fromJson("%s")
                    data[0] = data[0]+1
                    return [data[0],#data,math.max(data[1],0)]
                }
                """.formatted(json));
        var function=program.function("sample");
        var body=FclVolatileCompiler.lookup(program,function);
        assertNotNull(body);
        for(int i=0;i<3;i++)
            assertEquals(List.of(43L,401L,42L),FclVolatileFunction.call(program,function,List.of()));
        assertEquals(1,body.constants().size());
    }
}
