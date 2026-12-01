package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.utils.isLocal
import org.jetbrains.kotlin.fir.extensions.DeclarationGenerationContext
import org.jetbrains.kotlin.fir.extensions.FirDeclarationGenerationExtension
import org.jetbrains.kotlin.fir.extensions.FirDeclarationPredicateRegistrar
import org.jetbrains.kotlin.fir.extensions.predicate.LookupPredicate
import org.jetbrains.kotlin.fir.extensions.predicateBasedProvider
import org.jetbrains.kotlin.fir.plugin.createConeType
import org.jetbrains.kotlin.fir.plugin.createMemberFunction
import org.jetbrains.kotlin.fir.resolve.defaultType
import org.jetbrains.kotlin.fir.resolve.providers.symbolProvider
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name

internal class PreferenceDataDeclarations(session: FirSession) : FirDeclarationGenerationExtension(session) {
    private val predicate = LookupPredicate.create { annotated(preferenceDataId.asSingleFqName()) }

    override fun FirDeclarationPredicateRegistrar.registerPredicates() {
        register(predicate)
    }

    override fun getCallableNamesForClass(
        classSymbol: FirClassSymbol<*>,
        context: DeclarationGenerationContext.Member,
    ): Set<Name> =
        if (settingsClassForCompanion(classSymbol) != null) setOf(readName, writeName) else emptySet()

    override fun generateFunctions(
        callableId: CallableId,
        context: DeclarationGenerationContext.Member?,
    ): List<FirNamedFunctionSymbol> {
        val owner = context?.owner ?: return emptyList()
        val modelType = settingsClassForCompanion(owner)?.defaultType() ?: return emptyList()
        val function = when (callableId.callableName) {
            writeName -> createMemberFunction(owner, PreferenceDataKey, writeName, session.builtinTypes.unitType.coneType) {
                status { isOverride = true }
                valueParameter(Name.identifier("editor"), editorId.createConeType(session))
                valueParameter(Name.identifier("value"), modelType)
            }
            readName -> createMemberFunction(owner, PreferenceDataKey, readName, modelType) {
                status { isOverride = true }
                valueParameter(Name.identifier("sharedPreferences"), preferencesId.createConeType(session))
            }
            else -> return emptyList()
        }
        return listOf(function.symbol)
    }

    private fun isSettingsClass(symbol: FirClassSymbol<*>): Boolean =
        symbol is FirRegularClassSymbol &&
            symbol.classId.outerClassId == null && !symbol.isLocal &&
            symbol.rawStatus.isData && symbol.typeParameterSymbols.isEmpty() &&
            session.predicateBasedProvider.matches(predicate, symbol)

    private fun settingsClassForCompanion(symbol: FirClassSymbol<*>): FirClassSymbol<*>? {
        if (symbol !is FirRegularClassSymbol || !symbol.rawStatus.isCompanion) return null
        val parentId = symbol.classId.outerClassId ?: return null
        val parent = session.symbolProvider.getClassLikeSymbolByClassId(parentId) as? FirClassSymbol<*>
        return parent?.takeIf(::isSettingsClass)
    }
}
