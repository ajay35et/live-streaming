package com.zerolag.livestudio.update

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val sha256: String,
    val apkUrl: String,
    val notes: String
)
