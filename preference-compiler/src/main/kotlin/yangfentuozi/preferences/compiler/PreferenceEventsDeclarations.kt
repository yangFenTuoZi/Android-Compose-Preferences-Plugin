package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.utils.isLocal
import org.jetbrains.kotlin.fir.extensions.DeclarationGenerationContext
import org.jetbrains.kotlin.fir.extensions.FirDeclarationGenerationExtension
import org.jetbrains.kotlin.fir.extensions.FirDeclarationPredicateRegistrar
import org.jetbrains.kotlin.fir.extensions.predicate.LookupPredicate
import org.jetbrains.kotlin.fir.extensions.predicateBasedProvider
import org.jetbrains.kotlin.fir.plugin.createConstructor
import org.jetbrains.kotlin.fir.plugin.createMemberFunction
import org.jetbrains.kotlin.fir.plugin.createMemberProperty
import org.jetbrains.kotlin.fir.plugin.createNestedClass
import org.jetbrains.kotlin.fir.resolve.defaultType
import org.jetbrains.kotlin.fir.resolve.providers.symbolProvider
import org.jetbrains.kotlin.fir.symbols.impl.FirClassLikeSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames
import java.util.concurrent.ConcurrentHashMap

/**
 * 为 `@PreferenceEvents` 接口生成各配置字段对应的 `<FieldName>Change(val value: T)` 事件子类。
 */
internal class PreferenceEventsDeclarations(session: FirSession) : FirDeclarationGenerationExtension(session) {
    private val predicate = LookupPredicate.create { annotated(preferenceEventsId.asSingleFqName()) }
    // FIR 会为每个生成成员重复查询字段；这里缓存按事件接口解析出的字段表。
    private val eventFieldCache = ConcurrentHashMap<FirClassSymbol<*>, Map<Name, PreferenceFieldInfo>>()

    override fun FirDeclarationPredicateRegistrar.registerPredicates() {
        register(predicate)
    }

    override fun getNestedClassifiersNames(
        classSymbol: FirClassSymbol<*>,
        context: DeclarationGenerationContext.Nested,
    ): Set<Name> {
        if (!isPreferenceEventsInterface(classSymbol)) return emptySet()
        return fieldsByEventName(classSymbol).keys
    }

    override fun generateNestedClassLikeDeclaration(
        owner: FirClassSymbol<*>,
        name: Name,
        context: DeclarationGenerationContext.Nested,
    ): FirClassLikeSymbol<*>? {
        if (!isPreferenceEventsInterface(owner)) return null
        if (name !in fieldsByEventName(owner)) return null
        val nested = createNestedClass(owner, name, PreferenceEventsKey, ClassKind.CLASS) {
            modality = Modality.FINAL
            superType { owner.defaultType() }
        }
        return nested.symbol
    }

    override fun getCallableNamesForClass(
        classSymbol: FirClassSymbol<*>,
        context: DeclarationGenerationContext.Member,
    ): Set<Name> =
        if (hasEventFieldName(classSymbol)) {
            setOf(SpecialNames.INIT, valueName, equalsName, hashCodeName, toStringName)
        } else {
            emptySet()
        }

    override fun generateConstructors(
        context: DeclarationGenerationContext.Member,
    ): List<FirConstructorSymbol> {
        val field = findEventFieldInfo(context.owner) ?: return emptyList()
        val constructor = createConstructor(context.owner, PreferenceEventsKey, isPrimary = true) {
            valueParameter(valueName, field.type)
        }
        return listOf(constructor.symbol)
    }

    override fun generateProperties(
        callableId: CallableId,
        context: DeclarationGenerationContext.Member?,
    ): List<FirPropertySymbol> {
        if (callableId.callableName != valueName) return emptyList()
        val owner = context?.owner ?: return emptyList()
        val field = findEventFieldInfo(owner) ?: return emptyList()
        val property = createMemberProperty(
            owner = owner,
            key = PreferenceEventsKey,
            name = valueName,
            returnType = field.type,
            isVal = true,
            hasBackingField = true,
        )
        return listOf(property.symbol)
    }

    override fun generateFunctions(
        callableId: CallableId,
        context: DeclarationGenerationContext.Member?,
    ): List<FirNamedFunctionSymbol> {
        val owner = context?.owner ?: return emptyList()
        if (!hasEventFieldName(owner)) return emptyList()
        val function = when (callableId.callableName) {
            equalsName -> createMemberFunction(
                owner = owner,
                key = PreferenceEventsKey,
                name = equalsName,
                returnType = session.builtinTypes.booleanType.coneType,
            ) {
                status { isOverride = true; isOperator = true }
                valueParameter(Name.identifier("other"), session.builtinTypes.nullableAnyType.coneType)
            }
            hashCodeName -> createMemberFunction(
                owner = owner,
                key = PreferenceEventsKey,
                name = hashCodeName,
                returnType = session.builtinTypes.intType.coneType,
            ) {
                status { isOverride = true }
            }
            toStringName -> createMemberFunction(
                owner = owner,
                key = PreferenceEventsKey,
                name = toStringName,
                returnType = session.builtinTypes.stringType.coneType,
            ) {
                status { isOverride = true }
            }
            else -> return emptyList()
        }
        return listOf(function.symbol)
    }

    private fun isPreferenceEventsInterface(symbol: FirClassSymbol<*>): Boolean =
        symbol is FirRegularClassSymbol &&
            symbol.classKind == ClassKind.INTERFACE &&
            !symbol.isLocal &&
            symbol.typeParameterSymbols.isEmpty() &&
            session.predicateBasedProvider.matches(predicate, symbol)

    private fun fieldsByEventName(eventsClass: FirClassSymbol<*>): Map<Name, PreferenceFieldInfo> =
        eventFieldCache.computeIfAbsent(eventsClass) { owner ->
            val annotation = findCompilerAnnotation(owner, preferenceEventsId, session)
                ?: return@computeIfAbsent emptyMap()
            val targets = extractClassArguments(annotation, Name.identifier("targets"), owner, session)
            extractTargetInfos(targets)
                .asSequence()
                .flatMap { it.fields.asSequence() }
                .associateBy { eventNestedClassName(it.name) }
        }

    private fun resolveParentEventOwner(generatedClass: FirClassSymbol<*>): FirRegularClassSymbol? {
        if (generatedClass !is FirRegularClassSymbol) return null
        val origin = generatedClass.origin
        if (origin !is org.jetbrains.kotlin.fir.declarations.FirDeclarationOrigin.Plugin ||
            origin.key != PreferenceEventsKey
        ) {
            return null
        }
        val parentId = generatedClass.classId.outerClassId ?: return null
        val parent = session.symbolProvider.getClassLikeSymbolByClassId(parentId) as? FirRegularClassSymbol
            ?: return null
        return parent.takeIf(::isPreferenceEventsInterface)
    }

    private fun hasEventFieldName(generatedClass: FirClassSymbol<*>): Boolean {
        val owner = resolveParentEventOwner(generatedClass) ?: return false
        return generatedClass.name in fieldsByEventName(owner)
    }

    private fun findEventFieldInfo(generatedClass: FirClassSymbol<*>): PreferenceFieldInfo? =
        resolveParentEventOwner(generatedClass)?.let { owner -> fieldsByEventName(owner)[generatedClass.name] }
}
