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
        ui.setContent { MeridianScreen(ScreenData(), {}, { picked = true }, {}, {}) }
        picture("welcome")
        ui.onNodeWithText("Импортировать профиль").performClick()
        ui.runOnIdle { check(picked) }
        ui.onNodeWithText("Доступ").performClick()
        ui.onNodeWithText("Профиль мониторинга").assertIsDisplayed()
    }

    @Test fun switchGraphsAndMembers() {
        show(ScreenData(studio()))
        picture("studio")
        ui.onNodeWithText("Звук").performClick()
        ui.onNodeWithText("Схема группы").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Узел Основной, В норме").performClick()
        ui.onNodeWithText("Закрыть").performClick()
        ui.onNodeWithText("Скрыть схему").performClick()
        ui.onNodeWithText("Активные").performClick()
        ui.onNodeWithText("Резерв").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextInput("Резерв")
        ui.onNodeWithText("Нет подходящих узлов").assertExists()
        ui.onNodeWithText("Все").performClick()
        ui.onNode(hasText("Резерв") and !hasSetTextAction()).assertExists()
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onNodeWithText("Архив").performClick()
        ui.onNodeWithText("Запись").assertIsDisplayed()
        ui.onNodeWithText("Связи").performClick()
        ui.onNodeWithText("Повтор").performClick()
        ui.onNodeWithText("Копия → Запись").assertExists()
        ui.onNodeWithText("SLA").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "ru-rRU-w320dp-h640dp-port-xhdpi")
    fun narrowLayout() {
        show(ScreenData(studio()))
        ui.onNodeWithText("Микшер").assertIsDisplayed()
        picture("compact")
        ui.onNodeWithText("Доступ").performClick()
        picture("compact-access")
    }

    @Test fun customHistoryWithoutVpn() {
        val raw = """{"version":2,"title":"Radio","data":{"history":{"step":30,"updated":1800000000,
              "series":{"wifi":{"3600":[[1,1,1,0],[39,1,39,39]],"86400":[[20,0,20,20]],
              "604800":[[1000,10,998,998]]}}}},
              "graphs":[{"id":"local","title":"Кампус","nodes":[{"id":"w","title":"Wi-Fi"}],
                "sla":[{"title":"Внутренний","path":"data.history","key":"wifi"}]}]}"""
        show(ScreenData(Profile.read(raw.toByteArray())))
        ui.onNodeWithText("SLA").performClick()
        ui.onNodeWithText("97,5 %").assertExists()
        ui.onNodeWithText("5 %").assertExists()
        ui.onNodeWithContentDescription("История потерь и отказов").performTouchInput { click(topLeft) }
        ui.onNodeWithText("Успешно 0 из 1 · Потеряно 1 из 1").assertExists()
        ui.onNodeWithText("Сутки").performClick()
        ui.onNodeWithText("0 из 20 потеряно").assertExists()
        ui.onNodeWithText("Неделя").performClick()
        ui.onNodeWithText("10 из 1000 потеряно").assertExists()
        ui.onNodeWithText("1 %").assertExists()
    }

    @Test fun liveUI() {
        val file = System.getenv("MERIDIAN_TAIL_PROFILE")
        Assume.assumeTrue(file != null)
        val worker = Executors.newSingleThreadExecutor()
        val data = try {
            worker.submit<ScreenData> {
                val p = Profile.read(File(file!!).readBytes(), ::template)
                val network = Network(p)
                kotlinx.coroutines.runBlocking {
                    val readings = network.read("TAIL")
                    check(readings.getValue("api").data != null)
                    ScreenData(p, probes = network.probe("TAIL")).sample(readings, System.currentTimeMillis()/1000)
                }
            }.get()
        } finally { worker.shutdownNow() }
        show(data)
        picture("network")
        ui.onNodeWithText("Bridge").performClick()
        ui.onNodeWithText("ОЗУ занято").assertExists()
        picture("bridge")
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onNodeWithText("Клиенты").performClick()
        ui.onNodeWithText("Схема группы").performScrollTo().performClick()
        picture("peers")
        ui.onNodeWithText("Связи").performClick()
        picture("channels")
        ui.onNodeWithText("amz31").performClick()
        ui.onNodeWithText("IPv6 · RTT").assertExists()
        ui.onNodeWithText("SLA").performClick()
        ui.onNodeWithText("Потери пакетов").assertExists()
        picture("sla")
        for (window in listOf("Сутки", "Неделя")) {
            ui.onNodeWithText(window).performClick()
            ui.onNodeWithText("Покрытие пакетами").assertExists()
        }
        ui.onNodeWithText("wgts · IPv6").performScrollTo().performClick()
        ui.onNodeWithText("Неделя").assertIsDisplayed()
        picture("week")
        ui.onNodeWithText("Доступ").performClick()
        ui.onNodeWithText("Удалить профиль с телефона").performClick()
        ui.onNodeWithText("Отмена").performClick()
        ui.onNodeWithText("Заменить профиль").assertExists()
    }

    @Test fun manualEnrollment() {
        var address = ""
        ui.setContent { MeridianScreen(ScreenData(), {}, {}, {}, {}, { url, _ -> address = url }) }
        ui.onNodeWithText("Подключить сервер").performClick()
        ui.onNodeWithText("Подключиться").assertIsNotEnabled()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("https://agent.example.org:8844")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("mock")
        ui.onNodeWithText("Подключиться").performClick()
        ui.runOnIdle { check(address == "https://agent.example.org:8844") }
    }

    @Test fun liveCentralGraphs() {
        val file = System.getenv("MERIDIAN_LINK_PROFILE")
        Assume.assumeTrue(file != null)
        val worker = Executors.newSingleThreadExecutor()
        val data = try {
            worker.submit<ScreenData> {
                val input = Profile.read(File(file!!).readBytes())
                val network = Network(input)
                kotlinx.coroutines.runBlocking {
                    val p = Remote.merge(input, network.topology("TAIL"))
                    val live = network.read("TAIL")
                    check(live.getValue("api").data != null)
                    ScreenData(p, probes = network.probe("TAIL")).sample(live, System.currentTimeMillis()/1000)
                }
            }.get()
        } finally { worker.shutdownNow() }
        show(data)
        picture("linked")
        ui.onNodeWithText("Измерения сервера").performClick()
        picture("agent")
        ui.onNodeWithText("SLA").performClick()
        ui.onNodeWithText("90 дн.").performScrollTo().performClick()
        ui.onNodeWithText("Покрытие пакетами").assertExists()
        picture("long")
        ui.onNodeWithText("Доступ").performClick()
        ui.onNodeWithText("Оставить локальную копию").assertIsDisplayed()
        picture("central")
    }
}
