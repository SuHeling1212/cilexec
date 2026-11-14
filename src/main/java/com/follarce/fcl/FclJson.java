package com.follarce.fcl;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lossless JSON exchange for FCL numbers. Reserved objects are escaped on output. */
public final class FclJson {
    private static final String NUMBER = "$cilexec.number";
    private static final String MAP = "$cilexec.map";
    private static final Gson GSON = new GsonBuilder()
            .registerTypeHierarchyAdapter(Number.class,
                    (JsonSerializer<Number>) (value, type, context) -> encode(value)).create();

    private FclJson() {}

    public static String toJson(Object value) {
        return GSON.toJson(encode(value));
    }

    public static Object fromJson(String text) {
        try {
            return decode(JsonParser.parseString(text));
        } catch (FclRuntimeException failure) {
            throw failure;
        } catch (RuntimeException malformed) {
            throw new FclRuntimeException("Invalid JSON number or document", malformed);
        }
    }

    private static JsonElement encode(Object value) {
        if (value == null) return JsonNull.INSTANCE;
        if (value instanceof Number number) {
            number = FclNumbers.checked(number);
            JsonArray parts = new JsonArray();
            if (number instanceof FclNumbers.Exact fraction) {
                parts.add("rational");
                parts.add(Long.toString(fraction.numerator()));
                parts.add(Long.toString(fraction.denominator()));
            } else if (FclNumbers.approximate(number)) {
                parts.add("approximate");
                parts.add(Double.toHexString(number.doubleValue()));
            } else {
                return new JsonPrimitive(number);
            }
            JsonObject result = new JsonObject();
            result.add(NUMBER, parts);
            return result;
        }
        if (value instanceof List<?> list) {
            JsonArray result = new JsonArray();
            list.forEach(item -> result.add(encode(item)));
            return result;
        }
        if (value instanceof Map<?, ?> map) {
            JsonObject result = new JsonObject();
            boolean escape = map.containsKey(NUMBER) || map.containsKey(MAP)
                    || map.keySet().stream().anyMatch(key -> !(key instanceof String));
            if (escape) {
                JsonArray entries = new JsonArray();
                map.forEach((key, item) -> {
                    JsonArray entry = new JsonArray();
                    entry.add(encode(key));
                    entry.add(encode(item));
                    entries.add(entry);
                });
                result.add(MAP, entries);
            } else {
                map.forEach((key, item) -> result.add(String.valueOf(key), encode(item)));
            }
            return result;
        }
        return GSON.toJsonTree(value);
    }

    private static Object decode(JsonElement element) {
        if (element.isJsonNull()) return null;
        if (element.isJsonPrimitive()) {
            JsonPrimitive primitive = element.getAsJsonPrimitive();
            if (primitive.isBoolean()) return primitive.getAsBoolean();
            if (primitive.isNumber()) return FclNumbers.decimal(primitive.getAsString());
            return primitive.getAsString();
        }
        if (element.isJsonArray()) {
            List<Object> result = new ArrayList<>();
            element.getAsJsonArray().forEach(item -> result.add(decode(item)));
            return result;
        }
        JsonObject object = element.getAsJsonObject();
        if (object.size() == 1 && object.has(NUMBER)) {
            JsonArray parts = object.getAsJsonArray(NUMBER);
            String kind = parts.get(0).getAsString();
            if (kind.equals("rational") && parts.size() == 3) {
                return FclNumbers.exact(Long.parseLong(parts.get(1).getAsString()),
                        Long.parseLong(parts.get(2).getAsString()));
            }
            if (kind.equals("approximate") && parts.size() == 2) {
                return FclNumbers.finite(Double.parseDouble(parts.get(1).getAsString()));
            }
            throw new FclRuntimeException("Invalid JSON number encoding");
        }
        Map<Object, Object> result = new LinkedHashMap<>();
        if (object.size() == 1 && object.has(MAP)) {
            for (JsonElement entry : object.getAsJsonArray(MAP)) {
                JsonArray pair = entry.getAsJsonArray();
                if (pair.size() != 2) throw new FclRuntimeException("Invalid JSON map encoding");
                result.put(decode(pair.get(0)), decode(pair.get(1)));
            }
        } else {
            object.entrySet().forEach(entry -> result.put(entry.getKey(), decode(entry.getValue())));
        }
        return result;
    }
}
