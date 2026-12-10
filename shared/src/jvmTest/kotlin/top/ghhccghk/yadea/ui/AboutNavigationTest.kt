package top.ghhccghk.yadea.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.runBlocking
import top.ghhccghk.yadea.settings.AppPreferences
import top.ghhccghk.yadea.settings.InMemoryPreferenceStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AboutNavigationTest {
    @Test
    fun opensAboutFromMoreAndReturnsInBothThemes() {
        for (style in UiThemeStyle.entries) {
            for (mode in listOf(AppThemeMode.Light, AppThemeMode.Dark)) {
                checkAboutNavigation(style, mode, width = 360, height = 740)
                checkAboutNavigation(style, mode, width = 1100, height = 760)
            }
        }
    }

    private fun checkAboutNavigation(style: UiThemeStyle, mode: AppThemeMode, width: Int, height: Int) {
        val scenario = "$style / $mode / ${width}×$height"
        val preferences = AppPreferences(InMemoryPreferenceStore())
        runBlocking {
            preferences.write(AppAppearance(uiStyle = style, themeMode = mode, themeAnimationsEnabled = false))
        }
        val openedLinks = mutableListOf<String>()
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) {
                openedLinks.add(uri)
            }
        }
        val scene = ImageComposeScene(width = width, height = height) {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                MainScreen(preferences = preferences, appVersion = "1.2.3")
            }
        }
        var frameNanos = 0L
        fun advance() {
            repeat(4) {
                frameNanos += 100_000_000L
                scene.render(frameNanos).close()
            }
        }
        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        fun textNode(label: String) = nodes().firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
        }
        fun descriptionNode(label: String) = nodes().firstOrNull { node ->
            label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
        fun tap(label: String) {
            val node = assertNotNull(textNode(label) ?: descriptionNode(label), "$scenario / $label")
            val position = node.boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Press, position)
            scene.sendPointerEvent(PointerEventType.Release, position)
            advance()
        }

        try {
            advance()
            tap("更多")
            if (textNode("关于") == null) {
                val scroll = nodes().firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.ScrollBy)?.action }
                assertTrue(assertNotNull(scroll, scenario).invoke(0f, height.toFloat()))
                advance()
            }
            tap("关于")
            assertNotNull(descriptionNode("应用图标"), scenario)
            assertNotNull(textNode("御戎"), scenario)
            assertNotNull(textNode("版本 1.2.3"), scenario)
            tap("项目源码")
            assertEquals(listOf(YuRongSourceUrl), openedLinks, scenario)
            tap("返回")
            assertNotNull(textNode("车辆管理"), scenario)
        } finally {
            scene.close()
        }
    }
}
