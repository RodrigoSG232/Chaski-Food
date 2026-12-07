package com.chaskifood.app.feature.profile.presentation

import com.chaskifood.app.core.navigation.LocalProtectedAction

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.tooling.preview.Preview
import com.chaskifood.app.core.navigation.LocalNavigationAccess
import com.chaskifood.app.core.access.domain.*
import com.chaskifood.app.feature.auth.domain.AuthUser
import com.chaskifood.app.feature.profile.domain.AccountDeletionResource
import com.chaskifood.app.ui.theme.ChaskiTheme
import com.chaskifood.app.R
import com.chaskifood.app.ui.theme.ChaskiAdminAccent
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens
import com.chaskifood.app.ui.theme.ChaskiError
import com.chaskifood.app.ui.theme.ChaskiTextDisabled
import com.chaskifood.app.ui.theme.ChaskiTextMuted
import com.chaskifood.app.ui.theme.ChaskiTextPrimary

@Composable
fun AccountScreen(
    onOpenProfileInfo: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenLocations: () -> Unit,
    onRecoverPurchase: () -> Unit = {},
    onOpenMyPurchases: () -> Unit = {},
    bottomContentPadding: Dp = 0.dp,
    onOpenBusiness: () -> Unit = {},
    onOpenStoreOperations: () -> Unit = {},
    onOpenManageCatalog: () -> Unit = {},
    onOpenStoreProductConfiguration: () -> Unit = {},
    onOpenAdminReview: () -> Unit = {},
    onOpenAdminSupervision: () -> Unit = {},
    onOpenAdminAuditLog: () -> Unit = {},
    onOpenAdminPickupIncidents: () -> Unit = {},
    onOpenAdminCollectionReviews: () -> Unit = {},
    onOpenAdminOrderIncidents: () -> Unit = {},
    onOpenAdminAccessConflicts: () -> Unit = {},
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ProfileViewModel = hiltViewModel(),
    verificationModel: com.chaskifood.app.feature.auth.presentation.EmailVerificationViewModel = hiltViewModel(),
) {
    val authorize = LocalProtectedAction.current
    val verification by verificationModel.uiState.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    var pushNotificationsSummary by androidx.compose.runtime.remember(context) {
        androidx.compose.runtime.mutableStateOf(pushNotificationSettingsSummary(context))
    }
    LifecycleResumeEffect(context) {
        pushNotificationsSummary = pushNotificationSettingsSummary(context)
        onPauseOrDispose { }
    }
    val openAccountDeletion = {
        context.startActivity(
            android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(AccountDeletionResource.URL),
            ),
        )
    }

    val access = LocalNavigationAccess.current
    val observed = access?.states?.collectAsStateWithLifecycle()?.value
    val resolved = access?.current()?.takeIf { it.origin == observed?.origin }?.resolution as? AccessResolution.Resolved
    var unsent by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf<Int?>(null) }
    unsent?.let { count ->
        UnsentRatingsDialog(count, onDismiss = { unsent = null }) {
            unsent = null
            authorize { viewModel.signOut { protected -> ProfileViewModel.warnIfUnprotected(context, protected); onSignOut() } }
        }
    }
    AccountContent(currentUser, if (access == null) currentUser?.isAdmin == true else resolved?.identity?.isAdmin == true,
        resolved?.experience ?: CommercialExperience.CLIENT,
        onOpenProfileInfo, onOpenSecurity, onOpenLocations,
        onOpenBusiness, onOpenStoreOperations, onOpenManageCatalog, onOpenStoreProductConfiguration,
        onOpenAdminReview, onOpenAdminSupervision, onOpenAdminAuditLog,
        { authorize { viewModel.checkBeforeSignOut(warn = { unsent = it }) {
            viewModel.signOut { protected -> ProfileViewModel.warnIfUnprotected(context, protected); onSignOut() } } } },
        modifier, onRecoverPurchase, onOpenMyPurchases, onOpenAdminPickupIncidents, onOpenAdminCollectionReviews,
        onOpenAdminOrderIncidents = onOpenAdminOrderIncidents, bottomContentPadding = bottomContentPadding,
        onOpenAdminAccessConflicts = onOpenAdminAccessConflicts,
        pushNotificationsSummary = pushNotificationsSummary,
        onOpenPushNotificationSettings = { openPushNotificationSettings(context) },
        onOpenAccountDeletion = openAccountDeletion,
        verification = verification, onResendVerification = verificationModel::resend, onConfirmVerified = verificationModel::confirmVerified)
}

@Composable
internal fun AccountContent(
    currentUser: AuthUser? = null,
    verifiedAdmin: Boolean = false,
    experience: CommercialExperience = CommercialExperience.CLIENT,
    onOpenProfileInfo: () -> Unit = {}, onOpenSecurity: () -> Unit = {},
    onOpenLocations: () -> Unit = {},
    onOpenBusiness: () -> Unit = {}, onOpenStoreOperations: () -> Unit = {},
    onOpenManageCatalog: () -> Unit = {}, onOpenStoreProductConfiguration: () -> Unit = {},
    onOpenAdminReview: () -> Unit = {}, onOpenAdminSupervision: () -> Unit = {}, onOpenAdminAuditLog: () -> Unit = {},
    onSignOut: () -> Unit = {}, modifier: Modifier = Modifier,
    onRecoverPurchase: () -> Unit = {},
    onOpenMyPurchases: () -> Unit = {},
    onOpenAdminPickupIncidents: () -> Unit = {},
    onOpenAdminCollectionReviews: () -> Unit = {},
    onOpenAdminOrderIncidents: () -> Unit = {},
    onOpenAdminAccessConflicts: () -> Unit = {},
    onOpenAccountDeletion: () -> Unit = {},
    verification: com.chaskifood.app.feature.auth.presentation.EmailVerificationUiState? = null,
    onResendVerification: () -> Unit = {},
    onConfirmVerified: () -> Unit = {},
    bottomContentPadding: Dp = 0.dp,
    pushNotificationsSummary: String = "Configura los avisos de tus pedidos en este teléfono.",
    onOpenPushNotificationSettings: () -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ChaskiBackground)
            .verticalScroll(rememberScrollState())
            .padding(start = ChaskiDimens.ScreenPadding, end = ChaskiDimens.ScreenPadding, bottom = bottomContentPadding),
    ) {
        Spacer(Modifier.height(ChaskiDimens.SpacingLg))

        Text(
            text = stringResource(R.string.account_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = ChaskiTextPrimary,
        )

        Spacer(Modifier.height(ChaskiDimens.SpacingXs))

        Text(
            text = stringResource(R.string.account_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = ChaskiTextMuted,
            lineHeight = 20.sp,
        )

        Spacer(Modifier.height(ChaskiDimens.SpacingXl))

        // SECCIÓN PERFIL
        SectionHeader(title = stringResource(R.string.section_profile))
        // HU34 (Pencil NREZQ «Cuenta · estado del correo»): only accounts with an unverified email see this block.
        if (currentUser != null && !currentUser.email.isNullOrBlank() && !currentUser.emailVerified && verification?.verified != true) {
            Text("Tu correo aún no está verificado. Verifícalo para recibir los accesos comerciales que te asignen.",
                style = MaterialTheme.typography.bodySmall, color = ChaskiTextMuted)
            verification?.message?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (verification.error) MaterialTheme.colorScheme.error else ChaskiTextMuted) }
            androidx.compose.foundation.layout.Row {
                androidx.compose.material3.TextButton(onClick = onResendVerification, enabled = verification?.busy != true) { Text("Reenviar verificación") }
                androidx.compose.material3.TextButton(onClick = onConfirmVerified, enabled = verification?.busy != true) { Text("Ya verifiqué") }
            }
        }

        AccountMenuItem(
            icon = Icons.Filled.Person,
            title = stringResource(R.string.profile_info_title),
            subtitle = currentUser?.displayName ?: stringResource(R.string.profile_info_subtitle),
            onClick = onOpenProfileInfo,
        )

        AccountMenuItem(icon = Icons.Filled.History, title = "Recuperar compra pendiente",
            subtitle = "Consultar el resultado de una confirmación anterior", onClick = onRecoverPurchase)

        // HU17 (DEC-HU34-01/07): el cliente usa la pestaña Pedidos; las cuentas comerciales consultan aquí sus compras propias.
        if (experience != CommercialExperience.CLIENT) {
            AccountMenuItem(icon = Icons.AutoMirrored.Filled.ReceiptLong, title = "Mis compras",
                subtitle = "Consulta tus pedidos personales", onClick = onOpenMyPurchases)
        }

        if (experience == CommercialExperience.CLIENT) {
            AccountMenuItem(
                icon = Icons.Filled.Store,
                title = stringResource(R.string.business_register_title),
                subtitle = stringResource(R.string.business_register_subtitle),
                onClick = onOpenBusiness,
            )
        } else {
            SectionHeader(if (experience == CommercialExperience.OWNER) "MI NEGOCIO" else "MIS LOCALES")
            Text("Gestiona tus funciones comerciales desde la primera pestaña. Aquí conservas tus opciones personales.",
                style = MaterialTheme.typography.bodyMedium, color = ChaskiTextMuted)
        }
        if (verifiedAdmin) {
            SectionHeader("ADMINISTRACIÓN CHASKI")
            Text(
                stringResource(R.string.admin_section_permission_note),
                style = MaterialTheme.typography.bodySmall,
                color = ChaskiTextMuted,
            )
            AccountMenuItem(
                icon = Icons.Filled.AdminPanelSettings,
                title = stringResource(R.string.admin_hu06_title),
                subtitle = stringResource(R.string.admin_hu06_subtitle),
                titleColor = ChaskiAdminAccent,
                onClick = onOpenAdminReview,
            )

            AccountMenuItem(
                icon = Icons.Filled.Storefront,
                title = stringResource(R.string.admin_hu07_title),
                subtitle = stringResource(R.string.admin_hu07_subtitle),
                titleColor = ChaskiAdminAccent,
                onClick = onOpenAdminSupervision,
            )

            AccountMenuItem(
                icon = Icons.Filled.History,
                title = stringResource(R.string.admin_audit_title),
                subtitle = stringResource(R.string.admin_audit_subtitle),
                titleColor = ChaskiAdminAccent,
                onClick = onOpenAdminAuditLog,
            )

            // HU21-B: available because of the admin permission, not because of the owner experience.
            AccountMenuItem(
                icon = Icons.Filled.GppMaybe,
                title = stringResource(R.string.admin_pickup_incidents_title),
                subtitle = stringResource(R.string.admin_pickup_incidents_subtitle),
                titleColor = ChaskiAdminAccent,
                onClick = onOpenAdminPickupIncidents,
            )

            // HU22 (E5.4b): reconciliation of Rider collections, same narrow admin exception.
            AccountMenuItem(
                icon = Icons.AutoMirrored.Filled.ReceiptLong,
                title = stringResource(R.string.admin_collection_reviews_title),
                subtitle = stringResource(R.string.admin_collection_reviews_subtitle),
                titleColor = ChaskiAdminAccent,
                onClick = onOpenAdminCollectionReviews,
            )

            // HU26: general order incidents (buyer/store reports and automatic failed deliveries).
            AccountMenuItem(
                icon = Icons.Filled.GppMaybe,
                title = "Incidencias de pedidos",
                subtitle = "Revisar, resolver o desestimar reportes con evidencias",
                titleColor = ChaskiAdminAccent,
                onClick = onOpenAdminOrderIncidents,
            )

            // F6 (DEC-HU34-11): conflictos de roles; requiere además correo verificado (lo exige también el backend).
            if (currentUser?.emailVerified == true) AccountMenuItem(
                icon = Icons.Filled.GppMaybe,
                title = "Conflictos de roles",
                subtitle = "Propietarios que también son responsables",
                titleColor = ChaskiAdminAccent,
                onClick = onOpenAdminAccessConflicts,
            )
        }

        AccountMenuItem(
            icon = Icons.Filled.Lock,
            title = stringResource(R.string.security_title),
            subtitle = stringResource(R.string.security_subtitle),
            onClick = onOpenSecurity,
        )

        AccountMenuItem(
            icon = Icons.Filled.Place,
            title = stringResource(R.string.location_title),
            subtitle = stringResource(R.string.location_subtitle),
            onClick = onOpenLocations,
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = ChaskiDimens.SpacingMd),
            color = Color(0xFFEEEEEE),
        )

        // SECCIÓN NOTIFICACIONES
        SectionHeader(title = stringResource(R.string.section_notifications))

        AccountMenuItem(
            icon = Icons.AutoMirrored.Filled.Message,
            title = "Notificaciones SMS",
            subtitle = stringResource(R.string.feature_pending),
            enabled = false,
            onClick = {},
        )

        AccountMenuItem(
            icon = Icons.Filled.Notifications,
            title = "Notificaciones push",
            subtitle = pushNotificationsSummary,
            onClick = onOpenPushNotificationSettings,
        )

        AccountMenuItem(
            icon = Icons.Filled.Campaign,
            title = "Notificaciones promocionales",
            subtitle = stringResource(R.string.feature_pending),
            enabled = false,
            onClick = {},
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = ChaskiDimens.SpacingMd),
            color = Color(0xFFEEEEEE),
        )

        // SECCIÓN MÁS
        SectionHeader(title = stringResource(R.string.section_more))

        AccountMenuItem(
            icon = Icons.Filled.Star,
            title = "Califícanos",
            subtitle = stringResource(R.string.feature_pending),
            enabled = false,
            onClick = {},
        )

        AccountMenuItem(
            icon = Icons.AutoMirrored.Filled.HelpOutline,
            title = "Preguntas frecuentes (FAQ)",
            subtitle = stringResource(R.string.feature_pending),
            enabled = false,
            onClick = {},
        )

        AccountMenuItem(
            icon = Icons.Filled.DeleteForever,
            title = stringResource(R.string.account_deletion_title),
            subtitle = stringResource(R.string.account_deletion_subtitle),
            titleColor = ChaskiError,
            onClick = onOpenAccountDeletion,
        )

        AccountMenuItem(
            icon = Icons.AutoMirrored.Filled.ExitToApp,
            title = stringResource(R.string.sign_out_title),
            subtitle = stringResource(R.string.sign_out_subtitle),
            titleColor = ChaskiError,
            onClick = {
                onSignOut()
            },
        )

        Spacer(Modifier.height(ChaskiDimens.SpacingXxl))
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = ChaskiTextDisabled,
        modifier = Modifier.padding(bottom = ChaskiDimens.SpacingSm, top = ChaskiDimens.SpacingSm).semantics { heading() },
    )
}

@Composable
private fun AccountMenuItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    titleColor: Color = ChaskiTextPrimary,
    enabled: Boolean = true,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = ChaskiDimens.SpacingMd),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (titleColor != ChaskiTextPrimary) titleColor else ChaskiTextMuted,
            modifier = Modifier.size(24.dp),
        )

        Spacer(Modifier.width(ChaskiDimens.SpacingLg))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ChaskiTextMuted,
            )
        }

        if (enabled) {
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = ChaskiTextDisabled,
            modifier = Modifier.size(20.dp),
        )
        }
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800)
@Composable private fun AccountClientPreview() { ChaskiTheme { AccountContent() } }
@Preview(showBackground = true, widthDp = 320, heightDp = 800, fontScale = 1.3f)
@Composable private fun AccountCommercialAdminPreview() {
    ChaskiTheme { AccountContent(verifiedAdmin = true, experience = CommercialExperience.OWNER) }
}

/** HU27: an unsent rating is only on this phone; signing out removes it (it may already be stored if a send was in flight). */
@Composable
internal fun UnsentRatingsDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    androidx.compose.material3.AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Tienes valoraciones sin enviar") },
        text = { Text(if (count == 1) "Una valoración todavía no se confirmó. Si cierras sesión, se descartará de este teléfono."
            else "$count valoraciones todavía no se confirmaron. Si cierras sesión, se descartarán de este teléfono.") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onConfirm) { Text("Cerrar sesión") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancelar") } })
}
