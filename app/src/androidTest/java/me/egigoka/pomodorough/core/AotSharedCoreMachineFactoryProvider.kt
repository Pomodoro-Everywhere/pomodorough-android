package me.egigoka.pomodorough.core

import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.Machine
import com.dylibso.chicory.wasm.WasmModule
import java.util.function.Function
import me.egigoka.pomodorough.core.aot.PomodoroughCoreMachine

/** Supplies the build-time AOT-compiled Shared Core machine for debug androidTest runs. */
class AotSharedCoreMachineFactoryProvider : SharedCoreMachineFactoryProvider {
    override fun create(module: WasmModule): Function<Instance, Machine> =
        Function(::PomodoroughCoreMachine)
}
