package com.custom.eado.cockpit

import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object AppUpdater {

    fun checkForUpdates(
        context: Context,
        versionJsonUrl: String,
        silentIfUpToDate: Boolean = true
    ) {
        Thread {
            try {
                val url = URL(versionJsonUrl)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                }

                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    conn.disconnect()
                    return@Thread
                }

                val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                val remoteVersionCode = json.optInt("versionCode", -1)
                val remoteVersionName = json.optString("versionName", "")
                val apkUrl = json.optString("apkUrl", "")
                val notes = json.optString("releaseNotes", "")

                val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        context.packageName,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(context.packageName, 0)
                }

                val currentVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    packageInfo.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    packageInfo.versionCode
                }

                if (remoteVersionCode > currentVersionCode && apkUrl.isNotBlank()) {
                    val activity = context as? android.app.Activity ?: return@Thread
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            showUpdateDialog(activity, remoteVersionName, notes, apkUrl)
                        }
                    }
                } else if (!silentIfUpToDate) {
                    val activity = context as? android.app.Activity ?: return@Thread
                    activity.runOnUiThread {
                        Toast.makeText(context, "التطبيق محدث لأحدث إصدار", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun showUpdateDialog(
        context: Context,
        versionName: String,
        notes: String,
        apkUrl: String
    ) {
        val message = buildString {
            append("يتوفر إصدار جديد ($versionName).")
            if (notes.isNotBlank()) {
                append("\n\n$notes")
            }
            append("\n\nهل تريد تحميل التحديث الآن؟")
        }

        AlertDialog.Builder(context)
            .setTitle("تحديث متوفر للتطبيق")
            .setMessage(message)
            .setPositiveButton("تحميل التحديث") { _, _ ->
                startApkDownload(context, apkUrl, versionName)
            }
            .setNegativeButton("لاحقاً", null)
            .show()
    }

    private fun startApkDownload(context: Context, apkUrl: String, versionName: String) {
        try {
            val request = DownloadManager.Request(Uri.parse(apkUrl))
                .setTitle("تحديث التطبيق $versionName")
                .setDescription("جاري تحميل ملف التحديث...")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "EadoCockpit-$versionName.apk"
                )
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)

            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(context, "بدأ تحميل التحديث في مجلد التنزيلات", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(context, "تعذر بدء التحميل: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
