package com.follarce.fcl;


import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Factory for deterministic, side-effect-free built-ins. */
public final class FclBuiltins {
    private static final int MAX_TEXT_RESULT_CHARS = 16 * 1024 * 1024;

    private FclBuiltins() {}

    /** Returns a new registry on every call; no process-global catalog is retained. */
    public static FclFunctionRegistry pureRegistry() {
        FclFunctionRegistry registry = new FclFunctionRegistry();
        registerMath(registry);
        registerUtil(registry);
        registerArray(registry);
        registerText(registry);
        registerPath(registry);
        registerTerminal(registry);
        return registry;
    }

    private static void registerMath(FclFunctionRegistry registry) {
        registry.register("math", "sin", args -> FclNumbers.finite(Math.sin(number(args, 0, 1, "sin"))))
                .register("math", "cos", args -> FclNumbers.finite(Math.cos(number(args, 0, 1, "cos"))))
                .register("math", "tan", args -> FclNumbers.finite(Math.tan(number(args, 0, 1, "tan"))))
                .register("math", "sqrt", args -> FclNumbers.sqrt(numericArgument(args, 0, 1, "sqrt")))
                .register("math", "log", args -> {
                    Number value = numericArgument(args, 0, 1, "log");
                    if (FclNumbers.compare(value, 0L) <= 0) throw new FclRuntimeException("log requires a positive number");
                    if (!FclNumbers.approximate(value) && FclNumbers.compare(value, 1L) == 0) return 0L;
                    return FclNumbers.finite(Math.log(value.doubleValue()));
                })
                .register("math", "abs", args -> {
                    Number value = numericArgument(args, 0, 1, "abs");
                    return FclNumbers.compare(value, 0L) < 0 ? FclNumbers.negate(value) : value;
                })
                .register("math", "round", args -> FclNumbers.round(numericArgument(args, 0, 1, "round"), "round"))
                .register("math", "floor", args -> FclNumbers.round(numericArgument(args, 0, 1, "floor"), "floor"))
                .register("math", "ceil", args -> FclNumbers.round(numericArgument(args, 0, 1, "ceil"), "ceil"))
                .register("math", "pow", args -> FclNumbers.pow(numericArgument(args, 0, 2, "pow"), numericArgument(args, 1, 2, "pow")))
                .register("math", "max", args -> {
                    Number a = numericArgument(args, 0, 2, "max"), b = numericArgument(args, 1, 2, "max");
                    return FclNumbers.compare(a, b) >= 0 ? a : b;
                })
                .register("math", "min", args -> {
                    Number a = numericArgument(args, 0, 2, "min"), b = numericArgument(args, 1, 2, "min");
                    return FclNumbers.compare(a, b) <= 0 ? a : b;
                })
                .register("math", "pi", args -> { arity(args, 0, "pi"); return Math.PI; })
                .register("math", "e", args -> { arity(args, 0, "e"); return Math.E; });
    }

    private static void registerUtil(FclFunctionRegistry registry) {
        registry.register("util", "toJson", args -> {
                    arity(args, 1, "toJson");
                    return FclJson.toJson(args.getFirst());
                })
                .register("util", "fromJson", args -> {
                    arity(args, 1, "fromJson");
                    Object source = args.getFirst();
                    if (!(source instanceof String text)) {
                        throw new FclRuntimeException("fromJson requires a string");
                    }
                    requireTextSize(text.length(), "fromJson input");
                    return FclJson.fromJson(text);
                })
                .register("util", "typeOf", args -> {
                    arity(args, 1, "typeOf");
                    return FclValues.typeOf(args.getFirst());
                })
                .register("util", "isArray", args -> {
                    arity(args, 1, "isArray");
                    Object value = args.getFirst();
                    return value instanceof List<?> || value != null && value.getClass().isArray();
                })
                .register("util", "isMap", args -> {
                    arity(args, 1, "isMap");
                    return args.getFirst() instanceof Map<?, ?>;
                })
                .register("util", "isNumber", args -> {
                    arity(args, 1, "isNumber");
                    return args.getFirst() instanceof Number;
                })
                .register("util", "isString", args -> {
                    arity(args, 1, "isString");
                    return args.getFirst() instanceof String;
                })
                .register("util", "isBool", args -> {
                    arity(args, 1, "isBool");
                    return args.getFirst() instanceof Boolean;
                })
                .register("util", "toString", args -> {
                    arity(args, 1, "toString");
                    return FclValues.display(args.getFirst());
                }, "string")
                .register("util", "length", args -> {
                    arity(args, 1, "length");
                    return FclValues.unary("#", args.getFirst());
                });
    }

    private static void registerPath(FclFunctionRegistry registry) {
        registry.register("path", "normalize", args -> {
                    arity(args, 1, "normalize");
                    return normalizePath(stringAt(args, 0, "normalize"));
                })
                .register("path", "resolve", args -> {
                    arity(args, 1, "resolve");
                    return normalizePath(stringAt(args, 0, "resolve"));
                })
                .register("path", "getFileName", args -> {
                    arity(args, 1, "getFileName");
                    String normalized = normalizePath(stringAt(args, 0, "getFileName"));
                    int slash = normalized.lastIndexOf('/');
                    return slash < 0 ? normalized : normalized.substring(slash + 1);
                })
                .register("path", "getParentPath", args -> {
                    arity(args, 1, "getParentPath");
                    String normalized = normalizePath(stringAt(args, 0, "getParentPath"));
                    int slash = normalized.lastIndexOf('/');
                    if (slash < 0) return ".";
                    if (slash == 0) return "/";
                    return normalized.substring(0, slash);
                }, "getParent")
                .register("path", "isAbsolute", args -> {
                    arity(args, 1, "isAbsolute");
                    return stringAt(args, 0, "isAbsolute").replace('\\', '/').startsWith("/");
                })
                .register("path", "join", args -> {
                    if (args.isEmpty()) return "/";
                    List<String> parts = new ArrayList<>();
                    for (int index = 0; index < args.size(); index++) {
                        parts.add(stringAt(args, index, "join"));
                    }
                    return normalizePath(String.join("/", parts));
                });
    }

    private static void registerArray(FclFunctionRegistry registry) {
        registry.register("array", "insert", args -> {
                    arity(args, 3, "array.insert");
                    if (!(args.getFirst() instanceof List<?> values)) {
                        throw new FclRuntimeException(
                                "array.insert requires an array as its first argument");
                    }
                    long requested = integral(args.get(1), "array.insert index");
                    if (requested < 0 || requested > values.size()) {
                        throw new FclRuntimeException(
                                "array.insert index must be between 0 and " + values.size());
                    }
                    List<Object> result = new ArrayList<>(values.size() + 1);
                    values.forEach(item -> result.add(FclValues.deepCopy(item)));
                    result.add((int) requested, FclValues.deepCopy(args.get(2)));
                    return result;
                })
                .register("array", "removeAt", args -> {
                    arity(args, 2, "array.removeAt");
                    if (!(args.getFirst() instanceof List<?> values)) {
                        throw new FclRuntimeException(
                                "array.removeAt requires an array as its first argument");
                    }
                    long requested = integral(args.get(1), "array.removeAt index");
                    if (requested < 0 || requested >= values.size()) {
                        throw new FclRuntimeException(
                                "array.removeAt index must be between 0 and "
                                        + (values.size() - 1));
                    }
                    List<Object> result = new ArrayList<>(values.size() - 1);
                    for (int index = 0; index < values.size(); index++) {
                        if (index != requested) {
                            result.add(FclValues.deepCopy(values.get(index)));
                        }
                    }
                    return result;
                });
    }

    private static void registerText(FclFunctionRegistry registry) {
        registry.register("text", "slice", args -> {
                    if (args.size() < 2 || args.size() > 3) {
                        throw new FclRuntimeException("slice expects text, start, and optional end");
                    }
                    String value = stringAt(args, 0, "slice");
                    int start = textIndex(args.get(1), value.length(), "slice start");
                    int end = args.size() == 3
                            ? textIndex(args.get(2), value.length(), "slice end")
                            : value.length();
                    if (end < start) throw new FclRuntimeException(
                            "slice end cannot precede start");
                    return value.substring(start, end);
                })
                .register("text", "split", args -> {
                    arity(args, 2, "split");
                    String value = stringAt(args, 0, "split");
                    String delimiter = stringAt(args, 1, "split");
                    if (delimiter.isEmpty()) {
                        return value.codePoints().mapToObj(codePoint ->
                                new String(Character.toChars(codePoint))).toList();
                    }
                    return List.of(value.split(java.util.regex.Pattern.quote(delimiter), -1));
                })
                .register("text", "join", args -> {
                    arity(args, 2, "join");
                    if (!(args.getFirst() instanceof List<?> values)) {
                        throw new FclRuntimeException("join requires an array as its first argument");
                    }
                    String delimiter = stringAt(args, 1, "join");
                    StringBuilder result = new StringBuilder();
                    for (int index = 0; index < values.size(); index++) {
                        String item = FclValues.display(values.get(index));
                        long nextLength = (long) result.length() + item.length()
                                + (index == 0 ? 0 : delimiter.length());
                        requireTextSize(nextLength, "join result");
                        if (index != 0) result.append(delimiter);
                        result.append(item);
                    }
                    return result.toString();
                })
                .register("text", "indexOf", args -> {
                    if (args.size() < 2 || args.size() > 3) {
                        throw new FclRuntimeException(
                                "indexOf expects text, search text, and optional start");
                    }
                    String value = stringAt(args, 0, "indexOf");
                    String search = stringAt(args, 1, "indexOf");
                    int start = args.size() == 3
                            ? textIndex(args.get(2), value.length(), "indexOf start") : 0;
                    return (long) value.indexOf(search, start);
                })
                .register("text", "lastIndexOf", args -> {
                    if (args.size() < 2 || args.size() > 3) {
                        throw new FclRuntimeException(
                                "lastIndexOf expects text, search text, and optional start");
                    }
                    String value = stringAt(args, 0, "lastIndexOf");
                    String search = stringAt(args, 1, "lastIndexOf");
                    int start = args.size() == 3
                            ? textIndex(args.get(2), value.length(), "lastIndexOf start")
                            : value.length();
                    return (long) value.lastIndexOf(search, start);
                })
                .register("text", "commonPrefixLength", args -> {
                    arity(args, 2, "commonPrefixLength");
                    String first = stringAt(args, 0, "commonPrefixLength");
                    String second = stringAt(args, 1, "commonPrefixLength");
                    int firstIndex = 0;
                    int secondIndex = 0;
                    while (firstIndex < first.length() && secondIndex < second.length()) {
                        int firstCodePoint = first.codePointAt(firstIndex);
                        int secondCodePoint = second.codePointAt(secondIndex);
                        if (firstCodePoint != secondCodePoint) break;
                        firstIndex += Character.charCount(firstCodePoint);
                        secondIndex += Character.charCount(secondCodePoint);
                    }
                    return (long) firstIndex;
                })
                .register("text", "commonSuffixLength", args -> {
                    arity(args, 2, "commonSuffixLength");
                    String first = stringAt(args, 0, "commonSuffixLength");
                    String second = stringAt(args, 1, "commonSuffixLength");
                    int firstIndex = first.length();
                    int secondIndex = second.length();
                    int matched = 0;
                    while (firstIndex > 0 && secondIndex > 0) {
                        int firstCodePoint = first.codePointBefore(firstIndex);
                        int secondCodePoint = second.codePointBefore(secondIndex);
                        if (firstCodePoint != secondCodePoint) break;
                        int width = Character.charCount(firstCodePoint);
                        firstIndex -= width;
                        secondIndex -= Character.charCount(secondCodePoint);
                        matched += width;
                    }
                    return (long) matched;
                })
                .register("text", "repeat", args -> {
                    arity(args, 2, "repeat");
                    String value = stringAt(args, 0, "repeat");
                    long count = integral(args.get(1), "repeat count");
                    if (count < 0 || count > 1_000_000) {
                        throw new FclRuntimeException(
                                "repeat count must be between 0 and 1000000");
                    }
                    requireTextSize((long) value.length() * count, "repeat result");
                    return value.repeat((int) count);
                })
                .register("text", "replace", args -> {
                    arity(args, 3, "replace");
                    String value = stringAt(args, 0, "replace");
                    String target = stringAt(args, 1, "replace");
                    String replacement = stringAt(args, 2, "replace");
                    requireTextSize(replacedLength(value, target, replacement),
                            "replace result");
                    return value.replace(target, replacement);
                });
    }

    private static void registerTerminal(FclFunctionRegistry registry) {
        registry.register("term", "sanitize", args -> {
                    arity(args, 1, "sanitize");
                    return sanitize(FclValues.display(args.getFirst()));
                })
                .register("term", "color", args -> {
                    arity(args, 2, "color");
                    return ansiColor(stringAt(args, 0, "color"))
                            + String.valueOf(args.get(1)) + "\u001b[0m";
                }, "paint")
                .register("term", "bold", args -> ansiWrap(args, "bold", "1"))
                .register("term", "dim", args -> ansiWrap(args, "dim", "2"))
                .register("term", "reset", args -> {
                    arity(args, 0, "reset");
                    return "\u001b[0m";
                })
                .register("term", "clear", args -> {
                    arity(args, 0, "clear");
                    return "\u001b[2J\u001b[H";
                })
                .register("term", "eraseLine", args -> {
                    arity(args, 0, "eraseLine");
                    return "\u001b[2K\r";
                })
                .register("term", "inverse", args -> ansiWrap(args, "inverse", "7"))
                .register("term", "underline", args -> ansiWrap(args, "underline", "4"))
                .register("term", "strikethrough", args -> ansiWrap(args, "strikethrough", "9"))
                .register("term", "alternate", args -> {
                    arity(args, 1, "alternate");
                    boolean active = truthy(args.getFirst(), "alternate");
                    return active ? "\u001b[?1049h" : "\u001b[?1049l";
                })
                .register("term", "mouse", args -> {
                    arity(args, 1, "mouse");
                    boolean active = truthy(args.getFirst(), "mouse");
                    return active ? "\u001b[?1002h\u001b[?1006h"
                            : "\u001b[?1002l\u001b[?1006l";
                })
                .register("term", "paste", args -> {
                    arity(args, 1, "paste");
                    boolean active = truthy(args.getFirst(), "paste");
                    return active ? "\u001b[?2004h" : "\u001b[?2004l";
                })
                .register("term", "focus", args -> {
                    arity(args, 1, "focus");
                    boolean active = truthy(args.getFirst(), "focus");
                    return active ? "\u001b[?1004h" : "\u001b[?1004l";
                })
                .register("term", "bg", args -> {
                    arity(args, 2, "bg");
                    return ansiBackground(stringAt(args, 0, "bg"))
                            + String.valueOf(args.get(1)) + "\u001b[0m";
                })
                .register("term", "color256", args -> {
                    arity(args, 2, "color256");
                    return ansiPalette(args.get(0), "38")
                            + String.valueOf(args.get(1)) + "\u001b[0m";
                })
                .register("term", "bg256", args -> {
                    arity(args, 2, "bg256");
                    return ansiPalette(args.get(0), "48")
                            + String.valueOf(args.get(1)) + "\u001b[0m";
                })
                .register("term", "trueColor", args -> {
                    arity(args, 4, "trueColor");
                    return ansiRgb(rgb(args, "trueColor"), "38")
                            + String.valueOf(args.get(3)) + "\u001b[0m";
                })
                .register("term", "bgTrueColor", args -> {
                    arity(args, 4, "bgTrueColor");
                    return ansiRgb(rgb(args, "bgTrueColor"), "48")
                            + String.valueOf(args.get(3)) + "\u001b[0m";
                })
                .register("term", "hideCursor", args -> {
                    arity(args, 0, "hideCursor");
                    return "\u001b[?25l";
                })
                .register("term", "showCursor", args -> {
                    arity(args, 0, "showCursor");
                    return "\u001b[?25h";
                })
                .register("term", "displayWidth", args -> {
                    arity(args, 1, "displayWidth");
                    return (long) DisplayColumns.width(
                            stringAt(args, 0, "displayWidth"));
                })
                .register("term", "truncate", args -> {
                    arity(args, 2, "truncate");
                    String value = stringAt(args, 0, "truncate");
                    long width = integral(args.get(1), "truncate width");
                    if (width < 0 || width > 1_000_000) throw new FclRuntimeException(
                            "truncate width must be between 0 and 1000000");
                    return DisplayColumns.truncate(value, (int) width);
                })
                .register("term", "cursorTo", args -> {
                    arity(args, 2, "cursorTo");
                    long row = integral(args.get(0), "cursorTo row");
                    long column = integral(args.get(1), "cursorTo column");
                    if (row < 1 || column < 1) throw new FclRuntimeException(
                            "cursorTo requires positive row and column values");
                    return "\u001b[" + row + ";" + column + "H";
                })
                .register("term", "cursorUp", args -> cursor(args, "cursorUp", "A"))
                .register("term", "cursorDown", args -> cursor(args, "cursorDown", "B"))
                .register("term", "cursorForward", args -> cursor(args, "cursorForward", "C"))
                .register("term", "cursorBack", args -> cursor(args, "cursorBack", "D"));
        String[] colors = {"red", "green", "yellow", "blue", "magenta", "cyan", "white"};
        for (String color : colors) {
            registry.register("term", color, args -> {
                arity(args, 1, color);
                return ansiColor(color) + String.valueOf(args.getFirst()) + "\u001b[0m";
            });
        }
    }

    private static String sanitize(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder safe = new StringBuilder(value.length());
        value.codePoints().forEach(codePoint -> {
            int type = Character.getType(codePoint);
            if (codePoint == '\t') safe.append("    ");
            else if (Character.isISOControl(codePoint) || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                    || codePoint == 0x202A || codePoint == 0x202B || codePoint == 0x202D
                    || codePoint == 0x202E || codePoint == 0x202C
                    || (codePoint >= 0x2066 && codePoint <= 0x2069)) safe.append('?');
            else safe.appendCodePoint(codePoint);
        });
        return safe.toString();
    }

    private static String ansiWrap(List<Object> args, String function, String code) {
        arity(args, 1, function);
        return "\u001b[" + code + "m" + String.valueOf(args.getFirst()) + "\u001b[0m";
    }

    private static String cursor(List<Object> args, String function, String suffix) {
        arity(args, 1, function);
        long count = integral(args.getFirst(), function + " count");
        if (count < 1 || count > 1_000_000) {
            throw new FclRuntimeException(function + " requires a positive count");
        }
        return "\u001b[" + count + suffix;
    }

    private static String ansiColor(String name) {
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "black" -> "\u001b[30m";
            case "red" -> "\u001b[31m";
            case "green" -> "\u001b[32m";
            case "yellow" -> "\u001b[33m";
            case "blue" -> "\u001b[34m";
            case "magenta" -> "\u001b[35m";
            case "cyan" -> "\u001b[36m";
            case "white" -> "\u001b[37m";
            default -> throw new FclRuntimeException("Unknown terminal color: " + name);
        };
    }

    private static String ansiBackground(String name) {
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "black" -> "\u001b[40m";
            case "red" -> "\u001b[41m";
            case "green" -> "\u001b[42m";
            case "yellow" -> "\u001b[43m";
            case "blue" -> "\u001b[44m";
            case "magenta" -> "\u001b[45m";
            case "cyan" -> "\u001b[46m";
            case "white" -> "\u001b[47m";
            default -> throw new FclRuntimeException("Unknown terminal color: " + name);
        };
    }

    private static String ansiPalette(Object value, String prefix) {
        Object indexValue = value instanceof String text ? parseValue(text) : value;
        long index = integral(indexValue, "palette index");
        if (index < 0 || index > 255) {
            throw new FclRuntimeException("Palette index must be between 0 and 255");
        }
        return "\u001b[" + prefix + ";5;" + index + "m";
    }

    private static String ansiRgb(int[] components, String prefix) {
        return "\u001b[" + prefix + ";2;" + components[0] + ";" + components[1]
                + ";" + components[2] + "m";
    }

    private static int[] rgb(List<Object> args, String function) {
        int[] components = new int[3];
        for (int index = 0; index < 3; index++) {
            long value = integral(args.get(index), function + " component");
            if (value < 0 || value > 255) {
                throw new FclRuntimeException(function
                        + " components must be between 0 and 255");
            }
            components[index] = (int) value;
        }
        return components;
    }

    private static boolean truthy(Object value, String function) {
        if (value instanceof Boolean flag) return flag;
        if (value instanceof Long number) return number != 0;
        if (value instanceof String text) {
            return text.equalsIgnoreCase("true") || text.equals("1");
        }
        throw new FclRuntimeException(function + " expects a boolean");
    }

    private static Object parseValue(Object value) {
        if (value instanceof String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return value;
            }
        }
        return value;
    }

    private static String normalizePath(String source) {
        String path = source.replace('\\', '/');
        boolean absolute = path.startsWith("/");
        Deque<String> parts = new ArrayDeque<>();
        for (String part : path.split("/+")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!parts.isEmpty() && !parts.getLast().equals("..")) {
                    parts.removeLast();
                } else if (!absolute) {
                    parts.addLast(part);
                }
                continue;
            }
            parts.addLast(part);
        }
        String joined = String.join("/", parts);
        if (absolute) return joined.isEmpty() ? "/" : "/" + joined;
        return joined.isEmpty() ? "." : joined;
    }

    private static Number numericArgument(List<Object> args, int index, int count,
                                          String function) {
        arity(args, count, function);
        Object value = args.get(index);
        if (!(value instanceof Number number)) {
            throw new FclRuntimeException(function + " requires numeric arguments");
        }
        return number;
    }

    private static double number(List<Object> args, int index, int count, String function) {
        return numericArgument(args, index, count, function).doubleValue();
    }

    private static String stringAt(List<Object> args, int index, String function) {
        Object value = args.get(index);
        if (!(value instanceof String text)) {
            throw new FclRuntimeException(function + " requires string arguments");
        }
        return text;
    }

    private static int textIndex(Object value, int maximum, String description) {
        long index = integral(value, description);
        if (index < 0 || index > maximum) {
            throw new FclRuntimeException(description + " must be between 0 and " + maximum);
        }
        return (int) index;
    }

    private static long integral(Object value, String description) {
        if (!(value instanceof Number number)) throw new FclRuntimeException(description + " requires an integer");
        return FclNumbers.integer(number);
    }

    private static long replacedLength(String value, String target, String replacement) {
        if (target.isEmpty()) {
            return (long) value.length() + ((long) value.length() + 1) * replacement.length();
        }
        long occurrences = 0;
        int from = 0;
        while (true) {
            int match = value.indexOf(target, from);
            if (match < 0) break;
            occurrences++;
            from = match + target.length();
        }
        return (long) value.length()
                + occurrences * ((long) replacement.length() - target.length());
    }

    private static void requireTextSize(long length, String description) {
        if (length > MAX_TEXT_RESULT_CHARS) {
            throw new FclRuntimeException(description + " exceeds the 16 Mi-character limit");
        }
    }

    private static void arity(List<Object> args, int expected, String function) {
        if (args.size() != expected) {
            throw new FclRuntimeException(function + " expects " + expected
                    + " arguments, got " + args.size());
        }
    }
}
