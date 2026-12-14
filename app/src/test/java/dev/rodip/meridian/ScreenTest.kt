package dev.rodip.meridian

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.drawToBitmap
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-rRU-w390dp-h844dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun picture(file: String) {
        ui.waitForIdle()
        val bitmap = ui.runOnIdle { ui.activity.window.decorView.drawToBitmap() }
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$file.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(state: ScreenData) {
        ui.setContent { MeridianScreen(state, {}, {}, {}, {}) }
    }

    @Test fun noProfileAndSettings() {
        var picked = false
        var route: Routes? = null
        ui.setContent { MeridianScreen(ScreenData(), {}, { picked = true }, { route = it }, {}) }
        picture("welcome")
        ui.onNodeWithText("Импортировать профиль").performClick()
        ui.runOnIdle { check(picked) }
        ui.onNodeWithText("Доступ").performClick()
        picture("access")
        ui.onNodeWithText("Tailscale").performScrollTo().performClick()
        ui.onNodeWithText("Сохранить").assertIsNotEnabled()
        val field = ui.onNode(hasSetTextAction())
        field.performScrollTo().performTextInput("100.66.0.4")
        ui.onNodeWithText("Сохранить").assertIsEnabled().performScrollTo().performClick()
        ui.runOnIdle { check(route == Routes(Access.TAIL, "100.66.0.4")) }
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onNodeWithText("Bridge").performClick()
        ui.onNodeWithText("Входной VPS").assertExists()
    }

    private fun sample() = ScreenData(configured = true, reading = Reading(Access.AWG, Snapshot(
        1800000000L, null, listOf(Peer("10.78.0.2", 1799999950L, 800000, 14185009),
            Peer("10.78.0.7", 0, 0, 0), Peer("10.78.0.33", 1799999999L, 8000, 4133)),
        Transit(Family("amz31", 1, emptyMap()), Family("block", 3, emptyMap()), emptyMap())), 42))

    @Test fun collapsedPeersAndDistinctFamilies() {
        val state = sample()
        check(state.clients?.size == 2 && state.nodes().first { it.id == "clients" }.subtitle == "1 из 2")
        show(state)
        ui.onNodeWithText("Блокировка · IPv6").assertExists()
        ui.onNodeWithText("Exit").performClick()
        ui.onNodeWithText("IPv6").performClick()
        ui.onNodeWithText("Контроллер заблокировал передачу по IPv6.").assertExists()
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onAllNodesWithText("Клиенты")[0].performClick()
        ui.onNodeWithText("Клиенты AWG").assertExists()
        ui.onNodeWithText("Схема AWG").performClick()
        ui.onNodeWithContentDescription("Узел 10.78.0.2, активен").performClick()
        ui.onNodeWithText("Закрыть").performClick()
        ui.onNodeWithText("Скрыть схему").performClick()
        ui.onNodeWithText("10.78.0.2").assertExists()
        ui.onNodeWithText("Активные").performClick()
        ui.onNodeWithText("10.78.0.7").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextInput("10.78.0.7")
        ui.onNodeWithText("Адрес не найден").assertExists()
        ui.onNodeWithText("Все").performClick()
        ui.onNode(hasText("10.78.0.7") and !hasSetTextAction()).assertExists()
    }

    @Test @Config(qualifiers = "ru-rRU-w320dp-h640dp-port-xhdpi")
    fun narrowLayout() {
        show(sample())
        ui.onAllNodesWithText("OpenWrt")[0].assertIsDisplayed()
        picture("compact")
        ui.onNodeWithText("Доступ").performClick()
        picture("compact-access")
    }

    @Test fun liveUI() {
        val file = System.getenv("MERIDIAN_PROFILE")
        Assume.assumeTrue(file != null)
        val worker = Executors.newSingleThreadExecutor()
        val data = try {
            worker.submit<ScreenData> {
                val gateway = Gateway(Profile.read(File(file!!).readBytes()))
                val start = System.nanoTime()
                val snapshot = gateway.request("127.0.0.1", 19844)
                val elapsed = (System.nanoTime() - start) / 1000000
                val home = kotlinx.coroutines.runBlocking { checkHomes(Access.AWG) }
                ScreenData(configured = true, reading = Reading(Access.AWG, snapshot, elapsed), probes = home,
                    history = listOf(Rates(snapshot.transit!!.links.values.sumOf { it.rx ?: 0.0 },
                        snapshot.transit.links.values.sumOf { it.tx ?: 0.0 })))
            }.get()
        } finally { worker.shutdownNow() }
        show(data)
        picture("network")
        ui.onNodeWithText("Bridge").performClick()
        ui.onNodeWithText("Ресурсы сервера").assertExists()
        picture("bridge")
        ui.onNodeWithText("Каналы").performClick()
        picture("channels")
        ui.onNodeWithText("Клиенты").performClick()
        picture("clients")
        ui.onNodeWithText("Схема AWG").performClick()
        picture("peers")
        ui.onNodeWithText("Доступ").performClick()
        ui.onNodeWithText("Удалить профиль с телефона").performClick()
        ui.onNodeWithText("Отмена").performClick()
        ui.onNodeWithText("Сохранён").assertExists()
    }
}
