package dev.llmgateway.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.llmgateway.config.RedisScripts;
import org.junit.jupiter.api.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class RedisScriptTest {
    @Test
    void concurrentReservationChecksBothLevelsAndSettlesOnce() throws Exception {
        ScriptRedis redis = new ScriptRedis();
        var pool = Executors.newFixedThreadPool(20);
        try {
            List<Callable<Long>> attempts = IntStream.range(0, 200)
                    .mapToObj(index -> (Callable<Long>) () -> reserve(redis, "key" + index % 2, "r" + index, 2))
                    .toList();
            var results = pool.invokeAll(attempts);
            int accepted = 0;
            for (var result : results) {
                accepted += result.get();
            }
            assertThat(accepted).isEqualTo(50);
            assertThat(redis.hash("user").get("used").tolong()).isEqualTo(100);
        } finally {
            pool.shutdownNow();
        }

        String first = redis.hash("pending").keySet().iterator().next();
        String firstKey = "key" + Integer.parseInt(first.substring(1)) % 2;
        assertThat(settle(redis, firstKey, first, 0)).isZero();
        assertThat(settle(redis, firstKey, first, 0)).isZero();
        assertThat(redis.hash("user").get("used").tolong()).isEqualTo(98);
        assertThat(reserve(redis, firstKey, "topup", 1)).isEqualTo(1);
        assertThat(settle(redis, firstKey, "topup", 2)).isEqualTo(2);
        assertThat(redis.hash("user").get("used").tolong()).isEqualTo(100);
        assertThat(redis.hash("outbox").keySet()).containsExactlyInAnyOrder(first, "topup");
        assertThat(reserve(redis, firstKey, "over-limit", 1)).isZero();
    }

    @Test
    void capLoweringAndActualUsageOverrunNeverMakeBalancesNegative() {
        ScriptRedis redis = new ScriptRedis();
        assertThat(reserve(redis, "key", "one", 20)).isEqualTo(1);
        assertThat(redis.run("cap", List.of("key"), "install", "0", "19", "1", "change")).isZero();
        assertThat(redis.run("cap", List.of("key"), "install", "0", "22", "1", "change")).isEqualTo(1);
        assertThat(settle(redis, "key", "one", 25)).isEqualTo(22);
        assertThat(redis.hash("key").get("used").tolong()).isEqualTo(22);
        assertThat(redis.hash("outbox").get("one").tojstring()).contains("\"httpStatus\":429");
    }

    @Test
    void freshDbSnapshotRepairsMissedRaiseAndStaleAuthorizationCannotUndoDecrease() {
        ScriptRedis redis = new ScriptRedis();
        var keys = List.of("user", "key", "pending", "deadlines");
        assertThat(redis.run("reserve", keys, "first", "10", "0", "100", "1", "0", "10", "1",
                "{\"costMicros\":10}", "300")).isEqualTo(1);
        assertThat(redis.run("reserve", keys, "raise", "2", "0", "100", "1", "0", "20", "2",
                "{\"costMicros\":2}", "300")).isEqualTo(1);
        assertThat(redis.hash("key").get("cap").tolong()).isEqualTo(20);
        assertThat(redis.run("cap", List.of("key"), "install", "0", "12", "3", "lower")).isEqualTo(1);
        assertThat(redis.run("reserve", keys, "stale", "1", "0", "100", "1", "0", "20", "2",
                "{\"costMicros\":1}", "300")).isZero();
        assertThat(redis.hash("key").get("cap").tolong()).isEqualTo(12);
    }

    @Test
    void zsetWindowRemovesBoundaryAndRejectsExcess() {
        ScriptRedis redis = new ScriptRedis();
        assertThat(redis.run("rate", List.of("window"), "2", "a")).isEqualTo(1);
        assertThat(redis.run("rate", List.of("window"), "2", "b")).isEqualTo(1);
        redis.now += 59;
        assertThat(redis.run("rate", List.of("window"), "2", "c")).isZero();
        redis.now++;
        assertThat(redis.run("rate", List.of("window"), "2", "c")).isEqualTo(1);
    }

    private static long reserve(ScriptRedis redis, String key, String id, int cost) {
        return redis.run("reserve", List.of("user", key, "pending", "deadlines"), id, "" + cost,
                "0", "100", "0", "0", "100", "0", "{\"costMicros\":" + cost + "}", "300");
    }

    private static long settle(ScriptRedis redis, String key, String id, int cost) {
        return redis.run("settle", List.of("user", key, "pending", "deadlines", "outbox", "ready", "receipt:" + id),
                id, "{\"costMicros\":" + cost + "}", "0");
    }

    // Executes the production Lua with in-memory Redis primitives. The Compose benchmark uses real Redis.
    private static final class ScriptRedis {
        final Globals lua = JsePlatform.standardGlobals();
        final ObjectMapper json = new ObjectMapper();
        final Map<String, LuaValue> scripts = new HashMap<>();
        final Map<String, Map<String, LuaValue>> hashes = new HashMap<>();
        final Map<String, Map<String, Double>> zsets = new HashMap<>();
        final Map<String, LuaValue> strings = new HashMap<>();
        int now = 1000;

        ScriptRedis() {
            var commands = new LuaTable();
            commands.set("call", new VarArgFunction() {
                @Override
                public Varargs invoke(Varargs arguments) {
                    return command(arguments);
                }
            });
            lua.set("redis", commands);
            var cjson = new LuaTable();
            cjson.set("decode", new VarArgFunction() {
                @Override
                public Varargs invoke(Varargs arguments) {
                    try {
                        var table = new LuaTable();
                        json.readTree(arguments.checkjstring(1)).fields().forEachRemaining(entry ->
                                table.set(entry.getKey(), entry.getValue().isNumber()
                                        ? LuaValue.valueOf(entry.getValue().doubleValue())
                                        : LuaValue.valueOf(entry.getValue().asText())));
                        return table;
                    } catch (Exception error) {
                        throw new IllegalArgumentException(error);
                    }
                }
            });
            cjson.set("encode", new VarArgFunction() {
                @Override
                public Varargs invoke(Varargs arguments) {
                    var object = json.createObjectNode();
                    var table = arguments.checktable(1);
                    for (LuaValue key : table.keys()) {
                        var value = table.get(key);
                        if (value.isnumber()) {
                            object.put(key.tojstring(), value.tolong());
                        } else {
                            object.put(key.tojstring(), value.tojstring());
                        }
                    }
                    return LuaValue.valueOf(object.toString());
                }
            });
            lua.set("cjson", cjson);
        }

        synchronized long run(String name, List<String> keys, String... args) {
            lua.set("KEYS", list(keys));
            lua.set("ARGV", list(List.of(args)));
            return scripts.computeIfAbsent(name, script -> lua.load(RedisScripts.load(script).getScriptAsString()))
                    .call().tolong();
        }

        private LuaTable list(List<String> values) {
            var table = new LuaTable();
            for (int i = 0; i < values.size(); i++) {
                table.set(i + 1, LuaValue.valueOf(values.get(i)));
            }
            return table;
        }

        Map<String, LuaValue> hash(String key) {
            return hashes.computeIfAbsent(key, ignored -> new HashMap<>());
        }

        private LuaValue command(Varargs args) {
            String command = args.checkjstring(1);
            if ("TIME".equals(command)) {
                return list(List.of("" + now, "0"));
            }
            String name = args.checkjstring(2);
            String field = args.optjstring(3, "");
            return switch (command) {
                case "HMGET" -> {
                    var table = new LuaTable();
                    for (int index = 3; index <= args.narg(); index++) {
                        table.set(index - 2, hash(name).getOrDefault(args.checkjstring(index), LuaValue.FALSE));
                    }
                    yield table;
                }
                case "HSET" -> {
                    for (int index = 3; index < args.narg(); index += 2) {
                        hash(name).put(args.checkjstring(index), args.arg(index + 1));
                    }
                    yield LuaValue.ONE;
                }
                case "HGET" -> hash(name).getOrDefault(field, LuaValue.FALSE);
                case "HEXISTS" -> hash(name).containsKey(field) ? LuaValue.ONE : LuaValue.ZERO;
                case "HDEL" -> hash(name).remove(field) == null ? LuaValue.ZERO : LuaValue.ONE;
                case "HINCRBY" -> {
                    double value = hash(name).getOrDefault(field, LuaValue.ZERO).todouble() + args.checkdouble(4);
                    hash(name).put(field, LuaValue.valueOf(value));
                    yield LuaValue.valueOf(value);
                }
                case "GET" -> strings.getOrDefault(name, LuaValue.FALSE);
                case "SET" -> {
                    strings.put(name, args.arg(3));
                    yield LuaValue.TRUE;
                }
                case "ZADD" -> {
                    zset(name).put(args.checkjstring(4), args.checkdouble(3));
                    yield LuaValue.ONE;
                }
                case "ZREM" -> zset(name).remove(field) == null ? LuaValue.ZERO : LuaValue.ONE;
                case "ZCARD" -> LuaValue.valueOf(zset(name).size());
                case "ZREMRANGEBYSCORE" -> {
                    zset(name).values().removeIf(score -> score <= args.checkdouble(4));
                    yield LuaValue.ONE;
                }
                case "PEXPIRE" -> LuaValue.ONE;
                default -> throw new IllegalArgumentException(command);
            };
        }

        private Map<String, Double> zset(String key) {
            return zsets.computeIfAbsent(key, ignored -> new HashMap<>());
        }
    }
}
