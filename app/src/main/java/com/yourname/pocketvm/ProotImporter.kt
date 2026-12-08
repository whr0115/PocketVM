package com.yourname.pocketvm

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * 兼容旧调用的薄封装；实际逻辑已统一到 ProotInstaller（整包处理，含 loader）。
 */
object ProotImporter {

    const val REQUEST_CODE = ProotInstaller.REQUEST_CODE

    fun target(ctx: Context): File = ProotInstaller.prootBin(ctx)

    fun isPresent(ctx: Context): Boolean = ProotInstaller.isInstalled(ctx)

    fun importFrom(ctx: Context, uri: Uri): Result<String> = ProotInstaller.importUri(ctx, uri)
}
