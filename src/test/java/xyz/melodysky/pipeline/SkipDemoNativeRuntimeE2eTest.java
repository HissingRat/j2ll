package xyz.melodysky.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.melodysky.config.ConfigLoader;
import xyz.melodysky.testsupport.DifferentialHarness;
import xyz.melodysky.testsupport.RealJ2llHostTestSupport;

class SkipDemoNativeRuntimeE2eTest {
    @TempDir
    Path temp;

    @Test
    void lowersGuardedCallsAndRunsTheLambdaOnTheInvokingThread() throws Exception {
        Path home = RealJ2llHostTestSupport.configuredHome();
        assumeTrue(home != null && Files.isRegularFile(RealJ2llHostTestSupport.zigExecutable(home)));
        Path input = fixtureJar();
        var json = JsonParser.parseString(Files.readString(Path.of("docs/examples/minimal-config.json")))
                .getAsJsonObject();
        json.addProperty("jarFile", input.toString());
        json.add("target", JsonParser.parseString(RealJ2llHostTestSupport.hostTargetJson()));
        json.getAsJsonObject("protection").addProperty("seed", "skip-demo");
        JsonArray selected = new JsonArray();
        selected.add("demo/SkipDemo");
        json.add("whiteList", selected);
        var config = new ConfigLoader().load(json, temp).config().orElseThrow();
        Path workspace = temp.resolve("workspace");
        MainlinePipelineResult result;
        try (var ignored = RealJ2llHostTestSupport.useHome(home)) {
            result = new MainlinePipeline().run(config, workspace);
        }
        assertTrue(result.successful(), result.diagnostics().toString());
        var report = JsonParser.parseString(Files.readString(workspace.resolve("reports/lowering-report.json")));
        Set<String> lowered = new TreeSet<>();
        for (var entry : report.getAsJsonObject().getAsJsonArray("requestedMethods")) {
            var row = entry.getAsJsonObject();
            assertEquals("nativeLowered", row.get("status").getAsString(), row.toString());
            assertEquals("LLVM_NATIVE_PATH", row.get("nativeImplementationPath").getAsString(), row.toString());
            lowered.add(row.get("method").getAsString());
        }
        assertEquals(Set.of("<init>", "a", "b", "c", "lambda$b$0", "validateUri"), lowered);

        var runs = new DifferentialHarness().compareOriginalToOutputJar(
                input, result.outputJar(), "demo.Check", List.of("-ea", "-Xcheck:jni"));
        for (var run : List.of(runs.originalRun(), runs.outputRun())) {
            assertEquals(0, run.exitCode(), run.stderr());
            assertEquals("ok\n", run.stdout());
            assertFalse(run.stderr().contains("WARNING in native method"), run.stderr());
        }
    }

    private Path fixtureJar() throws Exception {
        Path source = temp.resolve("SkipDemo.java");
        Files.writeString(source, """
                package demo;
                import java.io.IOException;
                import java.net.Socket;
                import java.net.URI;
                import java.util.Timer;
                import java.util.TimerTask;

                public class SkipDemo {
                    static Socket socket;
                    static Timer timer;
                    static Runnable task;
                    static void a() throws IOException { if (socket != null) socket.close(); }
                    static void b() { URI.create("local"); task = () -> Thread.currentThread().interrupt(); }
                    static void c() { if (timer != null) timer.cancel(); }
                    static void validateUri(String text) { URI.create(text); }
                }

                class Check {
                    public static void main(String[] args) throws Exception {
                        SkipDemo.a();
                        SkipDemo.c();
                        SkipDemo.socket = new Socket();
                        SkipDemo.a();
                        assert SkipDemo.socket.isClosed();
                        IOException failure = new IOException();
                        SkipDemo.socket = new Socket() { public void close() throws IOException { throw failure; } };
                        try { SkipDemo.a(); throw new AssertionError("close returned"); }
                        catch (IOException expected) { assert expected == failure; }

                        SkipDemo.timer = new Timer(true);
                        SkipDemo.c();
                        try {
                            SkipDemo.timer.schedule(new TimerTask() { public void run() {} }, 1000);
                            throw new AssertionError("timer still accepts tasks");
                        } catch (IllegalStateException expected) {}

                        try { SkipDemo.validateUri("bad uri"); throw new AssertionError("accepted invalid URI"); }
                        catch (IllegalArgumentException expected) {}
                        SkipDemo.b();
                        assert !Thread.interrupted();
                        boolean[] interrupted = new boolean[1];
                        Thread worker = new Thread(() -> {
                            SkipDemo.task.run();
                            interrupted[0] = Thread.interrupted();
                        });
                        worker.start();
                        worker.join();
                        assert interrupted[0];
                        assert !Thread.interrupted();
                        System.out.println("ok");
                    }
                }
                """);
        Path classes = Files.createDirectory(temp.resolve("classes"));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "--release", "17", "-d", classes.toString(), source.toString()));
        Path jar = temp.resolve("input.jar");
        assertEquals(0, java.util.spi.ToolProvider.findFirst("jar").orElseThrow().run(
                System.out, System.err, "--create", "--file", jar.toString(), "-C", classes.toString(), "."));
        return jar;
    }
}
