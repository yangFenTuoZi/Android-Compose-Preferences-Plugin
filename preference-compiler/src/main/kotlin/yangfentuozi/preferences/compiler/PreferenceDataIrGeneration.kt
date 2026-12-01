package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irCallConstructor
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObjectValue
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.file
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.util.properties
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class PreferenceDataIrGeneration : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        moduleFragment.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                element.acceptChildrenVoid(this)
            }

            override fun visitSimpleFunction(declaration: IrSimpleFunction) {
                val origin = declaration.origin as? IrDeclarationOrigin.GeneratedByPlugin
                if (origin?.pluginKey == PreferenceDataKey) {
                    generateBody(declaration, pluginContext)
                }
                super.visitSimpleFunction(declaration)
            }
        })
    }

    private fun generateBody(function: IrSimpleFunction, context: IrPluginContext) {
        val reading = function.name == readName
        val model = (function.parent as IrClass).parent as IrClass
        val constructor = checkNotNull(model.primaryConstructor)
        val sourceFile = model.file
        val finder = context.finderForSource(sourceFile)
        val constants = resolvePreferenceConstants(model)
        val configItem = checkNotNull(finder.findClass(configItemId)).owner
        val modelProperties = model.properties.associateBy { it.name }
        val configProperties = constants.properties.associateBy { it.name }
        val parameters = function.parameters.filter { it.kind == IrParameterKind.Regular }
        val method = configItem.functions.single { it.name == function.name }
        val fields = constructor.parameters.filter { it.kind == IrParameterKind.Regular }.map { field ->
            val itemName = field.name
            val property = checkNotNull(configProperties[itemName]) {
                "找不到配置项 ${constants.name}.$itemName"
            }
            context.recordLookup(property, sourceFile)
            field to checkNotNull(property.getter)
        }

        function.body = DeclarationIrBuilder(context, function.symbol).irBlockBody {
            if (reading) {
                val result = irCallConstructor(constructor.symbol, emptyList())
                for ((field, configGetter) in fields) {
                    result.arguments[field] = irCall(method.symbol, field.type).apply {
                        dispatchReceiver = getConfigItem(constants, configGetter)
                        arguments[1] = irGet(parameters[0])
                    }
                }
                +irReturn(result)
            } else {
                for ((field, configGetter) in fields) {
                    val fieldGetter = checkNotNull(modelProperties[field.name]?.getter)
                    +irCall(method.symbol).apply {
                        dispatchReceiver = getConfigItem(constants, configGetter)
                        arguments[1] = irGet(parameters[0])
                        arguments[2] = irCall(fieldGetter.symbol).apply {
                            dispatchReceiver = irGet(parameters[1])
                        }
                    }
                }
            }
        }
    }

    private fun IrBuilderWithScope.getConfigItem(constants: IrClass, getter: IrSimpleFunction): IrCall =
        irCall(getter.symbol).apply {
            dispatchReceiver = irGetObjectValue(constants.defaultType, constants.symbol)
        }
}
