package com.labteto.dshmobile.desktop

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import com.labteto.dshmobile.core.wire.WireJson
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * Hilt's replacement on the desktop: one process-wide object graph and one ViewModel factory.
 *
 * It works off what the app's classes already declare — the `@Inject` constructor and the
 * `@ApplicationContext` parameter annotation — so the data layer and the ViewModels compile and run
 * unchanged. The `javax.inject` / `dagger.hilt` annotations under desktop/src/main/kotlin are the
 * compile-time stand-ins this reads at runtime.
 *
 * Deliberately boring: constructor injection by reflection, one shared singleton per type, and no
 * generated code. The graph is small enough (about a dozen types) that anything cleverer would be
 * harder to debug than to write.
 */
object DesktopGraph {

    private val context: Context = object : Context() {}

    private val dataStore: DataStore<Preferences> by lazy {
        DesktopPreferencesStore(File(DesktopRuntime.appDataDir, "dsh_mobile.preferences"))
    }

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .addInterceptor(DesktopRuntime.networkLogger())
            .build()
    }

    private val json: Json get() = WireJson

    private val singletons = ConcurrentHashMap<Class<*>, Any>()
    private val graphLock = Any()

    /** The graph's Application context, also what `@ApplicationContext` parameters receive. */
    fun appContext(): Context = context

    fun preferencesStore(): DataStore<Preferences> = dataStore

    fun <T : Any> get(type: Class<T>): T {
        boundImplementation(type)?.let { impl -> return type.cast(get(impl)) }
        singletons[type]?.let { return type.cast(it) }
        return synchronized(graphLock) {
            singletons[type]?.let { return@synchronized type.cast(it) }
            val created = instantiate(type)
            singletons[type] = created
            type.cast(created)
        }
    }

    /** Returns an already-created singleton without lazily instantiating it (for shutdown hooks). */
    fun <T : Any> getIfCreated(type: Class<T>): T? = singletons[type]?.let(type::cast)

    /** Serves the app's `@EntryPoint` interfaces: each method returns its declared singleton type. */
    fun <T : Any> entryPoint(entryPoint: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return Proxy.newProxyInstance(entryPoint.classLoader, arrayOf(entryPoint)) { _, method, _ ->
            get(method.returnType)
        } as T
    }

    val viewModelFactory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T {
            @Suppress("UNCHECKED_CAST")
            return instantiate(modelClass.java) as T
        }
    }

    private fun instantiate(type: Class<*>): Any {
        val constructors = type.declaredConstructors.filter { !it.isSynthetic }
        val constructor = constructors.firstOrNull { ctor ->
            ctor.annotations.any { it.annotationClass.qualifiedName == "javax.inject.Inject" }
        } ?: constructors.maxByOrNull { it.parameterCount }
            ?: type.getDeclaredConstructor()
        constructor.isAccessible = true
        val arguments = constructor.parameterTypes.mapIndexed { index, parameterType ->
            val wantsApplicationContext = constructor.parameterAnnotations.getOrNull(index)
                ?.any { it.annotationClass.qualifiedName == "dagger.hilt.android.qualifiers.ApplicationContext" }
                ?: false
            resolve(parameterType, wantsApplicationContext)
        }
        return constructor.newInstance(*arguments.toTypedArray())
    }

    private fun resolve(type: Class<*>?, wantsApplicationContext: Boolean): Any? = when {
        type == null -> null
        wantsApplicationContext -> context
        type == Context::class.java -> context
        type == DataStore::class.java -> dataStore
        type == OkHttpClient::class.java -> okHttpClient
        type == Json::class.java -> json
        type == com.labteto.dshmobile.data.StorePlatform::class.java -> com.labteto.dshmobile.di.AndroidStorePlatform(context)
        else -> get(type)
    }

    private fun boundImplementation(type: Class<*>): Class<*>? = when (type) {
        com.labteto.dshmobile.connection.HarnessConnection::class.java -> com.labteto.dshmobile.connection.ConnectionManager::class.java
        com.labteto.dshmobile.data.LastSessionStore::class.java -> com.labteto.dshmobile.connection.HostsStore::class.java
        com.labteto.dshmobile.ui.screens.connect.BuiltInHarness::class.java -> com.labteto.dshmobile.runtime.BuiltInHarnessHost::class.java
        com.labteto.dshmobile.update.UpdateFeedSource::class.java -> com.labteto.dshmobile.update.DefaultUpdateFeedSource::class.java
        com.labteto.dshmobile.update.UpdaterPrefs::class.java -> com.labteto.dshmobile.update.DesktopUpdaterPrefs::class.java
        com.labteto.dshmobile.distribution.BackgroundChecks::class.java -> com.labteto.dshmobile.update.BackgroundUpdateCheck::class.java
        else -> null
    }
}
