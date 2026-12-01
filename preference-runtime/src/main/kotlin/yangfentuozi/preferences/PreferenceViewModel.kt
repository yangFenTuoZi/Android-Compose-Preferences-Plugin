package yangfentuozi.preferences

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

/**
 * 声明由编译器插件为目标接口生成各配置字段对应的变更事件类。
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class PreferenceEvents(vararg val targets: KClass<*>)

/**
 * 声明由编译器插件为 ViewModel 生成字段级 [StateFlow]、单字段更新方法以及 `onEvent` 分发入口。
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class PreferenceViewModel(
    vararg val targets: KClass<*>,
    val event: KClass<*> = Unit::class,
    val generateUpdaters: Boolean = true
)

/**
 * 标记配置源属性（类型须为 `StateFlow<Model>`），用于派生字段级 [StateFlow]。
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class PreferenceSource

/**
 * 标记配置更新方法（签名须为 `(transform: (Model) -> Model) -> Unit`），用于生成单字段更新与事件分发。
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class PreferenceUpdater

/**
 * 按字段名缓存由源 [StateFlow] 同步投影出的派生 [StateFlow]，避免为全部配置字段常驻协程。
 */
class PreferenceDerivedFlows {
    private val flows = ConcurrentHashMap<String, StateFlow<*>>()

    @Suppress("UNCHECKED_CAST")
    fun <T, R> getOrCreate(
        key: String,
        source: StateFlow<T>,
        selector: (T) -> R
    ): StateFlow<R> = flows.computeIfAbsent(key) {
        DerivedStateFlow(source, selector)
    } as StateFlow<R>
}

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class DerivedStateFlow<T, R>(
    private val source: StateFlow<T>,
    private val selector: (T) -> R
) : StateFlow<R> {
    override val replayCache: List<R>
        get() = listOf(value)

    override val value: R
        get() = selector(source.value)

    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        var hasValue = false
        var lastValue: Any? = null
        return source.collect(
            object : FlowCollector<T> {
                override suspend fun emit(value: T) {
                    val mapped = selector(value)
                    if (!hasValue || mapped != lastValue) {
                        hasValue = true
                        lastValue = mapped
                        collector.emit(mapped)
                    }
                }
            }
        )
    }
}
