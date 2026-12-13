import com.dylibso.chicory.compiler.InterpreterFallback;
import com.dylibso.chicory.compiler.internal.Compiler;
import com.dylibso.chicory.compiler.internal.CompilerResult;
import com.dylibso.chicory.wasm.Parser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** Compiles the pinned Shared Core WASM module into a deterministic AOT class JAR for androidTest. */
public final class CompileSharedCoreAot {
    private static final int MAX_FUNCTIONS_PER_CLASS = 32;

    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException(
                "Usage: CompileSharedCoreAot <wasm-path> <output-jar> <machine-class-name>"
            );
        }
        Path wasmPath = Path.of(args[0]);
        Path outputJar = Path.of(args[1]);
        String className = args[2];
        CompilerResult result = compileWasm(wasmPath, className);
        writeDeterministicJar(outputJar, result.classBytes());
    }

    private static CompilerResult compileWasm(Path wasmPath, String className) {
        CompilerResult result = Compiler.builder(Parser.parse(wasmPath))
            .withClassName(className)
            .withMaxFunctionsPerClass(MAX_FUNCTIONS_PER_CLASS)
            .withInterpreterFallback(InterpreterFallback.SILENT)
            .build()
            .compile();
        if (!result.interpretedFunctions().isEmpty()) {
            throw new IllegalStateException(
                "Chicory AOT fell back to interpreter for "
                    + result.interpretedFunctions().size()
                    + " function(s)"
            );
        }
        return result;
    }

    private static void writeDeterministicJar(Path outputJar, Map<String, byte[]> classBytes)
        throws IOException {
        Path parent = outputJar.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempJar = Files.createTempFile(parent, "chicory-aot-", ".jar.tmp");
        try {
            TreeMap<String, byte[]> sorted = new TreeMap<>(classBytes);
            try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(tempJar))) {
                for (Map.Entry<String, byte[]> entry : sorted.entrySet()) {
                    JarEntry jarEntry = new JarEntry(entry.getKey().replace('.', '/') + ".class");
                    jarEntry.setTime(0L);
                    jar.putNextEntry(jarEntry);
                    jar.write(entry.getValue());
                    jar.closeEntry();
                }
            }
            Files.move(tempJar, outputJar, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tempJar);
        }
    }
}
