package org.apkesu.app.zygote.hook

import android.content.SyncAdapterType
import org.apkesu.app.zygote.util.Logcat.logD
import org.apkesu.app.zygote.util.ZLUtils.callMethod
import org.apkesu.app.zygote.util.ZygoteConstants.SYNC_MANAGER_CLASS

class SyncManagerHook : IFrameworkHook {
    override val TAG = "SyncManagerHook"

    override fun load() {
        hooker.apply {
            hookAfter(
                SYNC_MANAGER_CLASS,
                "getSyncAdapterTypes",
            ) { methodName, _, hookData ->
                val caller = getPackagesForUidLocal().firstOrNull {
                    service.isHookEnabled(it)
                } ?: return@hookAfter

                @Suppress("UNCHECKED_CAST")
                val result = hookData.result as? Array<SyncAdapterType> ?: return@hookAfter

                val filtered = result.filterNot {
                    val packageName = callMethod(it, "getPackageName") as? String
                    service.shouldHide(caller, packageName)
                }

                val filterCount = result.size - filtered.size
                if (filterCount > 0) {
                    hookData.result = filtered.toTypedArray()
                    logD(TAG) { "@$methodName: $filterCount entries hidden from $caller" }
                    service.increasePMFilterCount(caller, filterCount)
                }
            }
        }
    }
}
