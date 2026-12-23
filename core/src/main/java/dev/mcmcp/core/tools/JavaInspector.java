package dev.mcmcp.core.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Read-only class metadata and bounded platform-thread snapshots for mod debugging. */
public final class JavaInspector {
    private static final Pattern IDENTIFIER = Pattern.compile("\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*");

    private JavaInspector() {}

    public static JsonObject inspect(String className, String query, boolean inherited, int limit, int offset) {
        String name = className == null ? "" : className.trim();
        if (name.isEmpty() || name.length() > 1024 ||
                Arrays.stream(name.split("\\.", -1)).anyMatch(part -> !IDENTIFIER.matcher(part).matches())) {
            throw new IllegalArgumentException("Expected a binary Java class name, using $ for nested classes.");
        }

        Class<?> type;
        try {
            type = Class.forName(name, false, JavaInspector.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("Class not found in the game runtime: " + name);
        } catch (LinkageError | SecurityException e) {
            throw new IllegalArgumentException("Cannot load " + name + " (" + e.getClass().getSimpleName() + ")");
        }

        JsonObject out = new JsonObject();
        out.addProperty("class_name", type.getName());
        out.addProperty("kind", kind(type));
        out.addProperty("modifiers", Modifier.toString(type.getModifiers()));
        ClassLoader loader = type.getClassLoader();
        out.addProperty("class_loader", loader == null ? "bootstrap" : loader.getClass().getName());
        out.addProperty("module", Objects.toString(type.getModule().getName(), "unnamed"));

        List<Class<?>> owners = new ArrayList<>();
        Set<Class<?>> interfaces = new LinkedHashSet<>();
        JsonArray parents = new JsonArray();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            if (c == type || inherited) owners.add(c);
            if (c != type) parents.add(c.getName());
            collectInterfaces(c, interfaces);
        }
        out.add("superclasses", parents);
        JsonArray names = new JsonArray();
        interfaces.forEach(i -> names.add(i.getName()));
        out.add("interfaces", names);
        if (inherited) owners.addAll(interfaces);

        String filter = normalize(query);
        List<JsonObject> matched = new ArrayList<>();
        JsonArray warnings = new JsonArray();
        for (Class<?> owner : owners) {
            List<JsonObject> rows = new ArrayList<>();
            if (owner == type) {
                readSection(owner, "constructors", warnings, () -> {
                    for (Constructor<?> c : owner.getDeclaredConstructors()) rows.add(executable(c));
                });
            }
            readSection(owner, "fields", warnings, () -> {
                for (Field f : owner.getDeclaredFields()) {
                    if (!visible(type, owner, f.getModifiers())) continue;
                    JsonObject row = member("field", owner, f.getName(), f.getModifiers(), f.toGenericString());
                    row.addProperty("type", f.getType().getTypeName());
                    if (f.isSynthetic()) row.addProperty("synthetic", true);
                    rows.add(row);
                }
            });
            readSection(owner, "methods", warnings, () -> {
                for (Method m : owner.getDeclaredMethods()) {
                    if (!visible(type, owner, m.getModifiers())) continue;
                    if (owner != type && owner.isInterface() && Modifier.isStatic(m.getModifiers())) continue;
                    rows.add(executable(m));
                }
            });
            readSection(owner, "nested classes", warnings, () -> {
                for (Class<?> c : owner.getDeclaredClasses()) {
                    if (!visible(type, owner, c.getModifiers())) continue;
                    JsonObject row = member("nested_class", owner, c.getName(), c.getModifiers(), c.toGenericString());
                    row.addProperty("class_kind", kind(c));
                    rows.add(row);
                }
            });
            rows.sort(Comparator.comparing((JsonObject row) -> row.get("kind").getAsString())
                    .thenComparing(row -> row.get("name").getAsString())
                    .thenComparing(row -> row.get("signature").getAsString()));
            for (JsonObject row : rows) {
                String signature = row.get("signature").getAsString().replace(owner.getName() + ".", "");
                if (filter.isEmpty() || normalize(signature).contains(filter)
                        || normalize(row.get("name").getAsString()).contains(filter)) matched.add(row);
            }
        }
        if (warnings.size() > 0) out.add("warnings", warnings);
        JsonArray members = new JsonArray();
        page(out, matched, limit, offset).forEach(members::add);
        out.add("members", members);
        return out;
    }

    private static void collectInterfaces(Class<?> c, Set<Class<?>> interfaces) {
        for (Class<?> i : c.getInterfaces()) {
            if (interfaces.add(i)) collectInterfaces(i, interfaces);
        }
    }

    private static String kind(Class<?> c) {
        if (c.isAnnotation()) return "annotation";
        if (c.isInterface()) return "interface";
        if (c.isEnum()) return "enum";
        return c.isRecord() ? "record" : "class";
    }

    private static boolean visible(Class<?> type, Class<?> owner, int modifiers) {
        return owner == type || Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers)
                || (!Modifier.isPrivate(modifiers) && type.getModule() == owner.getModule()
                    && type.getPackageName().equals(owner.getPackageName()));
    }

    // Optional mod dependencies can be missing from one category of signatures.
    private static void readSection(Class<?> owner, String section, JsonArray warnings, Runnable read) {
        try {
            read.run();
        } catch (LinkageError | TypeNotPresentException | SecurityException e) {
            warnings.add(owner.getName() + " " + section + " incomplete (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static JsonObject member(String kind, Class<?> owner, String name, int modifiers, String signature) {
        JsonObject row = new JsonObject();
        row.addProperty("kind", kind);
        row.addProperty("declaring_class", owner.getName());
        row.addProperty("name", name);
        row.addProperty("modifiers", Modifier.toString(modifiers));
        row.addProperty("signature", signature);
        return row;
    }

    private static JsonObject executable(Executable e) {
        boolean ctor = e instanceof Constructor<?>;
        int mask = ctor ? Modifier.constructorModifiers() : Modifier.methodModifiers();
        JsonObject row = member(ctor ? "constructor" : "method", e.getDeclaringClass(),
                ctor ? "<init>" : e.getName(), e.getModifiers() & mask, e.toGenericString());
        JsonArray params = new JsonArray();
        for (Class<?> param : e.getParameterTypes()) params.add(param.getTypeName());
        row.add("parameter_types", params);
        if (e instanceof Method m) {
            row.addProperty("return_type", m.getReturnType().getTypeName());
            if (m.isBridge()) row.addProperty("bridge", true);
            if (m.isDefault()) row.addProperty("default", true);
        }
        if (e.isSynthetic()) row.addProperty("synthetic", true);
        if (e.isVarArgs()) row.addProperty("varargs", true);
        return row;
    }

    public static JsonObject threads(String query, boolean stacks, int maxFrames, int limit, int offset) {
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        String filter = normalize(query);
        List<ThreadInfo> matched = Arrays.stream(bean.getThreadInfo(bean.getAllThreadIds(), 0))
                .filter(Objects::nonNull)
                .filter(info -> normalize(info.getThreadName()).contains(filter))
                .sorted(Comparator.comparingLong(ThreadInfo::getThreadId)).toList();
        JsonObject out = new JsonObject();
        List<ThreadInfo> page = page(out, matched, limit, offset);
        int depth = Math.max(1, Math.min(maxFrames, 64));
        // Fetch frames only for the selected page. A thread can exit between the two reads.
        ThreadInfo[] traces = stacks ? bean.getThreadInfo(page.stream().mapToLong(ThreadInfo::getThreadId).toArray(), depth + 1) : null;
        JsonArray threads = new JsonArray();
        for (int i = 0; i < page.size(); i++) {
            ThreadInfo info = traces == null || traces[i] == null ? page.get(i) : traces[i];
            JsonObject row = new JsonObject();
            row.addProperty("id", info.getThreadId());
            row.addProperty("name", info.getThreadName());
            row.addProperty("state", info.getThreadState().name());
            row.addProperty("daemon", info.isDaemon());
            row.addProperty("priority", info.getPriority());
            row.addProperty("blocked_count", info.getBlockedCount());
            row.addProperty("waited_count", info.getWaitedCount());
            if (stacks) {
                JsonArray frames = new JsonArray();
                StackTraceElement[] trace = info.getStackTrace();
                for (int j = 0; j < Math.min(trace.length, depth); j++) {
                    StackTraceElement frame = trace[j];
                    JsonObject f = new JsonObject();
                    f.addProperty("class_name", frame.getClassName());
                    f.addProperty("method", frame.getMethodName());
                    if (frame.getLineNumber() >= 0) f.addProperty("line", frame.getLineNumber());
                    if (frame.isNativeMethod()) f.addProperty("native", true);
                    frames.add(f);
                }
                row.add("frames", frames);
                row.addProperty("truncated", trace.length > depth);
                if (traces[i] == null) row.addProperty("exited", true);
            }
            threads.add(row);
        }
        out.add("threads", threads);
        return out;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static <T> List<T> page(JsonObject out, List<T> rows, int limit, int offset) {
        offset = Math.max(0, offset);
        int start = Math.min(rows.size(), offset);
        int count = Math.min(rows.size() - start, Math.max(1, Math.min(limit, 100)));
        out.addProperty("total_matched", rows.size());
        out.addProperty("offset", offset);
        out.addProperty("returned", count);
        out.addProperty("has_more", start + count < rows.size());
        return rows.subList(start, start + count);
    }
}
