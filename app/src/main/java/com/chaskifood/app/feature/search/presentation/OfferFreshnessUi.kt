package com.chaskifood.app.feature.search.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chaskifood.app.feature.search.domain.OfferFreshness
import com.chaskifood.app.ui.theme.ChaskiDimens

/** "hace 5 min", "hace 3 h": age of a snapshot (never more than 24 h, older ones are not shown). */
internal fun offerAgeLabel(fetchedAt: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = ((now - fetchedAt).coerceAtLeast(0) / 60_000)
    return when {
        minutes < 1 -> "hace un momento"
        minutes < 60 -> "hace $minutes min"
        else -> "hace ${minutes / 60} h"
    }
}

/**
 * HU30 (IhJBP): marker shown on every screen that renders a snapshot. Prices, availability and schedules are
 * explicitly presented as those of the last update, and purchases wait for an online confirmation.
 */
@Composable
fun OfferFreshnessBanner(freshness: OfferFreshness, modifier: Modifier = Modifier) {
    val cached = freshness as? OfferFreshness.Cached ?: return
    val title = if (cached.reconnecting) "Conexión recuperada · actualizando oferta…"
        else "Sin conexión · actualizado ${offerAgeLabel(cached.fetchedAt)}"
    Row(
        modifier.fillMaxWidth().padding(horizontal = ChaskiDimens.ScreenPadding)
            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp))
            .padding(ChaskiDimens.SpacingMd)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingSm),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(if (cached.reconnecting) Icons.Filled.Sync else Icons.Filled.CloudOff, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            Text("Precios, disponibilidad y horarios pueden haber cambiado. Para agregar al carrito o pagar necesitamos confirmar la oferta.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

internal fun offlineMessage(expired: Boolean): String =
    if (expired) "Sin conexión. La información guardada tiene más de 24 horas y ya no se muestra. Conéctate para ver la oferta actual."
    else "Sin conexión y sin información reciente de la oferta para esta dirección. Conéctate para consultarla."
