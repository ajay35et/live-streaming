package com.zerolag.livestudio.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

fun getStartupNormalRuntimePermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> = buildList {
    add(Manifest.permission.CAMERA)
    add(Manifest.permission.RECORD_AUDIO)
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

fun getMissingStartupRuntimePermissions(
    context: Context,
    sdkInt: Int = Build.VERSION.SDK_INT
): Array<String> {
    return getStartupNormalRuntimePermissions(sdkInt).filter { permission ->
        ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
    }.toTypedArray()
}
