package org.apkesu.app.zygote.hook

import android.content.pm.PackageInstaller
import android.content.pm.ParceledListSlice
import android.os.Binder
import icu.nullptr.hidemyapplist.common.Constants
import icu.nullptr.hidemyapplist.common.Constants.VENDING_PACKAGE_NAME
import org.apkesu.app.zygote.util.Logcat.logD
import org.apkesu.app.zygote.util.ZLUtils.getArgument
import org.apkesu.app.zygote.util.ZygoteConstants.PACKAGE_INSTALLER_SERVICE_CLASS
import java.lang.reflect.Constructor

open class InstallerHookTarget29 : InstallerHookTargetBase() {
    override val TAG = "InstallerHookTarget29"

    // not required until SDK 30
    override val packageInstallSourceInfoConstructor: Constructor<*>? = null
    override val fakeSystemPackageInstallSourceInfo: Any? = null
    override fun fakeUserPackageInstallSourceInfo(caller: String, callingUserId: Int): Any? = null

    override fun load() {
        super.load()

        hooker.apply {
            hookBefore(
                pms.javaClass.name,
                "getInstallerPackageName",
            ) { methodName, frame, hookData ->
                applyInstallerHiding(
                    methodName,
                    Binder.getCallingUid(),
                    { frame.getArgument(1) as? String },
                ) { _, _, ret ->
                    when (ret) {
                        Constants.FAKE_INSTALLATION_SOURCE_USER -> hookData.result = VENDING_PACKAGE_NAME
                        Constants.FAKE_INSTALLATION_SOURCE_SYSTEM -> hookData.result = null
                    }
                }
            }

            hookAfter(
                PACKAGE_INSTALLER_SERVICE_CLASS,
                "getAllSessions",
            ) { methodName, _, hookData ->
                val caller = getPackagesForUidLocal().firstOrNull {
                    service.isHookEnabled(it)
                } ?: return@hookAfter

                @Suppress("UNCHECKED_CAST")
                val session = hookData.result as? ParceledListSlice<PackageInstaller.SessionInfo> ?: return@hookAfter
                val filtered = session.list.filterNot {
                    service.shouldHideMultiple(caller,
                        it.appPackageName, it.installerPackageName)
                }

                val filterCount = session.list.size - filtered.size
                if (filterCount > 0) {
                    logD(TAG) { "@$methodName: $filterCount entries hidden from $caller" }
                    hookData.result = ParceledListSlice(filtered)
                    service.increasePMFilterCount(caller, filterCount)
                }
            }
        }
    }
}
