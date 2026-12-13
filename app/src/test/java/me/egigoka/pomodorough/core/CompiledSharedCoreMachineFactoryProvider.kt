package me.egigoka.pomodorough.core

import com.dylibso.chicory.compiler.Cache
import com.dylibso.chicory.compiler.InterpreterFallback
import com.dylibso.chicory.compiler.MachineFactoryCompiler
import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.Machine
import com.dylibso.chicory.wasm.WasmModule
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.function.Function

/** Compiles Shared Core WASM to JVM bytecode for unit tests, sharing compiled entries on disk across forks. */
class CompiledSharedCoreMachineFactoryProvider : SharedCoreMachineFactoryProvider {
    override fun create(module: WasmModule): Function<Instance, Machine> {
        val dir = cacheDirectory()
        val cache = DiskBytecodeCache(dir)
        if (hasCachedEntry(dir)) return compile(module, cache)
        Files.createDirectories(dir)
        // Serialize first-time cold compilation across parallel Gradle test forks so only one
        // worker compiles the WASM module and the rest load the cached bytecode immediately.
        FileChannel.open(
            dir.resolve(LOCK_FILE_NAME),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        ).use { channel ->
            channel.lock().use {
                return compile(module, cache)
            }
        }
    }

    private fun compile(module: WasmModule, cache: Cache): Function<Instance, Machine> =
        MachineFactoryCompiler.builder(module)
            .withInterpreterFallback(InterpreterFallback.SILENT)
            .withCache(cache)
            .compile()

    private fun hasCachedEntry(dir: Path): Boolean {
        if (!Files.isDirectory(dir)) return false
        return Files.list(dir).use { entries ->
            entries.anyMatch { Files.isRegularFile(it) && it.fileName.toString().endsWith(".bin") }
        }
    }

    private fun cacheDirectory(): Path {
        val configured = System.getProperty(CACHE_DIR_PROPERTY)?.takeIf { it.isNotBlank() }
        val base = configured?.let { Path.of(it) }
            ?: Path.of(System.getProperty("java.io.tmpdir"), "pomodorough-chicory-cache")
        return base.resolve(SharedCore.CORE_SHA256)
    }

    private class DiskBytecodeCache(private val directory: Path) : Cache {
        override fun get(key: String): ByteArray? {
            val file = entryFile(key)
            return if (Files.isRegularFile(file)) Files.readAllBytes(file) else null
        }

        override fun putIfAbsent(key: String, data: ByteArray) {
            Files.createDirectories(directory)
            val target = entryFile(key)
            if (Files.exists(target)) return
            val temp = directory.resolve("${sanitize(key)}.${UUID.randomUUID()}.tmp")
            try {
                Files.write(temp, data)
                try {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Exception) {
                    if (!Files.exists(target)) {
                        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }

        private fun entryFile(key: String): Path = directory.resolve("${sanitize(key)}.bin")

        private fun sanitize(key: String): String =
            key.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private companion object {
        const val CACHE_DIR_PROPERTY = "pomodorough.chicory.cache.dir"
        const val LOCK_FILE_NAME = ".compile.lock"
    }
}
