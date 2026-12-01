package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.DeclarationCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.declaration.FirRegularClassChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.DirectDeclarationsAccess
import org.jetbrains.kotlin.fir.declarations.FirDeclarationOrigin
import org.jetbrains.kotlin.fir.declarations.FirNamedFunction
import org.jetbrains.kotlin.fir.declarations.FirProperty
import org.jetbrains.kotlin.fir.declarations.FirRegularClass
import org.jetbrains.kotlin.fir.declarations.getAnnotationByClassId
import org.jetbrains.kotlin.fir.declarations.hasAnnotationSafe
import org.jetbrains.kotlin.fir.declarations.utils.modality
import org.jetbrains.kotlin.fir.expressions.FirAnnotation
import org.jetbrains.kotlin.fir.plugin.createConeType
import org.jetbrains.kotlin.fir.resolve.toRegularClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.ConeClassLikeType
import org.jetbrains.kotlin.fir.types.ConeErrorType
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.isSubtypeOf
import org.jetbrains.kotlin.fir.types.type
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds

internal class PreferenceViewModelCheckers(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val declarationCheckers = object : DeclarationCheckers() {
        override val regularClassCheckers = setOf(
            PreferenceEventsClassChecker,
            PreferenceViewModelClassChecker,
        )
    }
}

private object PreferenceEventsClassChecker : FirRegularClassChecker(MppCheckerKind.Common) {
    @OptIn(DirectDeclarationsAccess::class)
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(declaration: FirRegularClass) {
        val session = context.session
        val annotation = declaration.getAnnotationByClassId(preferenceEventsId, session) ?: return
        if (declaration.classKind != ClassKind.INTERFACE ||
            declaration.isLocal ||
            declaration.typeParameters.isNotEmpty() ||
            declaration.contextParameters.isNotEmpty()
        ) {
            reportPreferenceError(annotation.source, "@PreferenceEvents 只支持无类型参数和上下文参数的接口")
            return
        }
        if (declaration.modality == Modality.SEALED) {
            reportPreferenceError(annotation.source, "@PreferenceEvents 接口不能使用 sealed（插件生成子类不参与 sealed 穷举检查）")
            return
        }
        val abstractMembers = declaration.declarations.filter { member ->
            when (member) {
                is FirNamedFunction -> member.modality == Modality.ABSTRACT
                is FirProperty -> member.modality == Modality.ABSTRACT
                else -> false
            }
        }
        if (abstractMembers.isNotEmpty()) {
            reportPreferenceError(annotation.source, "@PreferenceEvents 接口不能声明抽象成员")
            return
        }

        val targets = extractClassArguments(annotation, Name.identifier("targets"), declaration.symbol, session)
        if (targets.isEmpty()) {
            reportPreferenceError(annotation.source, "@PreferenceEvents 至少需要指定一个配置数据类")
            return
        }

        val fields = validateTargetsAndConfigItems(annotation, targets, session) ?: return
        val userNested = declaration.declarations.filterIsInstance<FirRegularClass>()
            .filter { it.origin !is FirDeclarationOrigin.Plugin }
            .associateBy { it.name }
        val eventNames = mutableMapOf<Name, Name>()
        for (field in fields) {
            val eventName = eventNestedClassName(field.name)
            val previousField = eventNames.putIfAbsent(eventName, field.name)
            if (previousField != null) {
                reportPreferenceError(
                    annotation.source,
                    "配置字段 $previousField 与 ${field.name} 生成了相同的事件类 $eventName",
                )
                return
            }
            userNested[eventName]?.let { conflict ->
                reportPreferenceError(conflict.source, "嵌套类 $eventName 与插件生成的事件类重名")
            }
        }
    }
}

private object PreferenceViewModelClassChecker : FirRegularClassChecker(MppCheckerKind.Common) {
    @OptIn(DirectDeclarationsAccess::class)
    context(context: CheckerContext, reporter: DiagnosticReporter)
    override fun check(declaration: FirRegularClass) {
        val session = context.session
        val annotation = declaration.getAnnotationByClassId(preferenceViewModelId, session) ?: return
        if (declaration.classKind != ClassKind.CLASS ||
            declaration.isLocal ||
            declaration.typeParameters.isNotEmpty() ||
            declaration.contextParameters.isNotEmpty()
        ) {
            reportPreferenceError(annotation.source, "@PreferenceViewModel 只支持无类型参数和上下文参数的类")
            return
        }

        val directTargets = extractClassArguments(annotation, Name.identifier("targets"), declaration.symbol, session)
        val eventClass = resolvePreferenceEventClass(annotation, declaration.symbol, session)
        if (eventClass != null && findCompilerAnnotation(eventClass, preferenceEventsId, session) == null) {
            reportPreferenceError(
                annotation.source,
                "@PreferenceViewModel 指定的事件类型 ${eventClass.name} 必须标注 @PreferenceEvents",
            )
            return
        }

        val targets = if (directTargets.isNotEmpty()) {
            directTargets.distinctBy { it.classId }
        } else {
            resolveViewModelTargetSymbols(declaration.symbol, session)
        }
        if (targets.isEmpty()) {
            reportPreferenceError(annotation.source, "@PreferenceViewModel 需要指定配置数据类或关联 @PreferenceEvents")
            return
        }

        if (eventClass != null) {
            val eventAnnotation = findCompilerAnnotation(eventClass, preferenceEventsId, session)
            val eventTargets = eventAnnotation?.let {
                extractClassArguments(it, Name.identifier("targets"), eventClass, session)
                    .map { symbol -> symbol.classId }
                    .toSet()
            }.orEmpty()
            val targetIds = targets.map { it.classId }.toSet()
            val missing = eventTargets - targetIds
            if (missing.isNotEmpty()) {
                reportPreferenceError(
                    annotation.source,
                    "@PreferenceViewModel 缺少事件类型 ${eventClass.name} 声明的配置数据类: ${missing.joinToString { it.shortClassName.asString() }}",
                )
                return
            }
        }

        val fields = validateTargetsAndConfigItems(annotation, targets, session) ?: return
        val generateUpdaters = shouldGenerateUpdaters(annotation)
        val needUpdaters = generateUpdaters || eventClass != null
        if (fields.any { it.name == derivedFlowsPropName }) {
            reportPreferenceError(annotation.source, "配置字段 $derivedFlowsPropName 与插件内部属性重名")
            return
        }
        if (generateUpdaters) {
            val updaterNames = mutableMapOf<Name, Name>()
            for (field in fields) {
                val updaterName = updaterFunctionName(field.name)
                val previousField = updaterNames.putIfAbsent(updaterName, field.name)
                if (previousField != null) {
                    reportPreferenceError(
                        annotation.source,
                        "配置字段 $previousField 与 ${field.name} 生成了相同的更新方法 $updaterName",
                    )
                    return
                }
            }
        }

        val sourceProps = declaration.declarations.filterIsInstance<FirProperty>()
            .filter { it.origin !is FirDeclarationOrigin.Plugin && it.hasAnnotationSafe(preferenceSourceId, session) }
        val sourcesByModel = mutableMapOf<FirRegularClassSymbol, FirProperty>()
        for (prop in sourceProps) {
            val model = extractStateFlowArgument(prop.symbol.resolvedReturnType, session)
            if (model == null) {
                reportPreferenceError(prop.source, "@PreferenceSource 属性类型必须为 StateFlow<配置类>")
                continue
            }
            if (sourcesByModel.put(model, prop) != null) {
                reportPreferenceError(prop.source, "配置类 ${model.name} 重复声明了 @PreferenceSource")
            }
        }
        for (target in targets) {
            if (target !in sourcesByModel) {
                reportPreferenceError(annotation.source, "缺少配置类 ${target.name} 对应的 @PreferenceSource 属性")
            }
        }

        if (needUpdaters) {
            val updaterFuns = declaration.declarations.filterIsInstance<FirNamedFunction>()
                .filter { it.origin !is FirDeclarationOrigin.Plugin && it.hasAnnotationSafe(preferenceUpdaterId, session) }
            val updatersByModel = mutableMapOf<FirRegularClassSymbol, FirNamedFunction>()
            for (fn in updaterFuns) {
                val model = extractUpdaterModel(fn, session)
                if (model == null) {
                    reportPreferenceError(fn.source, "@PreferenceUpdater 方法签名必须为 (transform: (配置类) -> 配置类) -> Unit")
                    continue
                }
                if (updatersByModel.put(model, fn) != null) {
                    reportPreferenceError(fn.source, "配置类 ${model.name} 重复声明了 @PreferenceUpdater")
                }
            }
            for (target in targets) {
                if (target !in updatersByModel) {
                    reportPreferenceError(annotation.source, "缺少配置类 ${target.name} 对应的 @PreferenceUpdater 方法")
                }
            }
        }

        val userProps = declaration.declarations.filterIsInstance<FirProperty>()
            .filter { it.origin !is FirDeclarationOrigin.Plugin }
            .associateBy { it.name }
        val userFuns = declaration.declarations.filterIsInstance<FirNamedFunction>()
            .filter { it.origin !is FirDeclarationOrigin.Plugin }
            .groupBy { it.name }

        for (field in fields) {
            userProps[field.name]?.let { conflict ->
                reportPreferenceError(conflict.source, "属性 ${field.name} 与插件生成的 StateFlow 属性重名")
            }
            if (generateUpdaters) {
                val updaterName = updaterFunctionName(field.name)
                userFuns[updaterName]?.forEach { conflict ->
                    reportPreferenceError(conflict.source, "方法 $updaterName 与插件生成的更新方法重名")
                }
            }
        }
        userProps[derivedFlowsPropName]?.let { conflict ->
            reportPreferenceError(conflict.source, "属性 $derivedFlowsPropName 与插件内部属性重名")
            return
        }
        if (eventClass != null) {
            userFuns[onEventName]?.forEach { conflict ->
                reportPreferenceError(conflict.source, "方法 onEvent 与插件生成的事件分发方法重名")
            }
        }
    }

    private fun extractStateFlowArgument(
        type: ConeKotlinType,
        session: FirSession,
    ): FirRegularClassSymbol? {
        if (type is ConeErrorType) return null
        val classType = type as? ConeClassLikeType ?: return null
        if (classType.lookupTag.classId != stateFlowId) return null
        val argType = classType.typeArguments.singleOrNull()?.type ?: return null
        return argType.toRegularClassSymbol(session)
    }

    private fun extractUpdaterModel(
        function: FirNamedFunction,
        session: FirSession,
    ): FirRegularClassSymbol? {
        if (function.receiverParameter != null || function.valueParameters.size != 1) return null
        val returnType = function.symbol.resolvedReturnType
        if (returnType !is ConeClassLikeType || returnType.lookupTag.classId != StandardClassIds.Unit) return null
        val paramType = function.valueParameters.single().symbol.resolvedReturnType as? ConeClassLikeType ?: return null
        if (paramType.lookupTag.classId != StandardClassIds.FunctionN(1)) return null
        val args = paramType.typeArguments
        if (args.size != 2) return null
        val inputType = args[0].type ?: return null
        val outputType = args[1].type ?: return null
        if (inputType != outputType) return null
        return inputType.toRegularClassSymbol(session)
    }
}

context(context: CheckerContext, reporter: DiagnosticReporter)
private fun validateTargetsAndConfigItems(
    annotation: FirAnnotation,
    targets: List<FirRegularClassSymbol>,
    session: FirSession,
): List<PreferenceFieldInfo>? {
    val validTargets = mutableListOf<FirRegularClassSymbol>()
    for (target in targets) {
        if (!isValidPreferenceTarget(target)) {
            reportPreferenceError(annotation.source, "目标类 ${target.name} 必须是无类型参数的顶层 data class")
            return null
        }
        validTargets += target
    }

    val seenFields = mutableMapOf<Name, FirRegularClassSymbol>()
    val result = mutableListOf<PreferenceFieldInfo>()
    for (info in extractTargetInfos(validTargets)) {
        val constants = validatePreferenceConstants(info.classSymbol, annotation.source, session) ?: return null
        val configItems = collectAccessibleConfigItems(constants)
        for (field in info.fields) {
            val previousOwner = seenFields.put(field.name, info.classSymbol)
            if (previousOwner != null) {
                reportPreferenceError(
                    annotation.source,
                    "配置字段 ${field.name} 在 ${previousOwner.name} 与 ${info.classSymbol.name} 中重复定义",
                )
                return null
            }
            val configItem: FirPropertySymbol? = configItems[field.name]
            if (configItem == null) {
                reportPreferenceError(
                    annotation.source,
                    "找不到可访问的配置项 ${constants.name}.${field.name}",
                )
                return null
            }
            val fieldType = field.type
            val itemType = configItem.resolvedReturnType
            if (fieldType !is ConeErrorType && itemType !is ConeErrorType) {
                val requiredType = configItemId.createConeType(session, arrayOf(fieldType))
                if (!itemType.isSubtypeOf(requiredType, session)) {
                    reportPreferenceError(
                        annotation.source,
                        "配置项 ${constants.name}.${field.name} 必须实现与 ${info.classSymbol.name}.${field.name} 类型一致的 ConfigItem<T>",
                    )
                    return null
                }
            }
            result += field
        }
    }
    return result
}
