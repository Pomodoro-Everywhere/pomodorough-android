package me.egigoka.pomodorough.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class TodayContractFixtureTest {
    private val core by lazy {
        SharedCore.load(
            requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")) {
                "pomodorough_core.wasm must be available to JVM tests"
            },
        )
    }

    @Test
    fun allTodayV1ContractCasesMatchBundledCore() {
        val text = requireNotNull(javaClass.classLoader?.getResourceAsStream("today-v1.json")) {
            "today-v1.json must be available to JVM tests"
        }.bufferedReader().use { it.readText() }
        val root = Json.parseToJsonElement(text).jsonObject
        val cases = root.getValue("cases").jsonArray
        assertEquals(30, cases.size)
        cases.forEach { entry -> verifyCase(entry.jsonObject) }
    }

    private fun verifyCase(entry: JsonObject) {
        val name = entry.getValue("name").jsonPrimitive.content
        val operation = entry.getValue("operation").jsonPrimitive.content
        val inputJson = entry.getValue("input").toString()
        val expectedError = entry["error"]?.jsonPrimitive?.content
        if (expectedError != null) {
            try {
                core.dispatch(operation, inputJson)
                fail("case '$name' must fail with: $expectedError")
            } catch (error: SharedCoreException.Operation) {
                assertEquals(
                    "case '$name' error mismatch",
                    "shared-core operation $operation failed: $expectedError",
                    error.message,
                )
            }
            return
        }
        val actual = core.dispatch(operation, inputJson)
        assertEquals("case '$name' output mismatch", entry.getValue("output"), actual)
    }
}
