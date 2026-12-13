package com.follarce.fcl;

import java.util.Set;

public record DebugCondition(String name, String operator, String literal) {
    private static final FclContinuationCodec CODEC = new FclContinuationCodec();
    public static DebugCondition of(String name, String operator, Object value) {
        if (name.isBlank() || name.length() > 128 || name.startsWith("cilexec.")
                || name.startsWith("\u0001") || !Set.of("==", "!=", "<", "<=", ">", ">=").contains(operator)
                || !(value instanceof Number || value instanceof Boolean || value instanceof String)
                || (value instanceof Boolean && !Set.of("==", "!=").contains(operator))) {
            throw new FclRuntimeException("Expected variable, comparison operator and scalar value");
        }
        String literal = CODEC.valueToJson(value);
        if (literal.length() > 1024) throw new FclRuntimeException("Breakpoint literal too long");
        return new DebugCondition(name, operator, literal);
    }

    public boolean matches(FclContinuation state) {
        if (name.isEmpty()) return true;
        if (!state.scope().contains(name) && !state.globalScope().contains(name)) return false;
        Object a = state.variable(name);
        Object b = CODEC.valueFromJson(literal);
        int cmp;
        if (a instanceof Number x && b instanceof Number y) cmp = FclNumbers.compare(x, y);
        else if (a instanceof String x && b instanceof String y) cmp = x.compareTo(y);
        else if (a instanceof Boolean x && b instanceof Boolean y) cmp = x.compareTo(y);
        else return false;
        return switch (operator) {
            case "==" -> cmp == 0;
            case "!=" -> cmp != 0;
            case "<" -> cmp < 0;
            case "<=" -> cmp <= 0;
            case ">" -> cmp > 0;
            case ">=" -> cmp >= 0;
            default -> false;
        };
    }
}
