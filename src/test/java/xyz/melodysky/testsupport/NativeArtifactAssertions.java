package xyz.melodysky.testsupport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import xyz.melodysky.toolchain.TargetTriple;
import xyz.melodysky.toolchain.symbols.SymbolAudit;
import xyz.melodysky.toolchain.symbols.SymbolVisibilityPlanner;

public final class NativeArtifactAssertions {
    private NativeArtifactAssertions() {}

    public static void assertLoaderExports(TargetTriple target, List<String> exports) {
        var result = new SymbolAudit().audit(new SymbolVisibilityPlanner().loaderExports(target), exports);
        assertTrue(result.passed(), () -> target.directoryName() + " " + result);
    }
}
