package codes.castled.ServerManager.plugins.reflect

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

class ReflectException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Reflection helpers for reaching into server and plugin internals.
 *
 * Two properties here are load-bearing rather than stylistic:
 *
 *  - **Lookups walk the superclass chain.** A bare `getDeclaredField` against
 *    `PaperPluginManagerImpl` finds nothing, because `plugins`, `lookupNames` and
 *    `listeners` are declared on its superclass `SimplePluginManager`. Returning
 *    null there converts an unload into a silent no-op: the reflective mutations
 *    never run and nothing is logged. Every miss here throws with the hierarchy
 *    attached instead.
 *  - **Cache keys are [Class] objects, never class-name strings.** Keying by name
 *    hands a reloaded plugin a reflective handle whose `declaringClass` belongs to
 *    the previous, now-closed classloader.
 *
 * Cached entries are only created for server-owned classes, which are never
 * unloaded. Plugin classes go through [fieldsUncached] so that scanning plugin
 * state cannot pin a classloader.
 */
object Reflect {

    private val fieldCache = ConcurrentHashMap<Class<*>, Map<String, Field>>()
    private val methodCache = ConcurrentHashMap<Class<*>, MutableMap<String, Method>>()

    private val excludedPrefixes = listOf(
        "java.", "javax.", "jdk.", "sun.", "com.sun.", "kotlin.", "kotlinx."
    )

    fun isExcluded(cls: Class<*>): Boolean {
        val name = cls.name
        if (excludedPrefixes.any { name.startsWith(it) }) return true
        return cls.isPrimitive || cls.isArray || cls.isEnum || cls.isAnnotation
    }

    fun hierarchy(cls: Class<*>): List<Class<*>> {
        val out = ArrayList<Class<*>>()
        var current: Class<*>? = cls
        while (current != null) {
            out.add(current)
            current = current.superclass
        }
        return out
    }

    /** Cached field lookup across the whole hierarchy. For server-owned classes. */
    fun field(cls: Class<*>, name: String): Field? = cachedFields(cls)[name]

    fun fieldOrThrow(cls: Class<*>, name: String): Field =
        field(cls, name) ?: throw ReflectException(
            "No field '$name' on ${cls.name} or any superclass. Walked: " +
                hierarchy(cls).joinToString(" -> ")
        )

    private fun cachedFields(cls: Class<*>): Map<String, Field> =
        fieldCache.getOrPut(cls) { indexFields(cls) }

    /** Cached method lookup by name and parameter types, across the hierarchy. */
    fun method(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
        val key = name + "(" + params.joinToString(",") { it.name } + ")"
        val byName = methodCache.getOrPut(cls) { ConcurrentHashMap() }
        val cached = byName[key]
        if (cached != null) return cached
        val found = findMethod(cls, name, params) ?: return null
        byName[key] = found
        return found
    }

    private fun findMethod(cls: Class<*>, name: String, params: Array<out Class<*>>): Method? {
        for (c in hierarchy(cls)) {
            for (m in c.declaredMethods) {
                if (m.name == name && m.parameterTypes.size == params.size) {
                    if (m.parameterTypes.indices.all { m.parameterTypes[it] == params[it] }) {
                        return makeAccessible(m)
                    }
                }
            }
        }
        return null
    }

    /**
     * All non-synthetic instance and static fields declared anywhere in [cls]'s
     * hierarchy, nearest declaration winning. Never cached: the caller supplies
     * plugin classes and caching would keep their classloaders alive.
     */
    fun fieldsUncached(cls: Class<*>): List<Field> = indexFields(cls).values.toList()

    private fun indexFields(cls: Class<*>): Map<String, Field> {
        val found = LinkedHashMap<String, Field>()
        for (c in hierarchy(cls)) {
            // getDeclaredFields resolves every field type eagerly, so a class that
            // still names a type from a torn-down plugin throws NoClassDefFoundError
            // here. That must cost us this one class, not the whole scan.
            val declared = try {
                c.declaredFields
            } catch (_: Throwable) {
                continue
            }
            for (f in declared) {
                if (f.isSynthetic) continue
                val existing = found.putIfAbsent(f.name, f) ?: f
                // Server internals are private final on an unnamed module; a
                // reflected read/write without this throws IllegalAccessException
                // exactly where we need it to succeed.
                try {
                    existing.trySetAccessible()
                } catch (_: Throwable) {
                    // An unresolvable field type can also fail here; skip the field.
                }
            }
        }
        return found
    }

    private fun makeAccessible(method: Method): Method {
        method.trySetAccessible()
        return method
    }

    fun get(obj: Any, name: String): Any? {
        val f = fieldOrThrow(obj.javaClass, name)
        return f.get(obj)
    }

    fun <T> getOrNull(obj: Any, name: String, type: Class<T>): T? {
        val f = field(obj.javaClass, name) ?: return null
        return try {
            @Suppress("UNCHECKED_CAST")
            f.get(obj) as? T
        } catch (_: Throwable) {
            null
        }
    }

    fun set(obj: Any, name: String, value: Any?) {
        val f = fieldOrThrow(obj.javaClass, name)
        f.set(obj, value)
    }

    /** Sets only if the target still holds [expected]. Returns true when written. */
    fun setIfCurrent(obj: Any, name: String, expected: Any?, value: Any?): Boolean {
        val f = field(obj.javaClass, name) ?: return false
        return try {
            if (f.get(obj) !== expected) return false
            f.set(obj, value)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun clearCaches() {
        fieldCache.clear()
        methodCache.clear()
    }
}
