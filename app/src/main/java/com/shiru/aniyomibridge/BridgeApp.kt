package com.shiru.aniyomibridge

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import com.shiru.aniyomibridge.runtime.AniyomiExtensionManager
import com.shiru.aniyomibridge.runtime.BridgeLogger
import com.shiru.aniyomibridge.runtime.BridgePreferences
import com.shiru.aniyomibridge.runtime.ExtensionPackageReceiver
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.BridgeActivityTracker
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get
import java.lang.ref.WeakReference

class BridgeApp : Application() {

    private var packageReceiver: ExtensionPackageReceiver? = null

    override fun onCreate() {
        super.onCreate()
        NetworkHelper.initUserAgent(this)

        Injekt.addSingletonFactory<Application> { this }
        Injekt.addSingletonFactory { NetworkHelper(this) }
        Injekt.addSingletonFactory<OkHttpClient> { Injekt.get<NetworkHelper>().client }
        Injekt.addSingletonFactory {
            Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }
        }
        Injekt.addSingletonFactory { BridgePreferences(this) }
        Injekt.addSingletonFactory {
            AniyomiExtensionManager(this, Injekt.get())
        }

        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    BridgeActivityTracker.currentActivity = WeakReference(activity)
                }

                override fun onActivityStarted(activity: Activity) {}
                override fun onActivityResumed(activity: Activity) {
                    BridgeActivityTracker.currentActivity = WeakReference(activity)
                }

                override fun onActivityPaused(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: Activity) {
                    if (BridgeActivityTracker.currentActivity?.get() === activity) {
                        BridgeActivityTracker.currentActivity = null
                    }
                }
            },
        )

        val receiver = ExtensionPackageReceiver()
        packageReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }

        BridgeLogger.info("BridgeApp", "Aniyomi runtime initialized")
        Injekt.get<AniyomiExtensionManager>().scanExtensionsAsync()
    }
}
