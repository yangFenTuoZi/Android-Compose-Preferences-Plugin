package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.KtLightSourceElement
import org.jetbrains.kotlin.KtPsiSourceElement
import org.jetbrains.kotlin.KtSourceElement
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.DirectDeclarationsAccess
import org.jetbrains.kotlin.fir.declarations.FirFile
import org.jetbrains.kotlin.fir.declarations.findArgumentByName
import org.jetbrains.kotlin.fir.declarations.getAnnotationByClassId
import org.jetbrains.kotlin.fir.declarations.utils.isLocal
import org.jetbrains.kotlin.fir.declarations.utils.visibility
import org.jetbrains.kotlin.fir.expressions.FirAnnotation
import org.jetbrains.kotlin.fir.expressions.FirAnnotationCall
import org.jetbrains.kotlin.fir.expressions.FirCollectionLiteral
import org.jetbrains.kotlin.fir.expressions.FirExpression
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.expressions.FirGetClassCall
import org.jetbrains.kotlin.fir.expressions.FirLazyExpression
import org.jetbrains.kotlin.fir.expressions.FirLiteralExpression
import org.jetbrains.kotlin.fir.expressions.FirNamedArgumentExpression
import org.jetbrains.kotlin.fir.expressions.FirPropertyAccessExpression
import org.jetbrains.kotlin.fir.expressions.FirResolvedQualifier
import org.jetbrains.kotlin.fir.expressions.FirVarargArgumentsExpression
import org.jetbrains.kotlin.fir.expressions.FirWrappedArgumentExpression
import org.jetbrains.kotlin.fir.expressions.UnresolvedExpressionTypeAccess
import org.jetbrains.kotlin.fir.expressions.impl.FirResolvedArgumentList
import org.jetbrains.kotlin.fir.resolve.providers.firProvider
import org.jetbrains.kotlin.fir.resolve.providers.symbolProvider
import org.jetbrains.kotlin.fir.resolve.toRegularClassSymbol
import org.jetbrains.kotlin.fir.symbols.FirLazyResolveContractViolationException
import org.jetbrains.kotlin.fir.symbols.SymbolInternals
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.FirUserTypeRef
import org.jetbrains.kotlin.fir.types.type
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.ValueArgument
import java.lang.reflect.Method

internal data class PreferenceFieldInfo(
    val modelSymbol: FirRegularClassSymbol,
    val name: Name,
    val type: ConeKotlinType,
)

internal data class PreferenceTargetInfo(
    val classSymbol: FirRegularClassSymbol,
    val fields: List<PreferenceFieldInfo>,
)

internal fun isValidPreferenceTarget(symbol: FirRegularClassSymbol): Boolean =
    symbol.classId.outerClassId == null &&
        !symbol.isLocal &&
        symbol.rawStatus.isData &&
        symbol.typeParameterSymbols.isEmpty()

private val targetsArgName = Name.identifier("targets")
private val arrayOfArgName = Name.identifier("arrayOf")
private val kotlinDefaultPackage = FqName("kotlin")
private val lightExpressionTokenNames = setOf(
    "CLASS_LITERAL_EXPRESSION",
    "COLLECTION_LITERAL_EXPRESSION",
    "CALL_EXPRESSION",
    "DOT_QUALIFIED_EXPRESSION",
    "REFERENCE_EXPRESSION",
    "BOOLEAN_CONSTANT",
    "PARENTHESIZED",
)
private val lightIgnoredTokenNames = setOf(
    "WHITE_SPACE",
    "EOL_COMMENT",
    "BLOCK_COMMENT",
    "DOC_COMMENT",
    "SHEBANG_COMMENT",
)

// Android Studio IDE 运行未重定位的 com.intellij.*，而独立编译器使用 org.jetbrains.kotlin.com.intellij.*；
// 这里只依赖反射调用涉及 IntelliJ 类型的桥接方法，确保字节码中不包含任何重定位后的包名前缀。
private object SourceReflection {
    val psiGetter: Method? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        KtPsiSourceElement::class.java.methods.firstOrNull { it.name == "getPsi" && it.parameterCount == 0 }
    }
    val lightNodeGetter: Method? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        KtLightSourceElement::class.java.methods.firstOrNull { it.name == "getLighterASTNode" && it.parameterCount == 0 }
    }
    val lightTreeGetter: Method? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        KtLightSourceElement::class.java.methods.firstOrNull { it.name == "getTreeStructure" && it.parameterCount == 0 }
    }
    val lightNodeAccessors = object : ClassValue<LightNodeAccessors>() {
        override fun computeValue(type: Class<*>): LightNodeAccessors = LightNodeAccessors(
            tokenType = type.methods.firstOrNull { it.name == "getTokenType" && it.parameterCount == 0 }
        )
    }
    val lightTreeAccessors = object : ClassValue<LightTreeAccessors>() {
        override fun computeValue(type: Class<*>): LightTreeAccessors = LightTreeAccessors(
            getChildren = type.methods.firstOrNull { it.name == "getChildren" && it.parameterCount == 2 },
            disposeChildren = type.methods.firstOrNull { it.name == "disposeChildren" && it.parameterCount == 2 },
            text = type.methods.firstOrNull { it.name == "toString" && it.parameterCount == 1 },
        )
    }
    val lightChildrenRefAccessors = object : ClassValue<LightChildrenRefAccessors>() {
        override fun computeValue(type: Class<*>): LightChildrenRefAccessors = LightChildrenRefAccessors(
            constructor = type.getDeclaredConstructor(),
            get = type.methods.firstOrNull { it.name == "get" && it.parameterCount == 0 },
        )
    }
}

private data class LightNodeAccessors(val tokenType: Method?)

private data class LightTreeAccessors(
    val getChildren: Method?,
    val disposeChildren: Method?,
    val text: Method?,
)

private data class LightChildrenRefAccessors(
    val constructor: java.lang.reflect.Constructor<*>,
    val get: Method?,
)

internal fun extractClassArguments(
    annotation: FirAnnotation,
    argName: Name,
    owner: FirClassSymbol<*>,
    session: FirSession,
): List<FirRegularClassSymbol> = extractAnnotationArguments(
    annotation = annotation,
    argName = argName,
    includePositional = argName == targetsArgName,
).flatMap { expr -> extractClassSymbolsFromExpression(expr, owner, session) }

private fun extractAnnotationArguments(
    annotation: FirAnnotation,
    argName: Name,
    includePositional: Boolean,
): List<FirExpression> {
    val call = annotation as? FirAnnotationCall
    if (call != null) {
        val argList = call.argumentList
        if (argList is FirResolvedArgumentList) {
            return argList.mapping.entries
                .filter { it.value.name == argName }
                .map { it.key }
        }
        return argList.arguments.filter { expr ->
            val explicitName = argumentNameOf(expr)
            explicitName == argName || (includePositional && explicitName == null)
        }
    }
    return listOfNotNull(annotation.findArgumentByName(argName))
}

private fun argumentNameOf(expression: FirExpression): Name? = when (expression) {
    is FirNamedArgumentExpression -> expression.name
    is FirLazyExpression -> lazyArgumentName(expression.source)
    else -> null
}

private fun unwrapPsi(source: KtSourceElement?): Any? {
    val psiSource = when (source) {
        is KtPsiSourceElement -> source
        is KtLightSourceElement -> source.unwrapToKtPsiSourceElement()
        else -> null
    } ?: return null
    return SourceReflection.psiGetter?.invoke(psiSource)
}

private fun unwrapLightSource(source: KtSourceElement?): Pair<Any, Any>? {
    val light = source as? KtLightSourceElement ?: return null
    val node = SourceReflection.lightNodeGetter?.invoke(light) ?: return null
    val tree = SourceReflection.lightTreeGetter?.invoke(light) ?: return null
    return node to tree
}

private fun lazyArgumentName(source: KtSourceElement?): Name? {
    val psi = unwrapPsi(source)
    if (psi != null) {
        return (psi as? ValueArgument)?.getArgumentName()?.asName
    }
    val (node, tree) = unwrapLightSource(source) ?: return null
    if (lightTokenName(node) != "VALUE_ARGUMENT") return null
    val nameNode = lightChildren(node, tree).firstOrNull { lightTokenName(it) == "VALUE_ARGUMENT_NAME" }
        ?: return null
    val refNode = lightChildren(nameNode, tree).firstOrNull { lightTokenName(it) == "REFERENCE_EXPRESSION" }
        ?: nameNode
    val identifier = unquoteIdentifier(lightNodeText(refNode, tree).trim())
    return identifier.takeIf { it.isNotEmpty() }?.let(Name::identifier)
}

private fun extractClassSymbolsFromExpression(
    expression: FirExpression,
    owner: FirClassSymbol<*>,
    session: FirSession,
): List<FirRegularClassSymbol> = when (expression) {
    is FirCollectionLiteral -> expression.argumentList.arguments.flatMap {
        extractClassSymbolsFromExpression(it, owner, session)
    }
    is FirVarargArgumentsExpression -> expression.arguments.flatMap {
        extractClassSymbolsFromExpression(it, owner, session)
    }
    is FirWrappedArgumentExpression -> extractClassSymbolsFromExpression(expression.expression, owner, session)
    is FirFunctionCall -> {
        val receiver = expression.explicitReceiver
        val isArrayOfCall = expression.calleeReference.name == arrayOfArgName && (
            receiver == null ||
                (receiver as? FirPropertyAccessExpression)?.calleeReference?.name == kotlinDefaultPackage.shortName()
            )
        if (isArrayOfCall) {
            expression.argumentList.arguments.flatMap {
                extractClassSymbolsFromExpression(it, owner, session)
            }
        } else {
            emptyList()
        }
    }
    is FirGetClassCall -> listOfNotNull(resolveGetClassCallTarget(expression, owner, session))
    is FirLazyExpression -> extractClassSymbolsFromLazySource(expression.source, owner, session)
    else -> emptyList()
}

private fun extractClassSymbolsFromLazySource(
    source: KtSourceElement?,
    owner: FirClassSymbol<*>,
    session: FirSession,
): List<FirRegularClassSymbol> {
    val psi = unwrapPsi(source)
    if (psi != null) {
        val rootExpr = when (psi) {
            is ValueArgument -> psi.getArgumentExpression()
            is KtExpression -> psi
            else -> null
        }
        return extractClassSymbolsFromPsi(rootExpr, owner, session)
    }
    val (node, tree) = unwrapLightSource(source) ?: return emptyList()
    val rootNode = unwrapLightValueArgument(node, tree) ?: return emptyList()
    return extractClassSymbolsFromLightNode(rootNode, tree, owner, session)
}

private fun extractClassSymbolsFromPsi(
    expression: KtExpression?,
    owner: FirClassSymbol<*>,
    session: FirSession,
): List<FirRegularClassSymbol> = when (val expr = unwrapPsiParentheses(expression)) {
    is KtClassLiteralExpression -> {
        val segments = collectPsiQualifierSegments(expr.receiverExpression) ?: return emptyList()
        listOfNotNull(resolveClassFromSegments(segments, owner, session))
    }
    is KtCollectionLiteralExpression -> expr.getInnerExpressions().flatMap {
        extractClassSymbolsFromPsi(it, owner, session)
    }
    is KtCallExpression -> if (isPsiArrayOfCallee(expr.calleeExpression)) {
        (expr.valueArguments as List<*>).flatMap { arg ->
            val valueArg = arg as? ValueArgument ?: return@flatMap emptyList()
            extractClassSymbolsFromPsi(valueArg.getArgumentExpression(), owner, session)
        }
    } else {
        emptyList()
    }
    is KtDotQualifiedExpression -> {
        val selectorCall = unwrapPsiParentheses(expr.selectorExpression) as? KtCallExpression
        val receiverName = (unwrapPsiParentheses(expr.receiverExpression) as? KtSimpleNameExpression)
            ?.getReferencedNameAsName()
        if (receiverName == kotlinDefaultPackage.shortName() &&
            selectorCall != null &&
            isPsiArrayOfCallee(selectorCall.calleeExpression)
        ) {
            (selectorCall.valueArguments as List<*>).flatMap { arg ->
                val valueArg = arg as? ValueArgument ?: return@flatMap emptyList()
                extractClassSymbolsFromPsi(valueArg.getArgumentExpression(), owner, session)
            }
        } else {
            emptyList()
        }
    }
    else -> emptyList()
}

private fun isPsiArrayOfCallee(callee: KtExpression?): Boolean =
    (unwrapPsiParentheses(callee) as? KtSimpleNameExpression)?.getReferencedNameAsName() == arrayOfArgName

private fun unwrapPsiParentheses(expression: KtExpression?): KtExpression? {
    var current = expression
    while (current is KtParenthesizedExpression) {
        current = current.expression
    }
    return current
}

private fun collectPsiQualifierSegments(expression: KtExpression?): List<String>? =
    when (val expr = unwrapPsiParentheses(expression)) {
        is KtSimpleNameExpression -> listOf(expr.getReferencedNameAsName().asString())
        is KtDotQualifiedExpression -> {
            val prefix = collectPsiQualifierSegments(expr.receiverExpression) ?: return null
            val suffix = (unwrapPsiParentheses(expr.selectorExpression) as? KtSimpleNameExpression)
                ?.getReferencedNameAsName()?.asString() ?: return null
            prefix + suffix
        }
        else -> null
    }

private fun extractClassSymbolsFromLightNode(
    node: Any,
    tree: Any,
    owner: FirClassSymbol<*>,
    session: FirSession,
): List<FirRegularClassSymbol> {
    val unwrapped = unwrapLightParentheses(node, tree)
    return when (lightTokenName(unwrapped)) {
        "CLASS_LITERAL_EXPRESSION" -> {
            val receiver = lightChildren(unwrapped, tree).firstOrNull { lightTokenName(it) in lightExpressionTokenNames }
                ?: return emptyList()
            val segments = collectLightQualifierSegments(receiver, tree) ?: return emptyList()
            listOfNotNull(resolveClassFromSegments(segments, owner, session))
        }
        "COLLECTION_LITERAL_EXPRESSION" -> lightChildren(unwrapped, tree)
            .filter { lightTokenName(it) in lightExpressionTokenNames }
            .flatMap { extractClassSymbolsFromLightNode(it, tree, owner, session) }
        "CALL_EXPRESSION" -> {
            val children = lightChildren(unwrapped, tree)
            val callee = children.firstOrNull { lightTokenName(it) in lightExpressionTokenNames }
            if (!isLightArrayOfCallee(callee, tree)) return emptyList()
            val argList = children.firstOrNull { lightTokenName(it) == "VALUE_ARGUMENT_LIST" }
                ?: return emptyList()
            lightChildren(argList, tree)
                .filter { lightTokenName(it) == "VALUE_ARGUMENT" }
                .mapNotNull { unwrapLightValueArgument(it, tree) }
                .flatMap { extractClassSymbolsFromLightNode(it, tree, owner, session) }
        }
        "DOT_QUALIFIED_EXPRESSION" -> {
            val exprChildren = lightChildren(unwrapped, tree).filter { lightTokenName(it) in lightExpressionTokenNames }
            if (exprChildren.size != 2) return emptyList()
            val receiverSegments = collectLightQualifierSegments(exprChildren[0], tree)
            val selectorCall = unwrapLightParentheses(exprChildren[1], tree)
            if (receiverSegments == listOf("kotlin") && lightTokenName(selectorCall) == "CALL_EXPRESSION") {
                extractClassSymbolsFromLightNode(selectorCall, tree, owner, session)
            } else {
                emptyList()
            }
        }
        else -> emptyList()
    }
}

private fun isLightArrayOfCallee(callee: Any?, tree: Any): Boolean {
    val node = callee?.let { unwrapLightParentheses(it, tree) } ?: return false
    return lightTokenName(node) == "REFERENCE_EXPRESSION" &&
        unquoteIdentifier(lightNodeText(node, tree).trim()) == "arrayOf"
}

private fun collectLightQualifierSegments(node: Any, tree: Any): List<String>? {
    val unwrapped = unwrapLightParentheses(node, tree)
    return when (lightTokenName(unwrapped)) {
        "REFERENCE_EXPRESSION" -> listOf(unquoteIdentifier(lightNodeText(unwrapped, tree).trim()))
        "DOT_QUALIFIED_EXPRESSION" -> {
            val exprChildren = lightChildren(unwrapped, tree).filter { lightTokenName(it) in lightExpressionTokenNames }
            if (exprChildren.size != 2) return null
            val prefix = collectLightQualifierSegments(exprChildren[0], tree) ?: return null
            val selector = unwrapLightParentheses(exprChildren[1], tree)
            if (lightTokenName(selector) != "REFERENCE_EXPRESSION") return null
            prefix + unquoteIdentifier(lightNodeText(selector, tree).trim())
        }
        else -> null
    }
}

private fun unwrapLightValueArgument(node: Any, tree: Any): Any? =
    if (lightTokenName(node) == "VALUE_ARGUMENT") {
        lightChildren(node, tree).firstOrNull { lightTokenName(it) in lightExpressionTokenNames }
    } else {
        node
    }

private fun unwrapLightParentheses(node: Any, tree: Any): Any {
    var current = node
    while (lightTokenName(current) == "PARENTHESIZED") {
        current = lightChildren(current, tree).firstOrNull { lightTokenName(it) in lightExpressionTokenNames } ?: break
    }
    return current
}

private fun lightTokenName(node: Any): String? =
    SourceReflection.lightNodeAccessors.get(node.javaClass).tokenType
        ?.invoke(node)?.toString()

private fun lightNodeText(node: Any, tree: Any): String =
    SourceReflection.lightTreeAccessors.get(tree.javaClass).text
        ?.invoke(tree, node)?.toString().orEmpty()

private fun lightChildren(node: Any, tree: Any): List<Any> {
    val treeAccessors = SourceReflection.lightTreeAccessors.get(tree.javaClass)
    val getChildren = treeAccessors.getChildren
        ?: return emptyList()
    val refClass = getChildren.parameterTypes[1]
    val refAccessors = SourceReflection.lightChildrenRefAccessors.get(refClass)
    val ref = refAccessors.constructor.newInstance()
    val count = (getChildren.invoke(tree, node, ref) as? Int) ?: 0
    if (count <= 0) return emptyList()
    val array = refAccessors.get?.invoke(ref) as? Array<*> ?: return emptyList()
    return try {
        buildList(count) {
            for (i in 0 until minOf(count, array.size)) {
                val child = array[i] ?: continue
                if (lightTokenName(child) !in lightIgnoredTokenNames) {
                    add(child)
                }
            }
        }
    } finally {
        treeAccessors.disposeChildren?.invoke(tree, array, count)
    }
}

private fun unquoteIdentifier(text: String): String =
    if (text.length >= 2 && text.startsWith('`') && text.endsWith('`')) {
        text.substring(1, text.length - 1)
    } else {
        text
    }

/**
 * 仅在安全前提下匹配注解，避免在作用域/成员生成期触发 TYPES 或 COMPILER_REQUIRED_ANNOTATIONS 懒解析契约异常。
 */
@OptIn(SymbolInternals::class)
internal fun findCompilerAnnotation(
    symbol: FirClassSymbol<*>,
    annotationClassId: ClassId,
    session: FirSession,
): FirAnnotation? {
    val ownerSession = symbol.moduleData.session
    val rawAnnotations = symbol.fir.annotations
    if (rawAnnotations.isEmpty()) return null
    rawAnnotations.getAnnotationByClassId(annotationClassId, ownerSession)?.let { return it }
    rawAnnotations.firstOrNull { ann ->
        val userType = ann.annotationTypeRef as? FirUserTypeRef ?: return@firstOrNull false
        val segments = userType.qualifier.map { it.name.asString() }
        resolveClassFromSegments(segments, symbol, session)?.classId == annotationClassId
    }?.let { return it }
    return try {
        symbol.resolvedCompilerAnnotationsWithClassIds
            .getAnnotationByClassId(annotationClassId, ownerSession)
    } catch (t: Throwable) {
        if (generateSequence(t) { it.cause }.any { it is FirLazyResolveContractViolationException }) {
            null
        } else {
            throw t
        }
    }
}

@OptIn(UnresolvedExpressionTypeAccess::class)
private fun resolveGetClassCallTarget(
    call: FirGetClassCall,
    owner: FirClassSymbol<*>,
    session: FirSession,
): FirRegularClassSymbol? {
    val qualifier = call.argument as? FirResolvedQualifier
    if (qualifier != null) {
        // Android Studio 与 Gradle 使用不同的 Kotlin 补丁版本；用两端共有的名称信息解析符号。
        qualifier.relativeClassFqName?.let { relativeClassFqName ->
            val classId = ClassId(
                qualifier.packageFqName,
                relativeClassFqName,
                isLocal = false,
            )
            (session.symbolProvider.getClassLikeSymbolByClassId(classId) as? FirRegularClassSymbol)?.let { return it }
        }
    }

    val propAccess = call.argument as? FirPropertyAccessExpression
    if (propAccess != null) {
        resolveClassFromAccessExpression(propAccess, owner, session)?.let { return it }
    }

    return call.coneTypeOrNull?.typeArguments?.getOrNull(0)?.type?.toRegularClassSymbol(session)
}

private fun resolveClassFromAccessExpression(
    expr: FirPropertyAccessExpression,
    owner: FirClassSymbol<*>,
    session: FirSession,
): FirRegularClassSymbol? {
    val segments = collectAccessSegments(expr) ?: return null
    return resolveClassFromSegments(segments, owner, session)
}

private fun resolveClassFromSegments(
    segments: List<String>,
    owner: FirClassSymbol<*>,
    session: FirSession,
): FirRegularClassSymbol? {
    if (segments.isEmpty()) return null
    val ownerSession = owner.moduleData.session
    val symbolProvider = session.symbolProvider
    val ownerSymbolProvider = ownerSession.symbolProvider
    fun lookupClass(classId: ClassId): FirRegularClassSymbol? =
        (symbolProvider.getClassLikeSymbolByClassId(classId) as? FirRegularClassSymbol)
            ?: if (ownerSymbolProvider !== symbolProvider) {
                ownerSymbolProvider.getClassLikeSymbolByClassId(classId) as? FirRegularClassSymbol
            } else {
                null
            }

    if (segments.size > 1) {
        for (pkgLen in (segments.size - 1) downTo 0) {
            val packageFqName = if (pkgLen == 0) FqName.ROOT else FqName.fromSegments(segments.subList(0, pkgLen))
            val relativeClassName = FqName.fromSegments(segments.subList(pkgLen, segments.size))
            lookupClass(ClassId(packageFqName, relativeClassName, isLocal = false))?.let { return it }
        }
        val base = resolveShortClassName(Name.identifier(segments.first()), owner, ownerSession, ::lookupClass)
        if (base != null) {
            var currentId = base.classId
            for (i in 1 until segments.size) {
                currentId = currentId.createNestedClassId(Name.identifier(segments[i]))
            }
            lookupClass(currentId)?.let { return it }
        }
        return null
    }

    return resolveShortClassName(Name.identifier(segments.single()), owner, ownerSession, ::lookupClass)
}

private fun resolveShortClassName(
    shortName: Name,
    owner: FirClassSymbol<*>,
    ownerSession: FirSession,
    lookupClass: (ClassId) -> FirRegularClassSymbol?,
): FirRegularClassSymbol? {
    val file: FirFile? = ownerSession.firProvider.getFirClassifierContainerFileIfAny(owner)

    // 1. 先检查显式导入（含别名导入）
    if (file != null) {
        for (imp in file.imports) {
            if (imp.isAllUnder) continue
            val importedFqName = imp.importedFqName ?: continue
            val effectiveName = imp.aliasName ?: importedFqName.shortName()
            if (effectiveName == shortName) {
                lookupClassByFqName(importedFqName, lookupClass)?.let { return it }
            }
        }
    }

    // 2. 再检查同包类
    lookupClass(ClassId(owner.classId.packageFqName, shortName))?.let { return it }

    // 3. 检查通配符导入
    if (file != null) {
        for (imp in file.imports) {
            if (!imp.isAllUnder) continue
            val packageFqName = imp.importedFqName ?: continue
            lookupClass(ClassId(packageFqName, shortName))?.let { return it }
        }
    }

    // 4. 默认导入的 kotlin 包（例如显式传入 event = Unit::class）
    lookupClass(ClassId(kotlinDefaultPackage, shortName))?.let { return it }
    return null
}

private fun lookupClassByFqName(
    fqName: FqName,
    lookupClass: (ClassId) -> FirRegularClassSymbol?,
): FirRegularClassSymbol? {
    lookupClass(ClassId.topLevel(fqName))?.let { return it }
    val segments = fqName.pathSegments().map { it.asString() }
    if (segments.size <= 1) return null
    for (pkgLen in (segments.size - 2) downTo 0) {
        val packageFqName = if (pkgLen == 0) FqName.ROOT else FqName.fromSegments(segments.subList(0, pkgLen))
        val relativeClassName = FqName.fromSegments(segments.subList(pkgLen, segments.size))
        lookupClass(ClassId(packageFqName, relativeClassName, isLocal = false))?.let { return it }
    }
    return null
}

private fun collectAccessSegments(expr: FirPropertyAccessExpression): List<String>? {
    val name = expr.calleeReference.name.asString()
    val receiver = expr.explicitReceiver ?: return listOf(name)
    return when (receiver) {
        is FirPropertyAccessExpression -> collectAccessSegments(receiver)?.plus(name)
        is FirResolvedQualifier -> {
            val prefix = buildList {
                if (!receiver.packageFqName.isRoot) {
                    addAll(receiver.packageFqName.pathSegments().map { it.asString() })
                }
                receiver.relativeClassFqName?.let { rel ->
                    addAll(rel.pathSegments().map { it.asString() })
                }
            }
            prefix + name
        }
        else -> null
    }
}

internal fun extractSingleClassArgument(
    annotation: FirAnnotation,
    argName: Name,
    owner: FirClassSymbol<*>,
    session: FirSession,
    includePositional: Boolean = false,
): FirRegularClassSymbol? {
    val expr = extractAnnotationArguments(annotation, argName, includePositional).firstOrNull()
        ?: return null
    return extractClassSymbolsFromExpression(expr, owner, session).firstOrNull()
}

internal fun resolvePreferenceConstants(
    model: FirRegularClassSymbol,
    session: FirSession,
): FirRegularClassSymbol? {
    val annotation = findCompilerAnnotation(model, preferenceDataId, session) ?: return null
    return extractSingleClassArgument(annotation, constantsArgName, model, session, includePositional = true)
}

internal fun resolvePreferenceEventClass(
    viewModelAnnotation: FirAnnotation,
    owner: FirClassSymbol<*>,
    session: FirSession,
): FirRegularClassSymbol? {
    val eventSymbol = extractSingleClassArgument(
        viewModelAnnotation,
        Name.identifier("event"),
        owner,
        session,
    ) ?: return null
    return eventSymbol.takeIf { it.classId != unitClassId }
}

internal fun shouldGenerateUpdaters(
    viewModelAnnotation: FirAnnotation,
): Boolean {
    val expr = extractAnnotationArguments(
        annotation = viewModelAnnotation,
        argName = Name.identifier("generateUpdaters"),
        includePositional = false,
    ).firstOrNull() ?: return true
    return extractBooleanFromExpression(expr) ?: true
}

private fun extractBooleanFromExpression(expression: FirExpression): Boolean? = when (expression) {
    is FirWrappedArgumentExpression -> extractBooleanFromExpression(expression.expression)
    is FirLiteralExpression -> expression.value as? Boolean
    is FirLazyExpression -> extractBooleanFromLazySource(expression.source)
    else -> null
}

private fun extractBooleanFromLazySource(source: KtSourceElement?): Boolean? {
    val psi = unwrapPsi(source)
    if (psi != null) {
        val rootExpr = when (psi) {
            is ValueArgument -> psi.getArgumentExpression()
            is KtExpression -> psi
            else -> null
        }
        val literal = unwrapPsiParentheses(rootExpr) as? KtConstantExpression ?: return null
        return parseBooleanLiteral(literal.text)
    }
    val (node, tree) = unwrapLightSource(source) ?: return null
    val rootNode = unwrapLightValueArgument(node, tree) ?: return null
    val unwrapped = unwrapLightParentheses(rootNode, tree)
    if (lightTokenName(unwrapped) != "BOOLEAN_CONSTANT") return null
    return parseBooleanLiteral(lightNodeText(unwrapped, tree).trim())
}

private fun parseBooleanLiteral(text: String): Boolean? = when (text) {
    "true" -> true
    "false" -> false
    else -> null
}

internal fun resolveViewModelTargetSymbols(
    viewModelSymbol: FirClassSymbol<*>,
    session: FirSession,
): List<FirRegularClassSymbol> {
    val annotation = findCompilerAnnotation(viewModelSymbol, preferenceViewModelId, session) ?: return emptyList()
    val directTargets = extractClassArguments(annotation, Name.identifier("targets"), viewModelSymbol, session)
    if (directTargets.isNotEmpty()) return directTargets.distinctBy { it.classId }
    val eventSymbol = resolvePreferenceEventClass(annotation, viewModelSymbol, session) ?: return emptyList()
    val eventAnnotation = findCompilerAnnotation(eventSymbol, preferenceEventsId, session) ?: return emptyList()
    return extractClassArguments(eventAnnotation, Name.identifier("targets"), eventSymbol, session)
        .distinctBy { it.classId }
}

@OptIn(DirectDeclarationsAccess::class)
internal fun extractTargetInfos(
    targetSymbols: List<FirRegularClassSymbol>,
): List<PreferenceTargetInfo> = targetSymbols.filter(::isValidPreferenceTarget).map { symbol ->
    val primaryConstructor = symbol.declarationSymbols
        .filterIsInstance<FirConstructorSymbol>()
        .firstOrNull { it.isPrimary }
    val fields = primaryConstructor?.valueParameterSymbols.orEmpty().map { param ->
        PreferenceFieldInfo(
            modelSymbol = symbol,
            name = param.name,
            type = param.resolvedReturnType,
        )
    }
    PreferenceTargetInfo(symbol, fields)
}

@OptIn(DirectDeclarationsAccess::class)
internal fun collectAccessibleConfigItems(constants: FirRegularClassSymbol): Map<Name, FirPropertySymbol> {
    return constants.declarationSymbols.filterIsInstance<FirPropertySymbol>()
        .filter { it.receiverParameterSymbol == null }
        .filter { it.visibility == Visibilities.Public || it.visibility == Visibilities.Internal }
        .associateBy { it.name }
}

internal fun eventNestedClassName(fieldName: Name): Name {
    val raw = fieldName.asString()
    val pascal = raw.replaceFirstChar { it.uppercaseChar() }
    return Name.identifier("${pascal}Change")
}

internal fun updaterFunctionName(fieldName: Name): Name {
    val raw = fieldName.asString()
    val pascal = raw.replaceFirstChar { it.uppercaseChar() }
    return Name.identifier("update$pascal")
}
