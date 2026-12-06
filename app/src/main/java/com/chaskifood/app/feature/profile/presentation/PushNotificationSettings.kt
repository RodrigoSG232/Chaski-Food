package com.chaskifood.app.feature.profile.presentation

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.chaskifood.app.core.notifications.NotificationCoordinator

internal fun pushNotificationSettingsSummary(context: Context): String {
    val permissionGranted = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (!permissionGranted || !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
        return "Bloqueadas en este teléfono. Toca para habilitarlas."
    }
    if (Build.VERSION.SDK_INT >= 26) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val blockedCategory = listOf(NotificationCoordinator.CHANNEL, NotificationCoordinator.BUYER_CHANNEL)
            .any { manager.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE }
        if (blockedCategory) return "Hay categorías de pedidos desactivadas. Toca para configurarlas."
    }
    return "Permitidas en este teléfono. Toca para configurarlas."
}

internal fun openPushNotificationSettings(context: Context) {
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    val notifications = if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName) else details
    for (intent in listOf(notifications, details).distinct()) {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // Older or customized Android versions can still open the application's details.
        } catch (_: SecurityException) {
            // A device policy may restrict the notification settings activity; try app details.
        }
    }
    Toast.makeText(context.applicationContext,
        "No pudimos abrir los ajustes. Busca Chaski Food en los ajustes de aplicaciones.", Toast.LENGTH_LONG).show()
}
