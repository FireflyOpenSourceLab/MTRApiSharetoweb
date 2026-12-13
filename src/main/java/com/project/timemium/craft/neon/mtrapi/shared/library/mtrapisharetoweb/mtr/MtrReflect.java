package com.project.timemium.craft.neon.mtrapi.shared.library.mtrapisharetoweb.mtr;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;

/**
 * 一组容错的反射工具。MTR 的类只存在于运行时，且 3.x / 4.x 包名不同，
 * 因此所有访问都经过这里，缺字段或方法时返回默认值而不是崩服。
 */
public final class MtrReflect {

    private MtrReflect() {
    }

    /** 依次尝试加载类，全部失败返回 null。 */
    public static Class<?> loadClass(String... names) {
        for (String name : names) {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // 尝试下一个候选名
            }
        }
        return null;
    }

    /** 按名字找字段，会沿父类向上查找。 */
    public static Field findField(Class<?> type, String... names) {
        if (type == null) {
            return null;
        }
        for (String name : names) {
            for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                try {
                    Field field = current.getDeclaredField(name);
                    try {
                        field.setAccessible(true);
                    } catch (RuntimeException ignored) {
                        // 某些环境不允许 setAccessible，公开字段仍然可读
                    }
                    return field;
                } catch (NoSuchFieldException ignored) {
                    // 继续向上找
                }
            }
        }
        return null;
    }

    /** 按名字和参数找方法，会沿父类向上查找。 */
    public static Method findMethod(Class<?> type, String name, Class<?>... params) {
        if (type == null) {
            return null;
        }
        try {
            Method method = type.getMethod(name, params);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            // 退回遍历声明方法
        }
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != params.length) {
                    continue;
                }
                Class<?>[] actual = method.getParameterTypes();
                boolean matched = true;
                for (int i = 0; i < params.length; i++) {
                    if (!matches(actual[i], params[i])) {
                        matched = false;
                        break;
                    }
                }
                if (matched) {
                    try {
                        method.setAccessible(true);
                    } catch (RuntimeException ignored) {
                        // 忽略
                    }
                    return method;
                }
            }
        }
        return null;
    }

    private static boolean matches(Class<?> actual, Class<?> expected) {
        if (expected == null) {
            return true;
        }
        return actual == expected || wrap(actual) == wrap(expected) || actual.isAssignableFrom(expected);
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        return Character.class;
    }

    public static Object get(Field field, Object target) {
        if (field == null) {
            return null;
        }
        try {
            return field.get(target);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static Object invoke(Method method, Object target, Object... args) {
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(target, args);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 读取任意字段（按候选名），失败返回 null。 */
    public static Object read(Object target, String... names) {
        if (target == null) {
            return null;
        }
        return get(findField(target.getClass(), names), target);
    }

    public static long readLong(Object target, long def, String... names) {
        Object value = read(target, names);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof Boolean bool) {
            return bool ? 1 : 0;
        }
        return def;
    }

    public static int readInt(Object target, int def, String... names) {
        return (int) readLong(target, def, names);
    }

    public static double readDouble(Object target, double def, String... names) {
        Object value = read(target, names);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return def;
    }

    /** 玩家/实体标识统一转字符串：UUID、String 或带 toString 的对象都能处理。 */
    public static String uuidString(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String string) {
            return string;
        }
        return value.toString();
    }

    public static boolean readBoolean(Object target, boolean def, String... names) {
        Object value = read(target, names);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return def;
    }

    public static String readString(Object target, String def, String... names) {
        Object value = read(target, names);
        return value instanceof String string ? string : def;
    }

    /** 枚举统一转成字符串，null 安全。 */
    public static String enumName(Object value) {
        if (value == null) {
            return "UNKNOWN";
        }
        return value instanceof Enum<?> e ? e.name() : String.valueOf(value);
    }

    public static Collection<?> asCollection(Object value) {
        if (value instanceof Collection<?> collection) {
            return collection;
        }
        if (value instanceof Map<?, ?> map) {
            return map.values();
        }
        return Collections.emptyList();
    }

    public static Map<?, ?> asMap(Object value) {
        return value instanceof Map<?, ?> map ? map : Collections.emptyMap();
    }

    /** 统一取 ID：Map 的 key 可能是 Long，也可能直接是数据对象。 */
    public static long toLong(Object key) {
        if (key instanceof Number number) {
            return number.longValue();
        }
        if (key == null) {
            return 0L;
        }
        return readLong(key, 0L, "id");
    }

    /** Number/Double/Float 统一取 double，用于 MTR 3.x 的 distances（可能是 Double 或 Float）。 */
    public static double toDouble(Object value, double def) {
        return value instanceof Number number ? number.doubleValue() : def;
    }

    public static long idOf(Object target) {
        return readLong(target, 0L, "id");
    }

    public static String nameOf(Object target) {
        return readString(target, "", "name");
    }

    // ---------------------------------------------------------------- getter 调用（MTR 4 core 是 getter 风格）

    /** 按候选方法名调用无参 getter，失败返回 null。 */
    public static Object call(Object target, String... names) {
        if (target == null) {
            return null;
        }
        for (String name : names) {
            final Method method = findMethod(target.getClass(), name);
            if (method != null) {
                final Object value = invoke(method, target);
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    public static long callLong(Object target, long def, String... names) {
        final Object value = call(target, names);
        if (value instanceof Number number) {
            return number.longValue();
        }
        return def;
    }

    public static int callInt(Object target, int def, String... names) {
        return (int) callLong(target, def, names);
    }

    public static double callDouble(Object target, double def, String... names) {
        final Object value = call(target, names);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return def;
    }

    public static String callString(Object target, String def, String... names) {
        final Object value = call(target, names);
        return value instanceof String string ? string : def;
    }

    public static boolean callBoolean(Object target, boolean def, String... names) {
        final Object value = call(target, names);
        if (value instanceof Boolean bool) {
            return bool;
        }
        return def;
    }

    /** 先试 getter，再退回同名字段，兼容 MTR 4 core 的两种暴露方式。 */
    public static String str(Object target, String def, String... names) {
        if (target == null) {
            return def;
        }
        final String fromGetter = callString(target, "\u0000", names);
        if (!"\u0000".equals(fromGetter)) {
            return fromGetter;
        }
        return readString(target, def, names);
    }

    public static long lng(Object target, long def, String... names) {
        if (target == null) {
            return def;
        }
        final Object value = call(target, names);
        if (value instanceof Number number) {
            return number.longValue();
        }
        return readLong(target, def, names);
    }

    public static boolean flag(Object target, boolean def, String... names) {
        if (target == null) {
            return def;
        }
        final Object value = call(target, names);
        if (value instanceof Boolean bool) {
            return bool;
        }
        return readBoolean(target, def, names);
    }


    /** 取出异常链里最有信息量的那条消息。 */
    public static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isEmpty() ? current.getClass().getSimpleName() : message;
    }
}
