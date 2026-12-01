package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.IrBlockBodyBuilder
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.builders.IrStatementsBuilder
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irBranch
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irCallConstructor
import org.jetbrains.kotlin.ir.builders.irConcat
import org.jetbrains.kotlin.ir.builders.irDelegatingConstructorCall
import org.jetbrains.kotlin.ir.builders.irElseBranch
import org.jetbrains.kotlin.ir.builders.irEqeqeq
import org.jetbrains.kotlin.ir.builders.irEquals
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetField
import org.jetbrains.kotlin.ir.builders.irGetObjectValue
import org.jetbrains.kotlin.ir.builders.irIfNull
import org.jetbrains.kotlin.ir.builders.irIfThenReturnFalse
import org.jetbrains.kotlin.ir.builders.irIfThenReturnTrue
import org.jetbrains.kotlin.ir.builders.irImplicitCast
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irIs
import org.jetbrains.kotlin.ir.builders.irNotIs
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irSetField
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irWhen
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrAnnotation
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrClassReference
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrVararg
import org.jetbrains.kotlin.ir.expressions.addArgument
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.file
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.util.isAnnotationWithEqualFqName
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.util.properties
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class PreferenceViewModelIrGeneration : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        moduleFragment.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                element.acceptChildrenVoid(this)
            }

            override fun visitClass(declaration: IrClass) {
                val origin = declaration.origin as? IrDeclarationOrigin.GeneratedByPlugin
                if (origin?.pluginKey == PreferenceEventsKey) {
                    generateEventNestedClass(declaration, pluginContext)
                } else if (declaration.hasAnnotation(preferenceViewModelId)) {
                    generateViewModelMembers(declaration, pluginContext)
                }
                super.visitClass(declaration)
            }
        })
    }

    private fun generateEventNestedClass(eventClass: IrClass, context: IrPluginContext) {
        val constructor = eventClass.constructors.firstOrNull {
            (it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == PreferenceEventsKey
        } ?: return
        val valueProp = eventClass.properties.firstOrNull { it.name == valueName } ?: return
        val backingField = checkNotNull(valueProp.backingField)
        val valueParam = constructor.parameters.first { it.kind == IrParameterKind.Regular }
        val anyConstructor = context.irBuiltIns.anyClass.owner.constructors.single()
        val thisReceiver = checkNotNull(eventClass.thisReceiver)

        if (constructor.body == null) {
            constructor.body = DeclarationIrBuilder(context, constructor.symbol).irBlockBody {
                +irDelegatingConstructorCall(anyConstructor)
                +IrInstanceInitializerCallImpl(
                    startOffset = eventClass.startOffset,
                    endOffset = eventClass.endOffset,
                    classSymbol = eventClass.symbol,
                    type = context.irBuiltIns.unitType,
                )
                +irSetField(irGet(thisReceiver), backingField, irGet(valueParam))
            }
        }

        val getter = valueProp.getter
        if (getter != null && getter.body == null) {
            val getterReceiver = checkNotNull(getter.dispatchReceiverParameter)
            getter.body = DeclarationIrBuilder(context, getter.symbol).irBlockBody {
                +irReturn(irGetField(irGet(getterReceiver), backingField))
            }
        }

        val equalsFun = eventClass.functions.firstOrNull {
            (it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == PreferenceEventsKey &&
                it.name == equalsName
        }
        if (equalsFun != null && equalsFun.body == null) {
            val eqReceiver = checkNotNull(equalsFun.dispatchReceiverParameter)
            val otherParam = equalsFun.parameters.first { it.kind == IrParameterKind.Regular }
            equalsFun.body = DeclarationIrBuilder(context, equalsFun.symbol).irBlockBody {
                +irIfThenReturnTrue(irEqeqeq(irGet(eqReceiver), irGet(otherParam)))
                +irIfThenReturnFalse(irNotIs(irGet(otherParam), eventClass.defaultType))
                val castOther = irImplicitCast(irGet(otherParam), eventClass.defaultType)
                +irReturn(
                    irEquals(
                        irGetField(irGet(eqReceiver), backingField),
                        irGetField(castOther, backingField),
                    )
                )
            }
        }

        val hashCodeFun = eventClass.functions.firstOrNull {
            (it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == PreferenceEventsKey &&
                it.name == hashCodeName
        }
        if (hashCodeFun != null && hashCodeFun.body == null) {
            val hcReceiver = checkNotNull(hashCodeFun.dispatchReceiverParameter)
            val anyHashCode = context.irBuiltIns.anyClass.owner.functions.single { it.name == hashCodeName }
            hashCodeFun.body = DeclarationIrBuilder(context, hashCodeFun.symbol).irBlockBody {
                val fieldVal = irTemporary(irGetField(irGet(hcReceiver), backingField))
                val hashExpr = irCall(anyHashCode.symbol, context.irBuiltIns.intType).apply {
                    dispatchReceiver = irGet(fieldVal)
                }
                +irReturn(
                    if (backingField.type.isNullable()) {
                        irIfNull(
                            context.irBuiltIns.intType,
                            irGet(fieldVal),
                            irInt(0),
                            hashExpr,
                        )
                    } else {
                        hashExpr
                    }
                )
            }
        }

        val toStringFun = eventClass.functions.firstOrNull {
            (it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == PreferenceEventsKey &&
                it.name == toStringName
        }
        if (toStringFun != null && toStringFun.body == null) {
            val tsReceiver = checkNotNull(toStringFun.dispatchReceiverParameter)
            toStringFun.body = DeclarationIrBuilder(context, toStringFun.symbol).irBlockBody {
                +irReturn(
                    irConcat().apply {
                        addArgument(irString("${eventClass.name.asString()}(value="))
                        addArgument(irGetField(irGet(tsReceiver), backingField))
                        addArgument(irString(")"))
                    }
                )
            }
        }
    }

    private fun generateViewModelMembers(viewModelClass: IrClass, context: IrPluginContext) {
        val vmAnnotation = viewModelClass.annotations.firstOrNull {
            it.isAnnotationWithEqualFqName(preferenceViewModelId.asSingleFqName())
        } ?: return
        val sourceFile = viewModelClass.file
        val finder = context.finderForSource(sourceFile)
        val configItem = checkNotNull(finder.findClass(configItemId)).owner
        val derivedFlowsClass = checkNotNull(finder.findClass(preferenceDerivedFlowsId)).owner
        val coerceMethod = configItem.functions.single { it.name == coerceName }
        val getOrCreateMethod = derivedFlowsClass.functions.single { it.name.asString() == "getOrCreate" }

        val eventClass = resolveEventIrClass(vmAnnotation)
        val targetClasses = resolveTargetIrClasses(vmAnnotation, eventClass)
        val generateUpdaters = resolveBooleanArg(vmAnnotation, Name.identifier("generateUpdaters"), true)

        val sourcesByModel = collectSourcesByModel(viewModelClass)
        val updatersByModel = collectUpdatersByModel(viewModelClass)

        val flowsProp = viewModelClass.properties.single { it.name == derivedFlowsPropName }
        val flowsField = checkNotNull(flowsProp.backingField)
        initDerivedFlowsField(flowsField, derivedFlowsClass, context)

        val fieldBindings = buildList {
            for (modelClass in targetClasses) {
                val constants = resolvePreferenceConstants(modelClass)
                val configProperties = constants.properties.associateBy { it.name }
                val sourceProp = checkNotNull(sourcesByModel[modelClass]) {
                    "找不到 ${modelClass.name} 对应的 @PreferenceSource 属性"
                }
                val updaterFun = updatersByModel[modelClass]
                val modelProperties = modelClass.properties.associateBy { it.name }
                val primaryCtor = checkNotNull(modelClass.primaryConstructor)
                val copyFun = modelClass.functions.firstOrNull { it.name.asString() == "copy" }
                for (param in primaryCtor.parameters.filter { it.kind == IrParameterKind.Regular }) {
                    val fieldProp = checkNotNull(modelProperties[param.name])
                    val configProp = checkNotNull(configProperties[param.name]) {
                        "找不到配置项 ${constants.name}.${param.name}"
                    }
                    context.recordLookup(configProp, sourceFile)
                    add(
                        FieldBinding(
                            modelClass = modelClass,
                            fieldName = param.name,
                            fieldType = param.type,
                            fieldProp = fieldProp,
                            configProp = configProp,
                            constants = constants,
                            sourceProp = sourceProp,
                            updaterFun = updaterFun,
                            copyFun = copyFun,
                        )
                    )
                }
            }
        }
        val bindingsByName = fieldBindings.associateBy { it.fieldName }
        val bindingsByUpdater = fieldBindings.associateBy { updaterFunctionName(it.fieldName) }

        for (prop in viewModelClass.properties) {
            val origin = prop.origin as? IrDeclarationOrigin.GeneratedByPlugin ?: continue
            if (origin.pluginKey != PreferenceViewModelKey || prop.name == derivedFlowsPropName) continue
            val binding = bindingsByName[prop.name] ?: continue
            val getter = prop.getter ?: continue
            generateDerivedFlowGetter(
                getter = getter,
                flowsField = flowsField,
                getOrCreateMethod = getOrCreateMethod,
                binding = binding,
                context = context,
            )
        }

        val generatedUpdaters = mutableMapOf<Name, IrSimpleFunction>()
        if (generateUpdaters) {
            for (fn in viewModelClass.functions) {
                val origin = fn.origin as? IrDeclarationOrigin.GeneratedByPlugin ?: continue
                if (origin.pluginKey != PreferenceViewModelKey || fn.name == onEventName) continue
                val binding = bindingsByUpdater[fn.name] ?: continue
                generateUpdaterFunction(
                    function = fn,
                    binding = binding,
                    coerceMethod = coerceMethod,
                    context = context,
                )
                generatedUpdaters[binding.fieldName] = fn
            }
        }

        if (eventClass != null) {
            val onEventFun = viewModelClass.functions.firstOrNull {
                val origin = it.origin as? IrDeclarationOrigin.GeneratedByPlugin
                origin?.pluginKey == PreferenceViewModelKey && it.name == onEventName
            }
            if (onEventFun != null) {
                generateOnEventFunction(
                    function = onEventFun,
                    eventClass = eventClass,
                    bindings = fieldBindings,
                    generatedUpdaters = generatedUpdaters,
                    coerceMethod = coerceMethod,
                    context = context,
                )
            }
        }
    }

    private fun initDerivedFlowsField(
        flowsField: IrField,
        derivedFlowsClass: IrClass,
        context: IrPluginContext,
    ) {
        if (flowsField.initializer != null) return
        val ctor = checkNotNull(derivedFlowsClass.primaryConstructor)
        flowsField.initializer = context.irFactory.createExpressionBody(
            flowsField.startOffset,
            flowsField.endOffset,
            DeclarationIrBuilder(context, flowsField.symbol).irCallConstructor(ctor.symbol, emptyList()),
        )
    }

    private fun generateDerivedFlowGetter(
        getter: IrSimpleFunction,
        flowsField: IrField,
        getOrCreateMethod: IrSimpleFunction,
        binding: FieldBinding,
        context: IrPluginContext,
    ) {
        val thisReceiver = checkNotNull(getter.dispatchReceiverParameter)
        val sourceGetter = checkNotNull(binding.sourceProp.getter)
        val fieldGetter = checkNotNull(binding.fieldProp.getter)
        val modelType = binding.modelClass.defaultType
        val fieldType = binding.fieldType

        val lambda = buildSingleArgLambda(
            parent = getter,
            paramType = modelType,
            returnType = fieldType,
            context = context,
        ) { param ->
            +irReturn(
                irCall(fieldGetter.symbol, fieldType).apply {
                    dispatchReceiver = irGet(param)
                }
            )
        }
        val function1Type = context.irBuiltIns.functionN(1).typeWith(modelType, fieldType)

        getter.body = DeclarationIrBuilder(context, getter.symbol).irBlockBody {
            +irReturn(
                irCall(
                    getOrCreateMethod.symbol,
                    getter.returnType,
                    listOf(modelType, fieldType),
                ).apply {
                    dispatchReceiver = irGetField(irGet(thisReceiver), flowsField)
                    arguments[1] = irString(binding.fieldName.asString())
                    arguments[2] = irCall(sourceGetter.symbol).apply {
                        dispatchReceiver = irGet(thisReceiver)
                    }
                    arguments[3] = IrFunctionExpressionImpl(
                        startOffset = getter.startOffset,
                        endOffset = getter.endOffset,
                        type = function1Type,
                        function = lambda,
                        origin = IrStatementOrigin.LAMBDA,
                    )
                }
            )
        }
    }

    private fun generateUpdaterFunction(
        function: IrSimpleFunction,
        binding: FieldBinding,
        coerceMethod: IrSimpleFunction,
        context: IrPluginContext,
    ) {
        val thisReceiver = checkNotNull(function.dispatchReceiverParameter)
        val valueParam = function.parameters.first { it.kind == IrParameterKind.Regular }
        function.body = DeclarationIrBuilder(context, function.symbol).irBlockBody {
            emitCoercedUpdateCall(
                builder = this,
                parent = function,
                thisReceiver = thisReceiver,
                rawValueExpr = irGet(valueParam),
                binding = binding,
                coerceMethod = coerceMethod,
                context = context,
            )
        }
    }

    private fun generateOnEventFunction(
        function: IrSimpleFunction,
        eventClass: IrClass,
        bindings: List<FieldBinding>,
        generatedUpdaters: Map<Name, IrSimpleFunction>,
        coerceMethod: IrSimpleFunction,
        context: IrPluginContext,
    ) {
        val thisReceiver = checkNotNull(function.dispatchReceiverParameter)
        val eventParam = function.parameters.first { it.kind == IrParameterKind.Regular }
        val nestedEventClasses = eventClass.declarations.filterIsInstance<IrClass>()
            .associateBy { it.name }

        function.body = DeclarationIrBuilder(context, function.symbol).irBlockBody {
            val branches = mutableListOf<IrBranch>()
            for (binding in bindings) {
                val nestedClass = nestedEventClasses[eventNestedClassName(binding.fieldName)] ?: continue
                val valueGetter = nestedClass.properties.firstOrNull { it.name == valueName }?.getter ?: continue
                val condition = irIs(irGet(eventParam), nestedClass.defaultType)
                val branchBody = irBlock(
                    startOffset = function.startOffset,
                    endOffset = function.endOffset,
                    resultType = context.irBuiltIns.unitType,
                ) {
                    val castEvent = irAs(irGet(eventParam), nestedClass.defaultType)
                    val valueExpr = irCall(valueGetter.symbol, binding.fieldType).apply {
                        dispatchReceiver = castEvent
                    }
                    val updater = generatedUpdaters[binding.fieldName]
                    if (updater != null) {
                        +irCall(updater.symbol).apply {
                            dispatchReceiver = irGet(thisReceiver)
                            arguments[1] = valueExpr
                        }
                    } else {
                        emitCoercedUpdateCall(
                            builder = this,
                            parent = function,
                            thisReceiver = thisReceiver,
                            rawValueExpr = valueExpr,
                            binding = binding,
                            coerceMethod = coerceMethod,
                            context = context,
                        )
                    }
                }
                branches += irBranch(condition, branchBody)
            }
            val errorFunction = context.referenceFunctions(
                CallableId(FqName("kotlin"), Name.identifier("error"))
            ).single()
            branches += irElseBranch(
                irCall(errorFunction).apply {
                    arguments[0] = irString("SettingsEvent 包含未生成的事件类型")
                }
            )
            +irWhen(context.irBuiltIns.unitType, branches)
        }
    }

    private fun emitCoercedUpdateCall(
        builder: IrStatementsBuilder<*>,
        parent: IrDeclarationParent,
        thisReceiver: IrValueParameter,
        rawValueExpr: IrExpression,
        binding: FieldBinding,
        coerceMethod: IrSimpleFunction,
        context: IrPluginContext,
    ) = with(builder) {
        val configGetter = checkNotNull(binding.configProp.getter)
        val coercedVar = irTemporary(
            irCall(coerceMethod.symbol, binding.fieldType).apply {
                dispatchReceiver = getConfigItem(binding.constants, configGetter)
                arguments[1] = rawValueExpr
            },
            nameHint = "coerced",
        )
        val updaterFun = checkNotNull(binding.updaterFun) {
            "找不到 ${binding.modelClass.name} 对应的 @PreferenceUpdater 方法"
        }
        val copyFun = checkNotNull(binding.copyFun) {
            "${binding.modelClass.name} 缺少 copy 方法"
        }
        val modelType = binding.modelClass.defaultType
        val copyParam = copyFun.parameters.first {
            it.kind == IrParameterKind.Regular && it.name == binding.fieldName
        }

        val transformLambda = buildSingleArgLambda(
            parent = parent,
            paramType = modelType,
            returnType = modelType,
            context = context,
        ) { modelParam ->
            +irReturn(
                irCall(copyFun.symbol, modelType).apply {
                    dispatchReceiver = irGet(modelParam)
                    arguments[copyParam] = irGet(coercedVar)
                }
            )
        }
        val transformType = context.irBuiltIns.functionN(1).typeWith(modelType, modelType)

        +irCall(updaterFun.symbol).apply {
            dispatchReceiver = irGet(thisReceiver)
            arguments[1] = IrFunctionExpressionImpl(
                startOffset = 0,
                endOffset = 0,
                type = transformType,
                function = transformLambda,
                origin = IrStatementOrigin.LAMBDA,
            )
        }
    }

    private fun buildSingleArgLambda(
        parent: IrDeclarationParent,
        paramType: IrType,
        returnType: IrType,
        context: IrPluginContext,
        bodyBuilder: IrBlockBodyBuilder.(IrValueParameter) -> Unit,
    ): IrSimpleFunction {
        val lambda = context.irFactory.buildFun {
            startOffset = 0
            endOffset = 0
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
            name = SpecialNames.ANONYMOUS
            visibility = DescriptorVisibilities.LOCAL
            modality = Modality.FINAL
            this.returnType = returnType
        }
        lambda.parent = parent
        val param = lambda.addValueParameter {
            name = Name.identifier("it")
            type = paramType
        }
        lambda.body = DeclarationIrBuilder(context, lambda.symbol).irBlockBody {
            bodyBuilder(param)
        }
        return lambda
    }

    private fun IrBuilderWithScope.getConfigItem(constants: IrClass, getter: IrSimpleFunction) =
        irCall(getter.symbol).apply {
            dispatchReceiver = irGetObjectValue(constants.defaultType, constants.symbol)
        }

    private fun resolveEventIrClass(vmAnnotation: IrAnnotation): IrClass? {
        val expr = findIrAnnotationArg(vmAnnotation, Name.identifier("event")) as? IrClassReference
            ?: return null
        val cls = expr.classType.classOrNull?.owner ?: return null
        return cls.takeIf { it.classId != unitClassId }
    }

    private fun resolveTargetIrClasses(vmAnnotation: IrAnnotation, eventClass: IrClass?): List<IrClass> {
        val direct = extractClassRefArgs(vmAnnotation, Name.identifier("targets"))
        if (direct.isNotEmpty()) return direct.distinct()
        val eventAnnotation = eventClass?.annotations?.firstOrNull {
            it.isAnnotationWithEqualFqName(preferenceEventsId.asSingleFqName())
        } ?: return emptyList()
        return extractClassRefArgs(eventAnnotation, Name.identifier("targets")).distinct()
    }

    private fun extractClassRefArgs(annotation: IrAnnotation, argName: Name): List<IrClass> {
        val expr = findIrAnnotationArg(annotation, argName) ?: return emptyList()
        val refs = when (expr) {
            is IrVararg -> expr.elements.filterIsInstance<IrClassReference>()
            is IrClassReference -> listOf(expr)
            else -> emptyList()
        }
        return refs.mapNotNull { it.classType.classOrNull?.owner }
    }

    private fun resolveBooleanArg(annotation: IrAnnotation, argName: Name, defaultValue: Boolean): Boolean {
        val expr = findIrAnnotationArg(annotation, argName) as? IrConst ?: return defaultValue
        return expr.value as? Boolean ?: defaultValue
    }

    private fun collectSourcesByModel(viewModelClass: IrClass): Map<IrClass, IrProperty> {
        val result = LinkedHashMap<IrClass, IrProperty>()
        for (prop in viewModelClass.properties) {
            if (!prop.hasAnnotation(preferenceSourceId)) continue
            val getter = prop.getter ?: continue
            val simpleType = getter.returnType as? IrSimpleType ?: continue
            val modelClass = simpleType.arguments.singleOrNull()?.typeOrNull?.classOrNull?.owner ?: continue
            result[modelClass] = prop
        }
        return result
    }

    private fun collectUpdatersByModel(viewModelClass: IrClass): Map<IrClass, IrSimpleFunction> {
        val result = LinkedHashMap<IrClass, IrSimpleFunction>()
        for (fn in viewModelClass.functions) {
            if (!fn.hasAnnotation(preferenceUpdaterId)) continue
            val param = fn.parameters.firstOrNull { it.kind == IrParameterKind.Regular } ?: continue
            val simpleType = param.type as? IrSimpleType ?: continue
            val modelClass = simpleType.arguments.firstOrNull()?.typeOrNull?.classOrNull?.owner ?: continue
            result[modelClass] = fn
        }
        return result
    }

    private data class FieldBinding(
        val modelClass: IrClass,
        val fieldName: Name,
        val fieldType: IrType,
        val fieldProp: IrProperty,
        val configProp: IrProperty,
        val constants: IrClass,
        val sourceProp: IrProperty,
        val updaterFun: IrSimpleFunction?,
        val copyFun: IrSimpleFunction?,
    )
}
