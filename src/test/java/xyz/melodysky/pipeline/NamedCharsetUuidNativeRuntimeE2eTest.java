package xyz.melodysky.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.melodysky.config.ConfigLoader;
import xyz.melodysky.testsupport.DifferentialHarness;
import xyz.melodysky.testsupport.RealJ2llHostTestSupport;

class NamedCharsetUuidNativeRuntimeE2eTest {
    @TempDir
    Path temp;

    @Test
    void namedCharsetAndUuidBridgesPreserveJvmSemanticsAndLocalReferences() throws Exception {
        Path home = RealJ2llHostTestSupport.configuredHome();
        assumeTrue(home != null && Files.isRegularFile(RealJ2llHostTestSupport.zigExecutable(home)),
                "set -Dj2ll.realHome=<distribution containing zig/zig(.exe)> for real-host E2E");
        Path input = fixtureJar();
        JsonObject json = JsonParser.parseString(Files.readString(
                Path.of("docs/examples/minimal-config.json"))).getAsJsonObject();
        json.addProperty("jarFile", input.toString());
        json.add("target", JsonParser.parseString(RealJ2llHostTestSupport.hostTargetJson()));
        json.getAsJsonObject("protection").addProperty("seed", "named-charset-uuid-e2e");
        JsonArray selected = new JsonArray();
        for (String method : List.of(
                "encode!(Ljava/lang/String;Ljava/lang/String;)[B",
                "decode!([BLjava/lang/String;)Ljava/lang/String;",
                "uuidToString!(Ljava/util/UUID;)Ljava/lang/String;",
                "protectedEncode!(Ljava/lang/String;Ljava/lang/String;)[B",
                "protectedDecode!([BLjava/lang/String;)Ljava/lang/String;",
                "roundTripLoop!(Ljava/lang/String;I)Ljava/lang/String;")) {
            selected.add("pkg/NamedCharsetUuidOps#" + method);
        }
        json.add("whiteList", selected);
        var config = new ConfigLoader().load(json, temp).config().orElseThrow();
        Path workspace = temp.resolve("out/charset-uuid");
        MainlinePipelineResult result;
        try (AutoCloseable ignored = RealJ2llHostTestSupport.useHome(home)) {
            // The default overload rejects any skipped method, so this also verifies the final outcome.
            result = new MainlinePipeline().run(config, workspace);
        }
        assertTrue(result.successful(), result.diagnostics().toString());
        JsonArray methods = JsonParser.parseString(Files.readString(
                workspace.resolve("reports/lowering-report.json")))
                .getAsJsonObject().getAsJsonArray("requestedMethods");
        assertEquals(selected.size(), methods.size());
        for (var entry : methods) {
            JsonObject method = entry.getAsJsonObject();
            assertEquals("nativeLowered", method.get("status").getAsString(), method.toString());
            assertEquals("LLVM_NATIVE_PATH", method.get("nativeImplementationPath").getAsString());
        }
        var differential = new DifferentialHarness().compareOriginalToOutputJar(
                input, result.outputJar(), "pkg.NamedCharsetUuidMain", List.of("-Xcheck:jni"));
        assertEquals(0, differential.originalRun().exitCode(), differential.originalRun().stderr());
        assertEquals(0, differential.outputRun().exitCode(), differential.outputRun().stderr());
        assertEquals(differential.originalRun().stdout(), differential.outputRun().stdout());
        assertEquals("ok\n", differential.outputRun().stdout());
        assertFalse(differential.outputRun().stderr().contains("WARNING in native method"),
                differential.outputRun().stderr());
    }

    private Path fixtureJar() throws Exception {
        Path source = temp.resolve("src/pkg/NamedCharsetUuidOps.java");
        Path classes = temp.resolve("classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(source, """
                package pkg;
                import java.io.UnsupportedEncodingException;
                import java.util.Arrays;
                import java.util.UUID;

                public final class NamedCharsetUuidOps {
                    public static byte[] encode(String text, String charset) throws UnsupportedEncodingException {
                        return text.getBytes(charset);
                    }
                    public static String decode(byte[] bytes, String charset) throws UnsupportedEncodingException {
                        return new String(bytes, charset);
                    }
                    public static String uuidToString(UUID uuid) {
                        return uuid.toString();
                    }
                    public static byte[] protectedEncode(String text, String charset) {
                        try { return text.getBytes(charset); }
                        catch (UnsupportedEncodingException e) { return null; }
                    }
                    public static String protectedDecode(byte[] bytes, String charset) {
                        try { return new String(bytes, charset); }
                        catch (UnsupportedEncodingException e) { return "unsupported"; }
                    }
                    public static String roundTripLoop(String text, int count) throws UnsupportedEncodingException {
                        for (int i = 0; i < count; i++) {
                            text = new String(text.getBytes("UTF-8"), "UTF-8");
                        }
                        return text;
                    }
                }
                class NamedCharsetUuidMain {
                    interface Operation { void run() throws Exception; }
                    static void check(boolean value) {
                        if (!value) throw new AssertionError();
                    }
                    static void expect(Class<? extends Throwable> type, Operation operation) throws Exception {
                        try { operation.run(); }
                        catch (Throwable failure) {
                            if (type.isInstance(failure)) return;
                            throw new AssertionError(failure);
                        }
                        throw new AssertionError("missing exception " + type);
                    }
                    public static void main(String[] args) throws Exception {
                        String text = "A\\u0000\\u4e2d\\ud83d\\ude00";
                        for (String charset : new String[] {"UTF-8", "UTF-16BE", "ISO-8859-1"}) {
                            byte[] expected = text.getBytes(charset);
                            check(Arrays.equals(expected, NamedCharsetUuidOps.encode(text, charset)));
                            check(new String(expected, charset).equals(NamedCharsetUuidOps.decode(expected, charset)));
                        }
                        check(NamedCharsetUuidOps.encode("", "UTF-8").length == 0);
                        check(NamedCharsetUuidOps.decode(new byte[0], "UTF-8").isEmpty());
                        byte[] malformed = {(byte) 0xc3, 0x28};
                        check(new String(malformed, "UTF-8").equals(NamedCharsetUuidOps.decode(malformed, "UTF-8")));
                        String unpaired = "\\ud800";
                        check(Arrays.equals(unpaired.getBytes("UTF-8"), NamedCharsetUuidOps.encode(unpaired, "UTF-8")));
                        for (String invalid : new String[] {"j2ll-no-such-charset", "!invalid!"}) {
                            expect(UnsupportedEncodingException.class, () -> NamedCharsetUuidOps.encode(text, invalid));
                            expect(UnsupportedEncodingException.class, () -> NamedCharsetUuidOps.decode(malformed, invalid));
                            check(NamedCharsetUuidOps.protectedEncode(text, invalid) == null);
                            check("unsupported".equals(NamedCharsetUuidOps.protectedDecode(malformed, invalid)));
                        }
                        expect(NullPointerException.class, () -> NamedCharsetUuidOps.encode(null, "UTF-8"));
                        expect(NullPointerException.class, () -> NamedCharsetUuidOps.encode(text, null));
                        expect(NullPointerException.class, () -> NamedCharsetUuidOps.decode(null, "UTF-8"));
                        expect(NullPointerException.class, () -> NamedCharsetUuidOps.decode(malformed, null));
                        expect(NullPointerException.class, () -> NamedCharsetUuidOps.protectedEncode(text, null));
                        expect(NullPointerException.class, () -> NamedCharsetUuidOps.protectedDecode(malformed, null));
                        for (UUID uuid : new UUID[] {new UUID(0L, 0L), new UUID(-1L, -1L),
                                new UUID(0x0123456789abcdefL, 0xfedcba9876543210L)}) {
                            check(uuid.toString().equals(NamedCharsetUuidOps.uuidToString(uuid)));
                        }
                        expect(NullPointerException.class, () -> NamedCharsetUuidOps.uuidToString(null));
                        check(text.equals(NamedCharsetUuidOps.roundTripLoop(text, 4096)));
                        check(text.equals(NamedCharsetUuidOps.roundTripLoop(text, 0)));
                        System.out.println("ok");
                    }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(
                null, null, null, "--release", "17", "-d", classes.toString(), source.toString()));
        Path jar = temp.resolve("charset-uuid.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar));
                var paths = Files.walk(classes)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                output.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                output.write(Files.readAllBytes(file));
                output.closeEntry();
            }
        }
        return jar;
    }
}
