package mini.pic

import android.content.Context
import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class LocalizationTest {
    private fun contextFor(language: String): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration().apply { setLocale(Locale.forLanguageTag(language)) }
        return context.createConfigurationContext(configuration)
    }

    @Test fun simplifiedChineseResourcesCoverCoreScreensAndActions() {
        val context = contextFor("zh-CN")
        assertEquals("图库", context.getString(R.string.app_name))
        assertEquals("相册，退出应用", context.s(S.ALBUMS_EXIT_DESCRIPTION))
        assertEquals("设置", context.s(S.SETTINGS))
        assertEquals("正在加载漫画…", context.s(S.LOADING_MANGA))
        assertEquals("复制", context.s(S.ACTION_COPY))
        assertEquals("已移动到 Photos (100%)", context.s(S.MOVED_TO_ALBUM, "Photos (100%)"))
    }

    @Test fun englishResourcesAndFallbackCoverCoreScreensAndActions() {
        for (language in listOf("en-GB", "fr-FR")) {
            val context = contextFor(language)
            assertEquals("MiniPic", context.getString(R.string.app_name))
            assertEquals("Albums, exit app", context.s(S.ALBUMS_EXIT_DESCRIPTION))
            assertEquals("Settings", context.s(S.SETTINGS))
            assertEquals("Loading manga…", context.s(S.LOADING_MANGA))
            assertEquals("Copy", context.s(S.ACTION_COPY))
            assertEquals("Moved to Photos (100%)", context.s(S.MOVED_TO_ALBUM, "Photos (100%)"))
        }
    }
}
