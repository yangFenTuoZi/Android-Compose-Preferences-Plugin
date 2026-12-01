package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.GeneratedDeclarationKey
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrarAdapter
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

@OptIn(ExperimentalCompilerApi::class)
class PreferenceDataRegistrar : CompilerPluginRegistrar() {
    override val pluginId = "yangfentuozi.preference-data"
    override val supportsK2 = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        FirExtensionRegistrarAdapter.registerExtension(PreferenceDataFirRegistrar())
        IrGenerationExtension.registerExtension(PreferenceDataIrGeneration())
        IrGenerationExtension.registerExtension(PreferenceViewModelIrGeneration())
    }
}

private class PreferenceDataFirRegistrar : FirExtensionRegistrar() {
    override fun ExtensionRegistrarContext.configurePlugin() {
        +::PreferenceDataDeclarations
        +::PreferenceEventsDeclarations
        +::PreferenceViewModelDeclarations
        +::PreferenceDataCheckers
        +::PreferenceViewModelCheckers
    }
}

internal object PreferenceDataKey : GeneratedDeclarationKey()
internal object PreferenceEventsKey : GeneratedDeclarationKey()
internal object PreferenceViewModelKey : GeneratedDeclarationKey()

private val runtimePackage = FqName("yangfentuozi.preferences")
private val flowPackage = FqName("kotlinx.coroutines.flow")

internal val preferenceDataId = ClassId(runtimePackage, Name.identifier("PreferenceData"))
internal val configItemId = ClassId(runtimePackage, Name.identifier("ConfigItem"))
internal val constantsArgName = Name.identifier("constants")
internal val preferenceEventsId = ClassId(runtimePackage, Name.identifier("PreferenceEvents"))
internal val preferenceViewModelId = ClassId(runtimePackage, Name.identifier("PreferenceViewModel"))
internal val preferenceSourceId = ClassId(runtimePackage, Name.identifier("PreferenceSource"))
internal val preferenceUpdaterId = ClassId(runtimePackage, Name.identifier("PreferenceUpdater"))
internal val preferenceDerivedFlowsId = ClassId(runtimePackage, Name.identifier("PreferenceDerivedFlows"))
internal val stateFlowId = ClassId(flowPackage, Name.identifier("StateFlow"))
internal val preferencesId = ClassId.topLevel(FqName("android.content.SharedPreferences"))
internal val editorId = preferencesId.createNestedClassId(Name.identifier("Editor"))
internal val unitClassId = ClassId.topLevel(FqName("kotlin.Unit"))
internal val readName = Name.identifier("readFromSP")
internal val writeName = Name.identifier("writeToSP")
internal val coerceName = Name.identifier("coerce")
internal val valueName = Name.identifier("value")
internal val equalsName = Name.identifier("equals")
internal val hashCodeName = Name.identifier("hashCode")
internal val toStringName = Name.identifier("toString")
internal val onEventName = Name.identifier("onEvent")
internal val derivedFlowsPropName = Name.identifier("__preferenceDerivedFlows")
