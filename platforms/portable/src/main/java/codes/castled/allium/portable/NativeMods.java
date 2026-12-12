package codes.castled.allium.portable;

import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Loaded mod metadata and the classes each mod can contribute to the command dispatcher. */
public final class NativeMods {
    public static final class Mod {
        public final String id;
        public final String name;
        public final String version;
        private final Predicate<String> contains;
        private final boolean nested;
        private final String artifact;

        private Mod(String id, String name, String version, Predicate<String> contains, boolean nested, String artifact) {
            this.id = id;
            this.name = name;
            this.version = version;
            this.contains = contains;
            this.nested = nested;
            this.artifact = artifact;
        }
    }

    private static final class Loaded {
        private static final NativeMods CATALOG = new NativeMods(discover());
    }

    private final List<Mod> mods;
    private final Map<String, String> ownerByClass = new ConcurrentHashMap<>();

    private NativeMods(List<Mod> mods) {
        mods.sort(Comparator.comparing(mod -> mod.name, String.CASE_INSENSITIVE_ORDER));
        this.mods = Collections.unmodifiableList(mods);
    }

    public static NativeMods loaded() {
        return Loaded.CATALOG;
    }

    public List<Mod> installed() {
        List<Mod> installed = new ArrayList<>();
        for (Mod mod : mods) {
            if (!mod.nested && !"minecraft".equals(mod.id) && !"java".equals(mod.id)
                    && !"fabricloader".equals(mod.id) && !"neoforge".equals(mod.id)) installed.add(mod);
        }
        return installed;
    }

    public Mod byId(String id) {
        for (Mod mod : mods) if (mod.id.equalsIgnoreCase(id)) return mod;
        return null;
    }

    public String ownerOf(Class<?> implementation) {
        String name = implementation.getName();
        int lambda = name.indexOf("$$Lambda");
        if (lambda >= 0) name = name.substring(0, lambda);
        return ownerByClass.computeIfAbsent(name, type -> findOwner(type, implementation));
    }

    private String findOwner(String type, Class<?> implementation) {
        if (type.startsWith("net.minecraft.")) return "minecraft";
        if (type.startsWith("codes.castled.allium.")) return "allium";
        CodeSource source = implementation.getProtectionDomain().getCodeSource();
        URL url = source == null ? null : source.getLocation();
        if (url != null) {
            String path = url.getPath();
            for (Mod mod : mods) {
                if (mod.artifact != null && (path.equals(mod.artifact) || path.startsWith(mod.artifact + "#")
                        || path.startsWith(mod.artifact + "%23") || path.startsWith(mod.artifact + "!/"))) {
                    return mod.id;
                }
            }
        }
        String resource = type.replace('.', '/') + ".class";
        for (Mod mod : mods) {
            if (mod.contains.test(resource)) return mod.id;
        }
        // LuckPerms' NeoForge bootstrap loads the command implementation from its embedded JAR.
        if (type.startsWith("me.lucko.luckperms.") && byId("luckperms") != null) return "luckperms";
        return "";
    }

    private static List<Mod> discover() {
        try {
            return fabricMods();
        } catch (ClassNotFoundException noFabric) {
            try {
                return neoForgeMods();
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                return new ArrayList<>();
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return new ArrayList<>();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Mod> fabricMods() throws ReflectiveOperationException {
        Class<?> loader = Class.forName("net.fabricmc.loader.api.FabricLoader");
        Class<?> container = Class.forName("net.fabricmc.loader.api.ModContainer");
        Class<?> metadata = Class.forName("net.fabricmc.loader.api.metadata.ModMetadata");
        Class<?> version = Class.forName("net.fabricmc.loader.api.Version");
        Method meta = container.getMethod("getMetadata");
        Method id = metadata.getMethod("getId");
        Method name = metadata.getMethod("getName");
        Method number = metadata.getMethod("getVersion");
        Method friendly = version.getMethod("getFriendlyString");
        Method roots = container.getMethod("getRootPaths");
        Method parent = container.getMethod("getContainingMod");

        List<Mod> mods = new ArrayList<>();
        Object instance = loader.getMethod("getInstance").invoke(null);
        for (Object loaded : (Iterable<?>) loader.getMethod("getAllMods").invoke(instance)) {
            Object info = meta.invoke(loaded);
            Collection<Path> paths = (Collection<Path>) roots.invoke(loaded);
            mods.add(new Mod((String) id.invoke(info), (String) name.invoke(info),
                    (String) friendly.invoke(number.invoke(info)),
                    resource -> paths.stream().anyMatch(root -> Files.isRegularFile(root.resolve(resource))),
                    ((java.util.Optional<?>) parent.invoke(loaded)).isPresent(), null));
        }
        return mods;
    }

    private static List<Mod> neoForgeMods() throws ReflectiveOperationException {
        Class<?> list = Class.forName("net.neoforged.fml.ModList");
        Class<?> info = Class.forName("net.neoforged.neoforgespi.language.IModInfo");
        Class<?> fileInfo = Class.forName("net.neoforged.neoforgespi.language.IModFileInfo");
        Class<?> file = Class.forName("net.neoforged.neoforgespi.locating.IModFile");
        Method id = info.getMethod("getModId");
        Method name = info.getMethod("getDisplayName");
        Method version = info.getMethod("getVersion");
        Method owningFile = info.getMethod("getOwningFile");
        Method getFile = fileInfo.getMethod("getFile");
        Method getFilePath = file.getMethod("getFilePath");
        List<Mod> mods = new ArrayList<>();
        Object instance = list.getMethod("get").invoke(null);
        for (Object loaded : (Iterable<?>) list.getMethod("getMods").invoke(instance)) {
            Object owner = owningFile.invoke(loaded);
            Object modFile = owner == null ? null : getFile.invoke(owner);
            Predicate<String> contains = modFile == null ? resource -> false : neoForgeResources(file, modFile);
            Path path = modFile == null ? null : (Path) getFilePath.invoke(modFile);
            mods.add(new Mod((String) id.invoke(loaded), (String) name.invoke(loaded), version.invoke(loaded).toString(),
                    contains, false, path == null ? null : path.toUri().getRawPath()));
        }
        return mods;
    }

    private static Predicate<String> neoForgeResources(Class<?> file, Object modFile) {
        try {
            Method getContents = file.getMethod("getContents");
            Object contents = getContents.invoke(modFile);
            Method contains = getContents.getReturnType().getMethod("containsFile", String.class);
            return resource -> containsResource(contents, contains, resource);
        } catch (NoSuchMethodException olderLoader) {
            try {
                Method getJar = file.getMethod("getSecureJar");
                Object jar = getJar.invoke(modFile);
                Method find = getJar.getReturnType().getMethod("findFile", String.class);
                return resource -> containsResource(jar, find, resource);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                return resource -> false;
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return resource -> false;
        }
    }

    private static boolean containsResource(Object content, Method lookup, String resource) {
        try {
            Object result = lookup.invoke(content, resource);
            return result instanceof Boolean ? (Boolean) result : ((java.util.Optional<?>) result).isPresent();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
        }
    }
}
