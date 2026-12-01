package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.utils.isLocal
import org.jetbrains.kotlin.fir.extensions.DeclarationGenerationContext
import org.jetbrains.kotlin.fir.extensions.FirDeclarationGenerationExtension
import org.jetbrains.kotlin.fir.extensions.FirDeclarationPredicateRegistrar
import org.jetbrains.kotlin.fir.extensions.predicate.LookupPredicate
import org.jetbrains.kotlin.fir.extensions.predicateBasedProvider
import org.jetbrains.kotlin.fir.plugin.createConeType
import org.jetbrains.kotlin.fir.plugin.createMemberFunction
import org.jetbrains.kotlin.fir.plugin.createMemberProperty
import org.jetbrains.kotlin.fir.resolve.defaultType
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name
import java.util.concurrent.ConcurrentHashMap

/**
 * 为 `@PreferenceViewModel` 类生成字段级 `StateFlow` 属性、单字段 `update<Field>` 方法和 `onEvent` 分发入口。
 */
internal class PreferenceViewModelDeclarations(session: FirSession) : FirDeclarationGenerationExtension(session) {
    private val predicate = LookupPredicate.create { annotated(preferenceViewModelId.asSingleFqName()) }
    private val helperPredicate = LookupPredicate.create {
        annotated(preferenceSourceId.asSingleFqName()) or annotated(preferenceUpdaterId.asSingleFqName())
    }
    // FIR 会为每个属性和函数分别调用声明钩子；目标字段表只需解析一次。
    private val modelInfoCache = ConcurrentHashMap<FirClassSymbol<*>, ViewModelGenerationInfo>()

    override fun FirDeclarationPredicateRegistrar.registerPredicates() {
        register(predicate)
        register(helperPredicate)
    }

    override fun getCallableNamesForClass(
        classSymbol: FirClassSymbol<*>,
        context: DeclarationGenerationContext.Member,
    ): Set<Name> {
        if (!isPreferenceViewModel(classSymbol)) return emptySet()
        val info = generationInfo(classSymbol)
        if (info.fieldsByName.isEmpty()) return emptySet()

        val result = LinkedHashSet<Name>()
        result += derivedFlowsPropName
        result.addAll(info.fieldsByName.keys)
        if (info.generateUpdaters) {
            result.addAll(info.fieldsByUpdaterName.keys)
        }
        if (info.eventClass != null) {
            result += onEventName
        }
        return result
    }

    override fun generateProperties(
        callableId: CallableId,
        context: DeclarationGenerationContext.Member?,
    ): List<FirPropertySymbol> {
        val owner = context?.owner ?: return emptyList()
        if (!isPreferenceViewModel(owner)) return emptyList()

        if (callableId.callableName == derivedFlowsPropName) {
            val flowsType = preferenceDerivedFlowsId.createConeType(session)
            val prop = createMemberProperty(
                owner = owner,
                key = PreferenceViewModelKey,
                name = derivedFlowsPropName,
                returnType = flowsType,
                isVal = true,
                hasBackingField = true,
            ) {
                visibility = Visibilities.Private
            }
            return listOf(prop.symbol)
        }

        val field = generationInfo(owner).fieldsByName[callableId.callableName] ?: return emptyList()
        val stateFlowType = stateFlowId.createConeType(session, arrayOf(field.type))
        val property = createMemberProperty(
            owner = owner,
            key = PreferenceViewModelKey,
            name = field.name,
            returnType = stateFlowType,
            isVal = true,
            hasBackingField = false,
        )
        return listOf(property.symbol)
    }

    override fun generateFunctions(
        callableId: CallableId,
        context: DeclarationGenerationContext.Member?,
    ): List<FirNamedFunctionSymbol> {
        val owner = context?.owner ?: return emptyList()
        if (!isPreferenceViewModel(owner)) return emptyList()
        val info = generationInfo(owner)

        if (callableId.callableName == onEventName) {
            val eventClass = info.eventClass ?: return emptyList()
            val function = createMemberFunction(
                owner = owner,
                key = PreferenceViewModelKey,
                name = onEventName,
                returnType = session.builtinTypes.unitType.coneType,
            ) {
                valueParameter(Name.identifier("event"), eventClass.defaultType())
            }
            return listOf(function.symbol)
        }

        if (!info.generateUpdaters) return emptyList()
        val field = info.fieldsByUpdaterName[callableId.callableName] ?: return emptyList()
        val function = createMemberFunction(
            owner = owner,
            key = PreferenceViewModelKey,
            name = callableId.callableName,
            returnType = session.builtinTypes.unitType.coneType,
        ) {
            valueParameter(valueName, field.type)
        }
        return listOf(function.symbol)
    }

    private fun isPreferenceViewModel(symbol: FirClassSymbol<*>): Boolean =
        symbol is FirRegularClassSymbol &&
            symbol.classKind == ClassKind.CLASS &&
            !symbol.isLocal &&
            symbol.typeParameterSymbols.isEmpty() &&
            session.predicateBasedProvider.matches(predicate, symbol)

    private fun generationInfo(owner: FirClassSymbol<*>): ViewModelGenerationInfo =
        modelInfoCache.computeIfAbsent(owner) { viewModel ->
            val annotation = findCompilerAnnotation(viewModel, preferenceViewModelId, session)
                ?: return@computeIfAbsent ViewModelGenerationInfo.EMPTY
            val fields = extractTargetInfos(resolveViewModelTargetSymbols(viewModel, session))
                .flatMap { it.fields }
            val fieldsByName = fields.associateBy { it.name }
            val generateUpdaters = shouldGenerateUpdaters(annotation)
            ViewModelGenerationInfo(
                fieldsByName = fieldsByName,
                fieldsByUpdaterName = if (generateUpdaters) {
                    fields.associateBy { updaterFunctionName(it.name) }
                } else {
                    emptyMap()
                },
                eventClass = resolvePreferenceEventClass(annotation, viewModel, session),
                generateUpdaters = generateUpdaters,
            )
        }

    private data class ViewModelGenerationInfo(
        val fieldsByName: Map<Name, PreferenceFieldInfo>,
        val fieldsByUpdaterName: Map<Name, PreferenceFieldInfo>,
        val eventClass: FirRegularClassSymbol?,
        val generateUpdaters: Boolean,
    ) {
        companion object {
            val EMPTY = ViewModelGenerationInfo(emptyMap(), emptyMap(), null, false)
        }
    }
}
