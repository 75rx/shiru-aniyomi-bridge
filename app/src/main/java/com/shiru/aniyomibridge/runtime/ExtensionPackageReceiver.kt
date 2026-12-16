package com.shiru.aniyomibridge.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ExtensionPackageReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_PACKAGE_ADDED ||
            action == Intent.ACTION_PACKAGE_REPLACED ||
            action == Intent.ACTION_PACKAGE_REMOVED
        ) {
            val pkgName = intent.data?.schemeSpecificPart
            try {
                Injekt.get<AniyomiExtensionManager>().onPackageChanged(pkgName, action)
            } catch (_: Throwable) {
            }
        }
    }
}
