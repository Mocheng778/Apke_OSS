package icu.nullptr.hidemyapplist.ui.util

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.res.Resources
import android.util.TypedValue
import kotlinx.coroutines.flow.MutableSharedFlow
import org.apkesu.app.BuildConfig
import org.apkesu.app.R

fun Boolean.enabledString(resources: Resources, lower: Boolean = false): String {
    val returnedStr = if (this) resources.getString(R.string.enabled)
    else resources.getString(R.string.disabled)

    return if (lower) returnedStr.lowercase() else returnedStr
}

fun ActivityInfo.asComponentName() = ComponentName(packageName, name)

fun <T> MutableSharedFlow<T>.get() = replayCache.first()

inline val Int.dpToPx: Float
    get() = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        this.toFloat(),
        Resources.getSystem().displayMetrics
    )

// 正式版版本号形如 v1.3.3；带 -分支 / +本地改动 / commit 后缀的才视为测试构建
private val stableVersionNameRegex = Regex("^v\\d+\\.\\d+(?:\\.\\d+)?$")

val isTestBuild get() = !stableVersionNameRegex.matches(BuildConfig.VERSION_NAME)
