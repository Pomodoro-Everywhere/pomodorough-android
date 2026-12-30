package me.egigoka.pomodorough.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import me.egigoka.pomodorough.AppDestinationRoute
import me.egigoka.pomodorough.AppLaunchAction
import me.egigoka.pomodorough.AppLaunchIntent
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.data.CoreStartParseDispatcher
import me.egigoka.pomodorough.data.CoreStartParseInput
import me.egigoka.pomodorough.data.FocusTask
import me.egigoka.pomodorough.data.StartParseAction
import me.egigoka.pomodorough.data.TimerPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w360dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TypedStartTest {
    @get:Rule val compose = createComposeRule()

    private val core by lazy {
        SharedCore.load(requireNotNull(javaClass.classLoader?.getResourceAsStream("pomodorough_core.wasm")))
    }
    private val dispatcher by lazy { CoreStartParseDispatcher(core::dispatch) }
    private val taxes = FocusTask("167a0fe5-9ab6-86f6-9c82-7b695782770d", "Taxes")
    private val garden = FocusTask("daca963d-0720-8c41-8158-956427e47e59", "Garden")

    @Test
    fun coreParsesDurationTaskFlowPlanAndRunningQueueWithoutClientGrammar() {
        val focus = dispatcher.parse(
            CoreStartParseInput("50 taxes", listOf(taxes, garden), setOf(garden.id), null, TimerPhase.ShortBreak, "idle"),
        )
        assertEquals(StartParseAction.StartFocus, focus.action)
        assertEquals(3_000_000L, focus.plannedDurationMs)
        assertEquals(taxes.id, focus.task?.taskId)

        val queued = dispatcher.parse(
            CoreStartParseInput("50 taxes", listOf(taxes, garden), setOf(garden.id), null, TimerPhase.ShortBreak, "running"),
        )
        assertEquals(StartParseAction.Plan, queued.action)
        assertEquals("first", queued.position)
        assertEquals(taxes.id, queued.task?.taskId)

        val cleaned = dispatcher.parse(
            CoreStartParseInput("+\u200B  milk\u200B", listOf(taxes), emptySet(), null, TimerPhase.ShortBreak, "idle"),
        )
        assertEquals(StartParseAction.Plan, cleaned.action)
        assertEquals("milk", cleaned.task?.title)
        assertTrue(cleaned.task?.isNew == true)
    }

    @Test
    fun typedStartFieldShowsLivePreviewAndSubmitsOnDone() {
        val submitted = mutableListOf<String>()
        compose.setContent {
            PomodoroughTheme {
                TypedStartField(
                    tasks = listOf(taxes),
                    enabled = true,
                    parse = { text ->
                        dispatcher.parse(
                            CoreStartParseInput(text, listOf(taxes), emptySet(), null, TimerPhase.ShortBreak, "idle"),
                        )
                    },
                    onSubmit = { submitted += it },
                )
            }
        }
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("50 taxes")
        compose.onNodeWithTag(TypedStartPreviewTag).assertIsDisplayed().assertTextEquals("Focus 50 min, Taxes")
        compose.onNodeWithTag(TypedStartFieldTag).performImeAction()
        assertEquals(listOf("50 taxes"), submitted)
    }

    @Test
    fun typedStartFieldShowsNoPreviewWhileCoreIsUnavailable() {
        compose.setContent {
            PomodoroughTheme {
                TypedStartField(
                    tasks = listOf(taxes),
                    enabled = true,
                    parse = { null },
                    onSubmit = {},
                )
            }
        }
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("50 taxes")
        compose.onNodeWithTag(TypedStartPreviewTag).assertDoesNotExist()
    }

    @Test
    fun typedStartFieldShowsNextPreviewWhileTimerRuns() {
        compose.setContent {
            PomodoroughTheme {
                TypedStartField(
                    tasks = listOf(taxes),
                    enabled = true,
                    parse = { text ->
                        dispatcher.parse(
                            CoreStartParseInput(text, listOf(taxes), emptySet(), null, TimerPhase.ShortBreak, "running"),
                        )
                    },
                    onSubmit = {},
                )
            }
        }
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("50 taxes")
        compose.onNodeWithTag(TypedStartPreviewTag).assertIsDisplayed().assertTextEquals("Next: Taxes")
    }

    @Test
    fun matchChipSubmitsMatchedTask() {
        val submitted = mutableListOf<String>()
        compose.setContent {
            PomodoroughTheme {
                TypedStartField(
                    tasks = listOf(taxes),
                    enabled = true,
                    parse = { text ->
                        dispatcher.parse(
                            CoreStartParseInput(text, listOf(taxes), emptySet(), null, TimerPhase.ShortBreak, "idle"),
                        )
                    },
                    onSubmit = { submitted += it },
                )
            }
        }
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("tax")
        compose.onNodeWithText("Taxes").assertIsDisplayed().performClick()
        assertEquals(listOf("Taxes"), submitted)
    }

    @Test
    fun typedStartFieldShowsLivePreviewBelowFieldClearsFocusAndHidesKeyboardOnSubmit() {
        val submitted = mutableListOf<String>()
        var hideCount = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() = Unit
            override fun hide() {
                hideCount += 1
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                PomodoroughTheme {
                    TypedStartField(
                        tasks = listOf(taxes),
                        enabled = true,
                        parse = { text ->
                            dispatcher.parse(
                                CoreStartParseInput(text, listOf(taxes), emptySet(), null, TimerPhase.ShortBreak, "idle"),
                            )
                        },
                        onSubmit = { submitted += it },
                    )
                }
            }
        }
        val field = compose.onNodeWithTag(TypedStartFieldTag)
        field.performTextInput("50 taxes")
        val preview = compose.onNodeWithTag(TypedStartPreviewTag).assertIsDisplayed()
        preview.assertTextEquals("Focus 50 min, Taxes")
        val fieldBounds = field.fetchSemanticsNode().boundsInRoot
        val previewBounds = preview.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Live preview must sit below input field: field=$fieldBounds preview=$previewBounds",
            previewBounds.top >= fieldBounds.bottom,
        )
        field.performImeAction()
        compose.waitForIdle()
        assertEquals(listOf("50 taxes"), submitted)
        field.assertIsNotFocused()
        assertTrue("Keyboard must hide on submit", hideCount > 0)
    }

    @Test
    fun typedStartFieldAutoFocusesDismissesAndCollapsesOnlyOnValidSubmit() {
        val submitted = mutableListOf<String>()
        var dismissCount = 0
        compose.setContent {
            PomodoroughTheme {
                TypedStartField(
                    tasks = listOf(taxes),
                    enabled = true,
                    parse = { text ->
                        dispatcher.parse(
                            CoreStartParseInput(text, listOf(taxes), emptySet(), null, TimerPhase.ShortBreak, "idle"),
                        )
                    },
                    onSubmit = { submitted += it },
                    autoFocus = true,
                    onDismiss = { dismissCount += 1 },
                )
            }
        }
        compose.onNodeWithTag(TypedStartFieldTag).assertIsFocused()

        // Invalid command ("+" with missing task title) shows reason and does NOT collapse.
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("+")
        compose.onNodeWithTag(TypedStartPreviewTag).assertIsDisplayed()
        compose.onNodeWithTag(TypedStartFieldTag).performImeAction()
        assertEquals(emptyList<String>(), submitted)
        assertEquals(0, dismissCount)

        // Dismiss button collapses it.
        compose.onNodeWithTag(TypedStartDismissTag).performClick()
        assertEquals(1, dismissCount)

        // Valid command submits and collapses it.
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("50 taxes")
        compose.onNodeWithTag(TypedStartFieldTag).performImeAction()
        assertEquals(listOf("50 taxes"), submitted)
        assertEquals(2, dismissCount)
    }

    @Test
    fun typedStartFieldSubmitsClearsAndCollapsesOnTrailingNewline() {
        val submitted = mutableListOf<String>()
        var dismissCount = 0
        var hideCount = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() = Unit
            override fun hide() {
                hideCount += 1
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                PomodoroughTheme {
                    TypedStartField(
                        tasks = listOf(taxes),
                        enabled = true,
                        parse = { text ->
                            dispatcher.parse(
                                CoreStartParseInput(text, listOf(taxes), emptySet(), null, TimerPhase.ShortBreak, "idle"),
                            )
                        },
                        onSubmit = { submitted += it },
                        onDismiss = { dismissCount += 1 },
                    )
                }
            }
        }
        compose.onNodeWithTag(TypedStartFieldTag).performTextInput("1 AutoBreak Race\n")
        compose.waitForIdle()
        assertEquals(listOf("1 AutoBreak Race"), submitted)
        assertEquals(1, dismissCount)
        assertTrue("Keyboard must hide on newline submit", hideCount > 0)
        compose.onNodeWithTag(TypedStartPreviewTag).assertDoesNotExist()
    }

    @Test
    fun launchIntentParsesShortcutsAssistantDeepLinksAndLegacyRoutes() {
        val shortcut = Intent(AppLaunchIntent.ActionTypedStart).putExtra(AppLaunchIntent.ExtraStartText, "flow")
        assertEquals(AppLaunchAction.TypedStart("flow", autoSubmit = true), AppLaunchIntent.parse(shortcut))

        val assistant = Intent(Intent.ACTION_VIEW, Uri.parse("pomodorough://start?text=50%20taxes"))
        assertEquals(AppLaunchAction.TypedStart("50 taxes", autoSubmit = true), AppLaunchIntent.parse(assistant))

        assertEquals(
            AppLaunchAction.OpenDestination(AppDestinationRoute.Today),
            AppLaunchIntent.parse(Intent(Intent.ACTION_VIEW, Uri.parse("pomodorough://tasks"))),
        )
        assertEquals(
            AppLaunchAction.OpenDestination(AppDestinationRoute.Mountains),
            AppLaunchIntent.parse(Intent(Intent.ACTION_VIEW, Uri.parse("pomodorough://history"))),
        )
        assertNull(AppLaunchIntent.parse(Intent(Intent.ACTION_MAIN)))
    }
}
