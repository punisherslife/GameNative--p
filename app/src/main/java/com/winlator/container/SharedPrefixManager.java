package com.winlator.container;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;

/**
 * Opt-in sharing of the writable prefix only. Each game's .container remains independent.
 * A private pool outside the per-game directories keeps shared data safe from normal
 * game/container deletion. Original prefixes are retained until the user restores them.
 */
public final class SharedPrefixManager {
    private static final String POOL = ".gn-shared-prefixes";
    private static final String BACKUP = ".wine-before-sharing";
    private static final String PENDING = ".wine-sharing-link";
    private static final String[] MARKERS = {
        "appVersion", "imgVersion", "appliedContainerVariant", "appliedWineVersion",
        "dxwrapper", "wincomponents", "audioDriver", "graphicsDriver",
        "graphicsDriverAdreno", "desktopTheme", "startupSelection",
        "xaudioDllsExtracted", "openal_dlls"
    };

    private SharedPrefixManager() {}

    private static Path wine(Container c) {
        return new File(c.getRootDir(), ".wine").toPath();
    }

    private static Path backup(Container c) {
        return new File(c.getRootDir(), BACKUP).toPath();
    }

    private static Path group(Container c) throws IOException {
        Path link = wine(c);
        if (!Files.isSymbolicLink(link)) return null;
        Path target = Files.readSymbolicLink(link);
        if (target.isAbsolute() || target.getNameCount() != 4 ||
                !target.getName(0).toString().equals("..") ||
                !target.getName(1).toString().equals(POOL) ||
                !target.getName(3).toString().equals("wine")) return null;
        try {
            UUID.fromString(target.getName(2).toString());
        } catch (IllegalArgumentException ex) { return null; }
        return link.getParent().resolve(target).normalize().getParent();
    }

    public static boolean isLinked(Container c) {
        return c != null && isLinkedRoot(c.getRootDir());
    }

    public static boolean isLinkedRoot(File root) {
        if (root == null) return false;
        Path p = new File(root, ".wine").toPath();
        try {
            if (Files.isSymbolicLink(p)) {
                Path target = Files.readSymbolicLink(p);
                return !target.isAbsolute() && target.getNameCount() == 4 &&
                    target.getName(0).toString().equals("..") &&
                    target.getName(1).toString().equals(POOL) &&
                    target.getName(3).toString().equals("wine");
            }
        } catch (IOException ignored) {}
        return false;
    }

    public static boolean canShare(Container source, Container target) {
        return source != null && target != null && !source.id.equals(target.id)
            && Container.RUNTIME_WINE.equals(source.getRuntime())
            && Container.RUNTIME_WINE.equals(target.getRuntime())
            && Objects.equals(source.getWineVersion(), target.getWineVersion())
            && Objects.equals(source.getContainerVariant(), target.getContainerVariant())
            && Objects.equals(source.getBasePrefix(), target.getBasePrefix())
            && !source.getExtra("appVersion").isEmpty()
            && !target.getExtra("appVersion").isEmpty()
            && Files.isRegularFile(wine(source).resolve("user.reg"))
            && Files.isRegularFile(wine(target).resolve("user.reg"))
            && !Files.isSymbolicLink(wine(target))
            && !Files.exists(backup(target))
            && (!Files.isSymbolicLink(wine(source)) || isLinked(source));
    }

    private static Properties read(Path path) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(path)) { p.load(in); }
        return p;
    }

    private static void write(Path path, Properties p) throws IOException {
        Path tmp = Files.createTempFile(path.getParent(), "state-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) { p.store(out, "GameNative shared prefix"); }
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    private static void attach(Container c, Path group) throws IOException {
        Path wine = wine(c);
        Path backup = backup(c);
        Path pending = wine.resolveSibling(PENDING);
        if (Files.isSymbolicLink(wine) || Files.exists(backup) || Files.exists(pending, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new IOException("An original prefix or pending link already exists. Restore it first.");
        saveMarkers(c, wine.getParent(), ".wine-before-sharing.properties");
        Files.createSymbolicLink(pending, wine.getParent().relativize(group.resolve("wine")));
        boolean moved = false;
        try {
            Files.move(wine, backup);
            moved = true;
            Files.move(pending, wine);
        } catch (IOException e) {
            if (moved && !Files.exists(wine, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                Files.move(backup, wine);
            throw e;
        } finally { Files.deleteIfExists(pending); }
    }

    public static synchronized void share(Container source, Container target) throws IOException {
        if (!canShare(source, target)) throw new IOException("Both games need initialized, matching Wine containers.");
        if (!source.getRootDir().getCanonicalFile().getParentFile().equals(target.getRootDir().getCanonicalFile().getParentFile()))
            throw new IOException("Containers must be stored in the same home directory.");
        Path group = group(source);
        if (group == null) {
            Path pool = source.getRootDir().toPath().getParent().resolve(POOL);
            Files.createDirectories(pool);
            group = Files.createDirectory(pool.resolve(UUID.randomUUID().toString()));
            Path sharedWine = group.resolve("wine");
            if (!ContainerOverlay.copyTree(wine(source).toFile(), sharedWine.toFile(), false)
                    || !Files.isRegularFile(sharedWine.resolve("user.reg")))
                throw new IOException("Could not copy the source prefix. Original data was not changed.");
            Properties config = new Properties();
            config.setProperty("wine", source.getWineVersion());
            config.setProperty("variant", source.getContainerVariant());
            write(group.resolve("config.properties"), config);
            saveMarkers(source, group);
            attach(source, group);
        } else {
            validate(source);
        }
        try {
            attach(target, group);
        } catch (IOException e) {
            throw new IOException("Could not attach the second game. Its original prefix was retained; the first game may already be linked.", e);
        }
    }

    /** Restore the original independent prefix. Shared progress is retained in the pool. */
    public static synchronized void restore(Container c) throws IOException {
        Path link = wine(c);
        Path original = backup(c);
        if (!Files.isDirectory(original) || Files.isSymbolicLink(original))
            throw new IOException("No original prefix backup was found.");
        Path group = group(c);
        if (group == null && Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Not a shared prefix.");
        Path oldTarget = group == null ? null : Files.readSymbolicLink(link);
        if (group != null) Files.delete(link);
        try {
            Files.move(original, link);
        } catch (IOException e) {
            if (oldTarget != null) Files.createSymbolicLink(link, oldTarget);
            throw e;
        }
        Files.deleteIfExists(link.resolveSibling(PENDING));
        Path originalMarkers = link.resolveSibling(".wine-before-sharing.properties");
        if (Files.isRegularFile(originalMarkers)) {
            Properties p = read(originalMarkers);
            for (String key : MARKERS) c.putExtra(key, p.getProperty(key));
            Files.deleteIfExists(originalMarkers);
        }
        c.saveData();
    }

    public static boolean canRestore(Container c) {
        return c != null && Files.isDirectory(backup(c)) &&
            (isLinked(c) || !Files.exists(wine(c), java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    public static void validate(Container c) throws IOException {
        Path group = group(c);
        if (group == null) {
            if (canRestore(c)) throw new IOException("Incomplete prefix link; restore the original prefix first.");
            return;
        }
        if (!Files.isRegularFile(group.resolve("wine/user.reg"))) throw new IOException("Shared Wine prefix is missing; restore the original prefix.");
        Properties p = read(group.resolve("config.properties"));
        if (!Container.RUNTIME_WINE.equals(c.getRuntime()) ||
                !Objects.equals(p.getProperty("wine"), c.getWineVersion()) ||
                !Objects.equals(p.getProperty("variant"), c.getContainerVariant()))
            throw new IOException("Restore the original prefix before changing the Wine version or runtime.");
    }

    public static boolean allowsConfig(Container c, String wine, String variant) {
        if (!isLinked(c)) return true;
        try {
            Path group = group(c);
            if (group == null) return false;
            Properties p = read(group.resolve("config.properties"));
            return Objects.equals(wine, p.getProperty("wine")) && Objects.equals(variant, p.getProperty("variant"));
        } catch (IOException e) { return false; }
    }

    public static void beginLaunch(Container c) throws IOException {
        validate(c);
        Path group = group(c);
        if (group == null) return;
        Properties p = read(group.resolve("markers.properties"));
        for (String key : MARKERS) c.putExtra(key, p.getProperty(key));
    }

    public static void finishLaunch(Container c) throws IOException {
        Path group = group(c);
        if (group != null) saveMarkers(c, group);
    }

    private static void saveMarkers(Container c, Path group) throws IOException {
        saveMarkers(c, group, "markers.properties");
    }

    private static void saveMarkers(Container c, Path group, String fileName) throws IOException {
        Properties p = new Properties();
        for (String key : MARKERS) {
            String value = c.getExtra(key);
            if (!value.isEmpty()) p.setProperty(key, value);
        }
        write(group.resolve(fileName), p);
    }
}
