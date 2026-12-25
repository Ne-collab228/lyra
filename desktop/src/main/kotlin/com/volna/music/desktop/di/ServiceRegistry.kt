package com.volna.music.desktop.di

import androidx.compose.runtime.compositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import java.lang.reflect.Constructor
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass

/**
 * Замена Hilt: небольшой реестр с внедрением через конструктор.
 *  - [bind] задаёт интерфейс/класс явно (создаётся лениво, один раз);
 *  - остальное создаётся по конструктору с `@Inject` (общий код Android-приложения уже размечен), параметры берутся из реестра;
 *  - классы с `@Singleton` кэшируются, ViewModel — нет (их хранит ViewModelStore окна).
 * Квалификаторы не различаются (в desktop один CoroutineScope приложения), циклы зависимостей — ошибка с понятной цепочкой.
 */
class ServiceRegistry {
    private val bindings = ConcurrentHashMap<Class<*>, () -> Any>()
    private val singletons = ConcurrentHashMap<Class<*>, Any>()
    private val creating = ThreadLocal.withInitial { ArrayList<Class<*>>() }

    inline fun <reified T : Any> bind(noinline provider: () -> T) = bind(T::class.java, provider)

    fun <T : Any> bind(cls: Class<T>, provider: () -> T) {
        bindings[cls] = provider
        singletons.remove(cls)
    }

    inline fun <reified T : Any> get(): T = get(T::class.java)

    @Suppress("UNCHECKED_CAST")
    @Synchronized
    fun <T : Any> get(cls: Class<T>): T {
        singletons[cls]?.let { return it as T }
        val chain = creating.get()
        check(cls !in chain) { "Циклическая зависимость: " + (chain + cls).joinToString(" -> ") { it.simpleName } }
        chain.add(cls)
        try {
            val provider = bindings[cls]
            if (provider != null) return singletons.getOrPut(cls) { provider() } as T
            val ctor = injectConstructor(cls) ?: error("Нет привязки для ${cls.name} (нужен bind() или конструктор с @Inject)")
            val instance = ctor.newInstance(*ctor.parameterTypes.map { get(it) }.toTypedArray()) as T
            if (cls.isAnnotationPresent(Singleton::class.java)) singletons[cls] = instance
            return instance
        } finally {
            chain.removeAt(chain.size - 1)
        }
    }

    private fun <T> injectConstructor(cls: Class<T>): Constructor<*>? =
        cls.declaredConstructors.firstOrNull { it.isAnnotationPresent(Inject::class.java) }?.also { it.isAccessible = true }

    fun viewModelFactory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T = get(modelClass.java) as T
    }
}

val LocalServiceRegistry = compositionLocalOf<ServiceRegistry> { error("ServiceRegistry не предоставлен (см. DesktopApp)") }
