package yangfentuozi.preferences.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.expressions.IrAnnotation
import org.jetbrains.kotlin.ir.expressions.IrClassReference
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.isAnnotationWithEqualFqName
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.name.Name

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun resolvePreferenceConstants(model: IrClass): IrClass {
    val annotation = checkNotNull(model.annotations.firstOrNull {
        it.isAnnotationWithEqualFqName(preferenceDataId.asSingleFqName())
    }) { "配置类 ${model.name} 缺少 @PreferenceData" }
    val reference = findIrAnnotationArg(annotation, constantsArgName) as? IrClassReference
    val constants = checkNotNull(reference?.classType?.classOrNull?.owner) {
        "无法解析配置类 ${model.name} 的 @PreferenceData.constants"
    }
    check(constants.kind == ClassKind.OBJECT) { "@PreferenceData.constants 必须指向 object" }
    return constants
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun findIrAnnotationArg(annotation: IrAnnotation, argName: Name): IrExpression? {
    annotation.argumentMapping[argName]?.let { return it }
    val ctor = annotation.classSymbol.owner.primaryConstructor ?: return null
    val regularParams = ctor.parameters.filter { it.kind == IrParameterKind.Regular }
    val paramIndex = regularParams.indexOfFirst { it.name == argName }
    if (paramIndex < 0) return null
    return annotation.arguments.getOrNull(regularParams[paramIndex].indexInParameters)
}
