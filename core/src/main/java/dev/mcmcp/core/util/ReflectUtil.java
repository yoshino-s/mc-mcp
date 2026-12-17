package dev.mcmcp.core.util;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Safe reflection utilities for optional mod integrations.
 * Mod classes (FTB Quests, AE2, Curios, GTCEu, JEI, etc.) are unobfuscated across Fabric, Forge, and NeoForge.
 */
public final class ReflectUtil {
    private static final Map<String, Class<?>> CLASS_CACHE = new ConcurrentHashMap<>();

    private ReflectUtil() {}

    public static Class<?> findClass(String className) {
        Class<?> cached = CLASS_CACHE.get(className);
        if (cached != null) return cached;
        try {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            if (cl == null) cl = ReflectUtil.class.getClassLoader();
            Class<?> cls = Class.forName(className, false, cl);
            CLASS_CACHE.put(className, cls);
            return cls;
        } catch (Throwable ignored) {
            try {
                Class<?> cls = Class.forName(className, false, ReflectUtil.class.getClassLoader());
                CLASS_CACHE.put(className, cls);
                return cls;
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    public static boolean hasClass(String className) {
        return findClass(className) != null;
    }

    public static Object invoke(Object target, String methodName, Object... args) {
        if (target == null) return null;
        return invokeOnClass(target.getClass(), target, methodName, args);
    }

    public static Object invoke(Object target, String methodName, Class<?>[] paramTypes, Object... args) {
        if (target == null) return null;
        return invokeOnClassWithTypes(target.getClass(), target, methodName, paramTypes, args);
    }

    public static Object invokeStatic(String className, String methodName, Object... args) {
        Class<?> cls = findClass(className);
        if (cls == null) return null;
        return invokeOnClass(cls, null, methodName, args);
    }

    public static Object invokeStatic(Class<?> cls, String methodName, Object... args) {
        if (cls == null) return null;
        return invokeOnClass(cls, null, methodName, args);
    }

    public static Object invokeStatic(Class<?> cls, String methodName, Class<?>[] paramTypes, Object... args) {
        if (cls == null) return null;
        return invokeOnClassWithTypes(cls, null, methodName, paramTypes, args);
    }

    public static boolean hasMethod(Object target, String methodName) {
        if (target == null || methodName == null) return false;
        Class<?> cur = target.getClass();
        for (Method m : cur.getMethods()) {
            if (m.getName().equals(methodName)) return true;
        }
        while (cur != null && cur != Object.class) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getName().equals(methodName)) return true;
            }
            cur = cur.getSuperclass();
        }
        return false;
    }

    private static Object invokeOnClassWithTypes(Class<?> cls, Object target, String methodName, Class<?>[] paramTypes, Object... args) {
        if (paramTypes != null) {
            boolean allNonNull = true;
            for (Class<?> pt : paramTypes) {
                if (pt == null) {
                    allNonNull = false;
                    break;
                }
            }
            if (allNonNull) {
                try {
                    Method exact = cls.getMethod(methodName, paramTypes);
                    exact.setAccessible(true);
                    return exact.invoke(target, args);
                } catch (Throwable ignored) {
                    Class<?> cur = cls;
                    while (cur != null && cur != Object.class) {
                        try {
                            Method exact = cur.getDeclaredMethod(methodName, paramTypes);
                            exact.setAccessible(true);
                            return exact.invoke(target, args);
                        } catch (NoSuchMethodException ignored2) {
                            cur = cur.getSuperclass();
                        } catch (Throwable ignored3) {
                            break;
                        }
                    }
                }
            }
        }
        return invokeOnClass(cls, target, methodName, args);
    }

    private static Object invokeOnClass(Class<?> cls, Object target, String methodName, Object... args) {
        try {
            Method match = findCompatibleMethod(cls, methodName, args);
            if (match == null) return null;
            match.setAccessible(true);
            return match.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object invokeStrict(Object target, String methodName, Object... args) throws Exception {
        if (target == null) throw new IllegalArgumentException("Target is null for " + methodName);
        Method match = findCompatibleMethod(target.getClass(), methodName, args);
        if (match == null) {
            throw new NoSuchMethodException(target.getClass().getName() + "#" + methodName + " with " + args.length + " args");
        }
        match.setAccessible(true);
        return match.invoke(target, args);
    }

    public static Method findCompatibleMethod(Class<?> cls, String methodName, Object... args) {
        int arity = args == null ? 0 : args.length;
        // Search public methods first (includes interfaces and superclasses)
        Method fallback = null;
        for (Method m : cls.getMethods()) {
            if (!m.getName().equals(methodName) || m.getParameterCount() != arity) continue;
            if (argsMatch(m.getParameterTypes(), args)) {
                return m;
            }
            if (fallback == null) fallback = m;
        }
        // Search declared methods walking class hierarchy
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            for (Method m : cur.getDeclaredMethods()) {
                if (!m.getName().equals(methodName) || m.getParameterCount() != arity) continue;
                if (argsMatch(m.getParameterTypes(), args)) {
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private static boolean argsMatch(Class<?>[] paramTypes, Object[] args) {
        if (args == null) return paramTypes.length == 0;
        for (int i = 0; i < paramTypes.length; i++) {
            Object arg = args[i];
            Class<?> pt = paramTypes[i];
            if (arg == null) {
                if (pt.isPrimitive()) return false;
                continue;
            }
            if (!isAssignable(pt, arg.getClass())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAssignable(Class<?> param, Class<?> actual) {
        if (param.isAssignableFrom(actual)) return true;
        if (param.isPrimitive()) {
            if (param == int.class && (actual == Integer.class)) return true;
            if (param == long.class && (actual == Long.class || actual == Integer.class)) return true;
            if (param == double.class && (actual == Double.class || actual == Float.class || actual == Integer.class || actual == Long.class)) return true;
            if (param == float.class && (actual == Float.class || actual == Integer.class)) return true;
            if (param == boolean.class && actual == Boolean.class) return true;
            if (param == byte.class && actual == Byte.class) return true;
            if (param == short.class && actual == Short.class) return true;
            if (param == char.class && actual == Character.class) return true;
        }
        return false;
    }

    public static Object getField(Object target, String fieldName) {
        if (target == null) return null;
        Class<?> cur = target.getClass();
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    public static Object newInstance(String className, Object... args) {
        return newInstance(findClass(className), args);
    }

    public static Object newInstance(Class<?> cls, Object... args) {
        if (cls == null) return null;
        int arity = args == null ? 0 : args.length;
        try {
            for (var ctor : cls.getConstructors()) {
                if (ctor.getParameterCount() != arity) continue;
                if (argsMatch(ctor.getParameterTypes(), args)) {
                    ctor.setAccessible(true);
                    return ctor.newInstance(args);
                }
            }
            for (var ctor : cls.getDeclaredConstructors()) {
                if (ctor.getParameterCount() != arity) continue;
                if (argsMatch(ctor.getParameterTypes(), args)) {
                    ctor.setAccessible(true);
                    return ctor.newInstance(args);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static Object getStaticField(String className, String fieldName) {
        return getStaticField(findClass(className), fieldName);
    }

    public static Object getStaticField(Class<?> cls, String fieldName) {
        if (cls == null) return null;
        try {
            Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable ignored) {
            try {
                Field f = cls.getField(fieldName);
                f.setAccessible(true);
                return f.get(null);
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    public static String asString(Object obj) {
        return obj == null ? null : obj.toString();
    }

    public static long asLong(Object obj, long def) {
        if (obj instanceof Number n) return n.longValue();
        return def;
    }

    public static int asInt(Object obj, int def) {
        if (obj instanceof Number n) return n.intValue();
        return def;
    }

    public static double asDouble(Object obj, double def) {
        if (obj instanceof Number n) return n.doubleValue();
        return def;
    }

    public static boolean asBoolean(Object obj, boolean def) {
        if (obj instanceof Boolean b) return b;
        return def;
    }
}
