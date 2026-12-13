package com.follarce.fcl;

import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.*;
import java.util.*;

import static java.lang.constant.ConstantDescs.*;

/** JVM lowering for disposable FCL frames. No generated class or handle enters a checkpoint. */
final class FclVolatileCompiler {
    private static final ClassDesc FRAME = ClassDesc.of(Frame.class.getName());
    private static final ClassDesc VALUES = ClassDesc.of(FclValues.class.getName());
    private static final ClassDesc OWNER = ClassDesc.of("com.follarce.fcl.VolatileBody");
    private static final Map<FclProgram,Map<String,Optional<Body>>> CACHE = new WeakHashMap<>();

    private FclVolatileCompiler() {}

    record Body(MethodHandle code, List<FclExpression> expressions,
                java.util.concurrent.ConcurrentMap<Integer,Object> constants) {
        Object run(Frame frame) {
            try {
                return (Object) code.invokeExact(frame);
            } catch (FclExpressionEvaluator.UserCallSignal | FclSuspension invalid) {
                // A disposable frame must never transfer control into its durable caller.
                throw new FclRuntimeException("Volatile functions cannot transfer control or suspend");
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new AssertionError(e);
            }
        }
    }

    // Cache values must not reference their program key. A relink creates a fresh program.
    static Body lookup(FclProgram p, FclProgram.Function f) {
        if (!f.volatileFunction() || Boolean.getBoolean("cilexec.volatile.interpret")) return null;
        synchronized (CACHE) {
            var entries = CACHE.get(p);
            if (entries != null && entries.containsKey(f.name())) return entries.get(f.name()).orElse(null);
        }
        Body body = compile(p, f);
        synchronized (CACHE) {
            return CACHE.computeIfAbsent(p, k -> new HashMap<>())
                    .computeIfAbsent(f.name(), k -> Optional.ofNullable(body)).orElse(null);
        }
    }

    private static final class Pure {
        static final FclFunctionRegistry REGISTRY = FclBuiltins.pureRegistry();
    }

    static final class Frame {
        final Body body;
        final FclContinuation state;
        final FclExpressionEvaluator evaluator;
        final List<FclExpression> expressions;
        final long start;
        final long nanos;
        long steps;
        Frame(FclProgram p, FclContinuation state, Body body, long steps, long nanos, long start) {
            this.body = body;
            this.start = start;
            this.state = state;
            this.steps = steps;
            this.nanos = nanos;
            this.expressions = body.expressions();
            evaluator = new FclExpressionEvaluator(p, Pure.REGISTRY, state, true);
        }
        void tick(int pc) {
            if (steps-- <= 0 || System.nanoTime()-start >= nanos)
                throw new FclRuntimeException("VolatileLimitExceeded","Volatile function exceeded its execution budget");
            if (Thread.currentThread().isInterrupted()) throw new FclRuntimeException("Volatile function interrupted");
            state.pendingStatement(null);
            state.programCounter(pc);
        }
        Object eval(int id) { return evaluator.evaluate(expressions.get(id)); }
        Object literalJson(int id) {
            if (state.scope().contains("util")) return eval(id);
            // Cache only constant expressions in this compiled program. No shared mutable result.
            return FclValues.deepCopy(body.constants().computeIfAbsent(id, this::eval));
        }
        Object read(String name) { return FclValues.deepCopy(local(name)); }
        Object local(String name) { return state.scope().get(name); }
        void put(String name, Object value) { state.scope().put(name,value); }
        void indexed(String name, Object value, int first, int count) {
            Object root = local(name);
            List<Object> keys = new ArrayList<>(count);
            for (int i=0; i<count; i++) keys.add(eval(first+i));
            FclValues.setIndexed(root,keys,value);
        }
    }

    private static final class Unsupported extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
    private static void require(boolean ok) { if (!ok) throw new Unsupported(); }

    private static Body compile(FclProgram p, FclProgram.Function f) {
        int lo=f.entryPoint(), hi=f.endPoint();
        if (!f.volatileFunction() || !p.classes().isEmpty() || lo<0 || hi<=lo || hi>p.instructions().size() || hi-lo>1600)
            return null;
        var expressions = new ArrayList<FclExpression>();
        try {
            byte[] bytes=ClassFile.of().build(OWNER, cl -> cl.withMethodBody("run",
                    MethodTypeDesc.of(CD_Object,FRAME), ClassFile.ACC_STATIC, code -> {
                Label[] labels=new Label[hi-lo];
                for(int i=0;i<labels.length;i++) labels[i]=code.newLabel();
                var loops=new ArrayDeque<Integer>();
                for(int pc=lo;pc<hi;pc++) {
                    while(!loops.isEmpty() && ((FclInstruction.Loop)p.instructions().get(loops.peek())).endTarget()<=pc)
                        loops.pop();
                    code.labelBinding(labels[pc-lo]);
                    var op=p.instructions().get(pc);
                    if(op instanceof FclInstruction.Jump jump) {
                        // Compiler jumps are folded, and must not form an unmetered cycle.
                        require(jump.target()>=lo && jump.target()<hi &&
                                !(p.instructions().get(jump.target()) instanceof FclInstruction.Jump));
                        code.goto_(labels[jump.target()-lo]);
                        continue;
                    }
                    code.aload(0).loadConstant(pc).invokevirtual(FRAME,"tick",MethodTypeDesc.of(CD_void,CD_int));
                    if(op instanceof FclInstruction.Assignment a) {
                        require(!a.variable().contains("."));
                        code.aload(0).ldc(a.variable());
                        emit(code,p,expressions,a.value());
                        if(a.indices().isEmpty()) {
                            code.invokevirtual(FRAME,"put",MethodTypeDesc.of(CD_void,CD_String,CD_Object));
                        } else {
                            for(var key:a.indices()) check(p,key);
                            code.loadConstant(expressions.size()).loadConstant(a.indices().size())
                                    .invokevirtual(FRAME,"indexed",MethodTypeDesc.of(CD_void,CD_String,CD_Object,CD_int,CD_int));
                            expressions.addAll(a.indices());
                        }
                    } else if(op instanceof FclInstruction.Return ret) {
                        if(ret.value()==null) code.aconst_null();
                        else emit(code,p,expressions,ret.value());
                        code.areturn();
                    } else if(op instanceof FclInstruction.Conditional branch) {
                        emit(code,p,expressions,branch.condition());
                        code.invokestatic(VALUES,"truthy",MethodTypeDesc.of(CD_boolean,CD_Object))
                                .ifeq(labels[branch.falseTarget()-lo]);
                    } else if(op instanceof FclInstruction.Loop loop) {
                        require(loop.bodyTarget()==pc+1);
                        loops.push(pc);
                        emit(code,p,expressions,loop.condition());
                        code.invokestatic(VALUES,"truthy",MethodTypeDesc.of(CD_boolean,CD_Object))
                                .ifeq(labels[loop.endTarget()-lo]);
                    } else if(op instanceof FclInstruction.Break || op instanceof FclInstruction.Continue) {
                        require(!loops.isEmpty());
                        int header=loops.peek();
                        int end=((FclInstruction.Loop)p.instructions().get(header)).endTarget();
                        code.goto_(labels[(op instanceof FclInstruction.Break?end:header)-lo]);
                    } else if(op instanceof FclInstruction.Evaluation ev) {
                        emit(code,p,expressions,ev.expression());
                        code.pop();
                    } else throw new Unsupported();
                }
            }));
            var hidden=MethodHandles.lookup().defineHiddenClass(bytes,true);
            return new Body(hidden.findStatic(hidden.lookupClass(),"run",MethodType.methodType(Object.class,Frame.class)),
                    List.copyOf(expressions),new java.util.concurrent.ConcurrentHashMap<>());
        } catch (Unsupported | IllegalArgumentException | IndexOutOfBoundsException |
                 ReflectiveOperationException | LinkageError unavailable) {
            // Only fall back before execution. Never replay an already started invocation.
            return null;
        }
    }

    private static void check(FclProgram p, FclExpression expr) {
        switch(expr) {
            case FclExpression.Literal l -> {}
            case FclExpression.Variable v -> require(!v.name().contains("."));
            case FclExpression.Unary u -> check(p,u.operand());
            case FclExpression.Binary b -> {check(p,b.left());check(p,b.right());}
            case FclExpression.Index i -> {check(p,i.target());check(p,i.index());}
            case FclExpression.ArrayLiteral a -> a.elements().forEach(e -> check(p,e));
            case FclExpression.MapLiteral m -> m.entries().forEach(e -> {check(p,e.key());check(p,e.value());});
            case FclExpression.Call c -> {
                var target=p.function(c.name());
                require(target==null || target.volatileFunction());
                require(!c.name().startsWith("super."));
                c.arguments().forEach(e -> check(p,e));
            }
            default -> throw new Unsupported();
        }
    }

    private static void emit(CodeBuilder code,FclProgram p,List<FclExpression> pool,FclExpression expr) {
        if (expr instanceof FclExpression.Call call && call.name().equals("util.fromJson")
                && p.function(call.name()) == null && call.arguments().size() == 1
                && call.arguments().getFirst() instanceof FclExpression.Literal literal
                && literal.value() instanceof String json && json.length() >= 1024 && json.length() <= 262144) {
            code.aload(0).loadConstant(pool.size()).invokevirtual(FRAME,"literalJson",MethodTypeDesc.of(CD_Object,CD_int));
            pool.add(expr);
        } else if(expr instanceof FclExpression.Variable v && !v.name().contains(".")) {
            code.aload(0).ldc(v.name()).invokevirtual(FRAME,"read",MethodTypeDesc.of(CD_Object,CD_String));
        } else if(expr instanceof FclExpression.Unary u && u.operator().equals("#")
                && u.operand() instanceof FclExpression.Variable v && !v.name().contains(".")) {
            code.ldc("#").aload(0).ldc(v.name()).invokevirtual(FRAME,"local",MethodTypeDesc.of(CD_Object,CD_String));
            code.invokestatic(VALUES,"unary",MethodTypeDesc.of(CD_Object,CD_String,CD_Object));
        } else if(expr instanceof FclExpression.Binary b && !b.operator().equals("and") && !b.operator().equals("or")) {
            code.ldc(b.operator());
            emit(code,p,pool,b.left());
            emit(code,p,pool,b.right());
            code.invokestatic(VALUES,"binary",MethodTypeDesc.of(CD_Object,CD_String,CD_Object,CD_Object));
        } else if(expr instanceof FclExpression.Unary u) {
            code.ldc(u.operator());
            emit(code,p,pool,u.operand());
            code.invokestatic(VALUES,"unary",MethodTypeDesc.of(CD_Object,CD_String,CD_Object));
        } else if(expr instanceof FclExpression.Index i) {
            if(i.target() instanceof FclExpression.Variable v && !v.name().contains(".")
                    && (i.index() instanceof FclExpression.Literal || i.index() instanceof FclExpression.Variable)) {
                // No mutation between borrowing the container and deep-copying the selected value.
                code.aload(0).ldc(v.name()).invokevirtual(FRAME,"local",MethodTypeDesc.of(CD_Object,CD_String));
            } else emit(code,p,pool,i.target());
            emit(code,p,pool,i.index());
            code.invokestatic(VALUES,"index",MethodTypeDesc.of(CD_Object,CD_Object,CD_Object));
        } else {
            check(p,expr);
            code.aload(0).loadConstant(pool.size()).invokevirtual(FRAME,"eval",MethodTypeDesc.of(CD_Object,CD_int));
            pool.add(expr);
        }
    }
}
