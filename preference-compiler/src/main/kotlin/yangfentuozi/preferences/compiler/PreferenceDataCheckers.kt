package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.KtSourceElement
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactory1
import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticRenderers
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.SourceElementPositioningStrategies
import org.jetbrains.kotlin.diagnostics.rendering.BaseDiagnosticRendererFactory
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.DeclarationCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.FirRegularClassChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.DirectDeclarationsAccess
import org.jetbrains.kotlin.fir.declarations.FirConstructor
import org.jetbrains.kotlin.fir.declarations.FirRegularClass
import org.jetbrains.kotlin.fir.declarations.getAnnotationByClassId
import org.jetbrains.kotlin.fir.declarations.utils.isCompanion
import org.jetbrains.kotlin.fir.declarations.utils.isData
import org.jetbrains.kotlin.fir.declarations.utils.isLocal
import org.jetbrains.kotlin.fir.plugin.createConeType
import org.jetbrains.kotlin.fir.resolve.defaultType
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.ConeErrorType
import org.jetbrains.kotlin.fir.types.isSubtypeOf
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtElement

internal class PreferenceDataCheckers(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val declarationCheckers = object : DeclarationCheckers() {
        override val regularClassCheckers = setOf(PreferenceClassChecker)
    }
}

private object PreferenceClassChecker : FirRegularClassChecker(MppCheckerKind.Common) {
    @OptIn(DirectDeclarationsAccess::class)
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(declaration: FirRegularClass) {
        val session = context.session
        val annotation = declaration.getAnnotationByClassId(preferenceDataId, session) ?: return
        val classId = declaration.symbol.classId
        if (!declaration.isData || classId.outerClassId != null || declaration.isLocal ||
            declaration.typeParameters.isNotEmpty() || declaration.contextParameters.isNotEmpty()
        ) {
            reportPreferenceError(annotation.source, "@PreferenceData 只支持无类型参数和上下文参数的顶层数据类")
            return
        }
        val companion = declaration.declarations.filterIsInstance<FirRegularClass>().firstOrNull { it.isCompanion }
        val companionType = configItemId.createConeType(session, arrayOf(declaration.symbol.defaultType()))
        if (companion == null || !companion.symbol.defaultType().isSubtypeOf(companionType, session)) {
            reportPreferenceError(annotation.source, "@PreferenceData 数据类必须声明实现 ConfigItem<${classId.shortClassName}> 的伴生对象")
        }

        val constants = validatePreferenceConstants(declaration.symbol, annotation.source, session) ?: return
        val configItems = collectAccessibleConfigItems(constants)
        val constructor = declaration.declarations.filterIsInstance<FirConstructor>().firstOrNull { it.isPrimary }
        val names = mutableSetOf<Name>()
        for (field in constructor?.valueParameters.orEmpty()) {
            val name = field.name.asString()
            if (name.isBlank() || !Name.isValidIdentifier(name)) {
                reportPreferenceError(field.source, "必须指定有效的配置项名称")
                continue
            }
            val itemName = Name.identifier(name)
            if (!names.add(itemName)) {
                reportPreferenceError(field.source, "配置项 ${constants.name}.$name 在同一数据类中重复绑定")
                continue
            }
            val item = configItems[itemName]
            if (item == null) {
                reportPreferenceError(field.source, "找不到可访问的配置项 ${constants.name}.$name")
                continue
            }
            val fieldType = field.symbol.resolvedReturnType
            val itemType = item.resolvedReturnType
            if (fieldType is ConeErrorType || itemType is ConeErrorType) continue
            val requiredType = configItemId.createConeType(session, arrayOf(fieldType))
            if (!itemType.isSubtypeOf(requiredType, session)) {
                reportPreferenceError(
                    field.source,
                    "配置项 ${constants.name}.$name 必须实现与属性 ${field.name.asString()} 类型一致的 ConfigItem<T>",
                )
            }
        }
    }
}

context(context: CheckerContext, reporter: DiagnosticReporter)
internal fun validatePreferenceConstants(
    model: FirRegularClassSymbol,
    source: KtSourceElement?,
    session: FirSession,
): FirRegularClassSymbol? {
    val constants = resolvePreferenceConstants(model, session)
    if (constants == null) {
        reportPreferenceError(source, "配置类 ${model.name} 必须通过 @PreferenceData(constants = 配置项对象::class) 指定配置项对象")
        return null
    }
    if (constants.classKind != ClassKind.OBJECT || constants.isLocal ||
        (constants.rawStatus.visibility != Visibilities.Public && constants.rawStatus.visibility != Visibilities.Internal)
    ) {
        reportPreferenceError(source, "@PreferenceData.constants 必须指向可访问的 object")
        return null
    }
    return constants
}

context(context: CheckerContext, reporter: DiagnosticReporter)
internal fun reportPreferenceError(source: KtSourceElement?, message: String) {
    reporter.reportOn(source, PreferenceDiagnostics.invalid, message)
}

internal object PreferenceDiagnostics : BaseDiagnosticRendererFactory() {
    val invalid = KtDiagnosticFactory1<String>(
        "INVALID_PREFERENCE_DATA",
        Severity.ERROR,
        SourceElementPositioningStrategies.DEFAULT,
        KtElement::class,
        this,
    )
    override val MAP by KtDiagnosticFactoryToRendererMap("PreferenceData") {
        it.put(invalid, "{0}", KtDiagnosticRenderers.TO_STRING)
    }
}
