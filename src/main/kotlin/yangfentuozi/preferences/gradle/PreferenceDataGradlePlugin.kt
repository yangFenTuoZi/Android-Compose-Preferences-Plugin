package yangfentuozi.preferences.gradle

import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilerPluginSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.SubpluginArtifact
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption
import java.util.Properties

class PreferenceDataGradlePlugin : KotlinCompilerPluginSupportPlugin {
    private val compilerVersion: String by lazy {
        val metadata = Properties()
        requireNotNull(javaClass.getResourceAsStream("compiler.properties")) {
            "缺少偏好编译器版本信息"
        }.use(metadata::load)
        requireNotNull(metadata.getProperty("version")) {
            "偏好编译器版本信息中缺少 version"
        }
    }

    override fun isApplicable(kotlinCompilation: KotlinCompilation<*>): Boolean = true

    override fun applyToCompilation(kotlinCompilation: KotlinCompilation<*>): Provider<List<SubpluginOption>> =
        kotlinCompilation.target.project.providers.provider { emptyList() }

    override fun getCompilerPluginId(): String = "yangfentuozi.preference-data"

    override fun getPluginArtifact(): SubpluginArtifact =
        SubpluginArtifact("yangfentuozi.preferences", "preference-compiler", compilerVersion)
}
