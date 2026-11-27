package xyz.melodysky.testsupport;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;
import xyz.melodysky.toolchain.J2llHomeResolver;
import xyz.melodysky.toolchain.ManagedZigLocator;
import xyz.melodysky.toolchain.ZigArchiveExtractor;
import xyz.melodysky.toolchain.ZigArchiveMetadata;
import xyz.melodysky.toolchain.ZigArchiveResolver;
import xyz.melodysky.toolchain.ZigArchiveVerifier;
import xyz.melodysky.toolchain.ZigCommandRunner;
import xyz.melodysky.toolchain.ZigDownloader;

/** Resolves the pinned managed Zig used by explicit real-toolchain tests. */
public final class ManagedZigTestSupport {
    public static final String AUTO_PROVISION_PROPERTY = "j2ll.autoProvisionTestZig";
    private static final String CACHE_ROOT_PROPERTY = "j2ll.testZigCacheRoot";
    private static final String GRADLE_OFFLINE_PROPERTY = "j2ll.gradleOffline";

    private ManagedZigTestSupport() {}

    public static AutoCloseable useForDummy() throws IOException {
        return useJ2llHome(resolveJ2llHome(true));
    }

    public static Path realJ2llHome() throws IOException {
        return resolveJ2llHome(autoProvisionEnabled());
    }

    public static Path realZigExecutable() throws IOException {
        Path configured = configuredZigExecutable();
        if (configured != null) {
            return configured;
        }
        Path home = configuredJ2llHome();
        if (home != null) {
            return zigExecutable(home);
        }
        Path pathExecutable = zigOnPath();
        if (pathExecutable != null || !autoProvisionEnabled()) {
            return pathExecutable;
        }
        return zigExecutable(provisionedHome(cacheRoot(), offline()));
    }

    public static AutoCloseable useJ2llHome(Path home) {
        String previous = System.getProperty(J2llHomeResolver.OVERRIDE_PROPERTY);
        System.setProperty(J2llHomeResolver.OVERRIDE_PROPERTY, home.toString());
        return () -> {
            if (previous == null) {
                System.clearProperty(J2llHomeResolver.OVERRIDE_PROPERTY);
            } else {
                System.setProperty(J2llHomeResolver.OVERRIDE_PROPERTY, previous);
            }
        };
    }

    static Path resolveJ2llHome(boolean provision) throws IOException {
        return resolveJ2llHome(configuredJ2llHome(), cacheRoot(), offline(), provision);
    }

    static Path resolveJ2llHome(
            Path explicitHome,
            Path cacheRoot,
            boolean offline,
            boolean provision) throws IOException {
        if (explicitHome != null) {
            Path executable = zigExecutable(explicitHome);
            if (!Files.isRegularFile(executable)) {
                throw new IOException(
                        "configured real j2ll home has no managed Zig executable: " + executable);
            }
            return explicitHome.toAbsolutePath().normalize();
        }
        return provision ? provisionedHome(cacheRoot, offline) : null;
    }

    private static Path provisionedHome(Path cacheRoot, boolean offline) throws IOException {
        ZigArchiveResolver resolver = new ZigArchiveResolver();
        ZigArchiveMetadata archive = resolver.currentHostArchive();
        Path cacheHome = cacheRoot
                .resolve(ZigArchiveResolver.ZIG_VERSION)
                .resolve(archive.archiveName())
                .toAbsolutePath()
                .normalize();
        locator(resolver, offline).ensure(cacheHome);
        return cacheHome;
    }

    private static ManagedZigLocator locator(ZigArchiveResolver resolver, boolean offline) {
        ZigDownloader downloader = offline
                ? (uri, destination) -> {
                    throw new IOException("Gradle offline mode cannot download managed Zig "
                            + ZigArchiveResolver.ZIG_VERSION
                            + "; populate the test cache first: "
                            + destination);
                }
                : ZigDownloader.http();
        return new ManagedZigLocator(
                resolver,
                downloader,
                new ZigArchiveExtractor(),
                ZigArchiveVerifier.sha256(),
                ZigCommandRunner.process(),
                isWindows());
    }

    private static Path configuredJ2llHome() {
        String configured = System.getProperty("j2ll.realHome");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("J2LL_REAL_HOME");
        }
        return configured == null || configured.isBlank()
                ? null
                : Path.of(configured).toAbsolutePath().normalize();
    }

    private static Path configuredZigExecutable() {
        String configured = System.getProperty("j2ll.realZig");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("J2LL_REAL_ZIG");
        }
        return configured == null || configured.isBlank()
                ? null
                : Path.of(configured).toAbsolutePath().normalize();
    }

    private static Path zigOnPath() {
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) {
            return null;
        }
        String executable = isWindows() ? "zig.exe" : "zig";
        return Arrays.stream(path.split(Pattern.quote(File.pathSeparator)))
                .filter(directory -> !directory.isBlank())
                .map(Path::of)
                .map(directory -> directory.resolve(executable))
                .filter(Files::isRegularFile)
                .findFirst()
                .orElse(null);
    }

    private static Path cacheRoot() {
        String configured = System.getProperty(CACHE_ROOT_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        String gradleHome = System.getenv("GRADLE_USER_HOME");
        Path home = gradleHome == null || gradleHome.isBlank()
                ? Path.of(System.getProperty("user.home"), ".gradle")
                : Path.of(gradleHome);
        return home.resolve("caches/j2ll/zig");
    }

    private static boolean autoProvisionEnabled() {
        return Boolean.parseBoolean(System.getProperty(AUTO_PROVISION_PROPERTY, "false"));
    }

    private static boolean offline() {
        return Boolean.parseBoolean(System.getProperty(GRADLE_OFFLINE_PROPERTY, "false"));
    }

    private static Path zigExecutable(Path home) {
        return home.resolve("zig").resolve(isWindows() ? "zig.exe" : "zig");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
