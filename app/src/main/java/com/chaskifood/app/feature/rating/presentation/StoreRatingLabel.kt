package com.chaskifood.app.feature.rating.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.chaskifood.app.feature.rating.domain.StoreRating
import com.chaskifood.app.ui.components.RatingBadge

/** HU27: real store average + count with the existing RatingBadge; "Sin valoraciones" at 0; nothing if unknown. */
@Composable
fun StoreRatingLabel(rating: StoreRating?, modifier: Modifier = Modifier) {
    if (rating == null) return
    val average = rating.average
    if (rating.count == 0 || average == null) {
        Text("Sin valoraciones", modifier, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Row(modifier.semantics(mergeDescendants = true) {
        contentDescription = "Valoración del local: $average de 5, ${rating.count} valoraciones" },
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        RatingBadge(average)
        Text("(${rating.count})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
