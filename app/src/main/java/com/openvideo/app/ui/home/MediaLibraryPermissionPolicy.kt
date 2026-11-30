package com.openvideo.app.ui.home

import android.Manifest
import android.os.Build

object MediaLibraryPermissionPolicy {

    fun hasReadAccess(
        isPermissionGranted: (String) -> Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean = requiredPermissions(sdkInt).any(isPermissionGranted)

    fun fullReadPermission(sdkInt: Int = Build.VERSION.SDK_INT): String =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun requiredPermissions(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> =
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            arrayOf(fullReadPermission(sdkInt), Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else {
            arrayOf(fullReadPermission(sdkInt))
        }
}
