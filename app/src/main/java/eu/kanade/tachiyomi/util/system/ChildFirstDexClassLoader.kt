package eu.kanade.tachiyomi.util.system

import dalvik.system.BaseDexClassLoader
import dalvik.system.DexClassLoader
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.util.Enumeration

/**
 * Child-first DexClassLoader matching Aniyomi extension classloading semantics while delegating
 * shared host runtime packages (Kotlin, OkHttp, Injekt, Aniyomi APIs, AndroidX Preferences)
 * to the parent classloader to avoid ClassCastException / NoClassDefFoundError.
 */
class ChildFirstDexClassLoader(
    dexPath: String,
    optimizedDirectory: String?,
    librarySearchPath: String?,
    parent: ClassLoader,
) : DexClassLoader(dexPath, optimizedDirectory, librarySearchPath, parent) {

    private val systemClassLoader: ClassLoader? = getSystemClassLoader()

    internal fun shouldDelegateToParent(name: String): Boolean {
        return name.startsWith("kotlin.") ||
            name.startsWith("kotlinx.") ||
            name.startsWith("eu.kanade.tachiyomi.animesource.") ||
            name.startsWith("eu.kanade.tachiyomi.source.") ||
            name.startsWith("eu.kanade.tachiyomi.network.") ||
            name.startsWith("eu.kanade.tachiyomi.util.") ||
            name == "eu.kanade.tachiyomi.AppInfo" ||
            name == "eu.kanade.tachiyomi.PreferenceScreen" ||
            name.startsWith("uy.kohesive.injekt.") ||
            name.startsWith("okhttp3.") ||
            name.startsWith("okio.") ||
            name.startsWith("org.jsoup.") ||
            name.startsWith("rx.") ||
            name.startsWith("fi.iki.elonen.") ||
            name.startsWith("androidx.preference.") ||
            name.startsWith("android.") ||
            name.startsWith("java.") ||
            name.startsWith("javax.")
    }

    override fun loadClass(name: String?, resolve: Boolean): Class<*> {
        var c = findLoadedClass(name)

        if (c == null && name != null && shouldDelegateToParent(name)) {
            try {
                c = parent.loadClass(name)
            } catch (_: ClassNotFoundException) {
            }
        }

        if (c == null && systemClassLoader != null) {
            try {
                c = systemClassLoader.loadClass(name)
            } catch (_: ClassNotFoundException) {
            }
        }

        if (c == null) {
            try {
                c = findClass(name)
            } catch (_: ClassNotFoundException) {
            }
        }

        if (c == null) {
            c = parent.loadClass(name)
        }

        if (resolve) {
            resolveClass(c)
        }
        return c
    }

    override fun findLibrary(name: String?): String? {
        return super.findLibrary(name)
            ?: (parent as? BaseDexClassLoader)?.findLibrary(name)
    }

    override fun getResource(name: String?): URL? {
        return systemClassLoader?.getResource(name)
            ?: findResource(name)
            ?: super.getResource(name)
    }

    override fun getResources(name: String?): Enumeration<URL> {
        val systemUrls = systemClassLoader?.getResources(name)
        val localUrls = findResources(name)
        val parentUrls = parent?.getResources(name)
        val urls = buildList {
            while (systemUrls?.hasMoreElements() == true) add(systemUrls.nextElement())
            while (localUrls?.hasMoreElements() == true) add(localUrls.nextElement())
            while (parentUrls?.hasMoreElements() == true) add(parentUrls.nextElement())
        }
        return object : Enumeration<URL> {
            val iterator = urls.iterator()
            override fun hasMoreElements() = iterator.hasNext()
            override fun nextElement() = iterator.next()
        }
    }

    override fun getResourceAsStream(name: String?): InputStream? {
        return try {
            getResource(name)?.openStream()
        } catch (_: IOException) {
            null
        }
    }
}
