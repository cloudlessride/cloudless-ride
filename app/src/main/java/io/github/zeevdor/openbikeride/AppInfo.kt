package io.github.zeevdor.openbikeride

import android.content.Context

object AppInfo {
    fun version(ctx: Context): String = try {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "v${p.versionName} (${p.longVersionCode})"
    } catch (_: Exception) { "v?" }
}
