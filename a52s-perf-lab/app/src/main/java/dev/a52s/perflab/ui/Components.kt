package dev.a52s.perflab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.a52s.perflab.model.Kind
import dev.a52s.perflab.model.Metric
import dev.a52s.perflab.model.Section
import dev.a52s.perflab.model.Severity

fun severityColor(s: Severity): Color = when (s) {
    Severity.CRITICAL -> Color(0xFFD32F2F)
    Severity.HIGH -> Color(0xFFF57C00)
    Severity.MODERATE -> Color(0xFFFBC02D)
    Severity.LOW -> Color(0xFF1976D2)
    Severity.INFO -> Color(0xFF757575)
}

fun kindColor(k: Kind): Color = when (k) {
    Kind.MEASURED -> Color(0xFF2E7D32)
    Kind.REPORTED -> Color(0xFF1565C0)
    Kind.ESTIMATED -> Color(0xFF8E24AA)
    Kind.UNAVAILABLE -> Color(0xFF9E9E9E)
}

@Composable
fun Pill(text: String, color: Color) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.15f)).padding(horizontal = 8.dp, vertical = 2.dp),
    ) { Text(text, color = color, style = MaterialTheme.typography.labelSmall) }
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(10.dp).clip(CircleShape).background(color))

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.size(8.dp))
            content()
        }
    }
}

@Composable
fun MetricRow(m: Metric) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(m.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.45f))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(0.55f), horizontalAlignment = Alignment.End) {
                Text(m.value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                    color = if (m.kind == Kind.UNAVAILABLE) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                Pill(m.kind.label, kindColor(m.kind))
            }
        }
        m.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    HorizontalDivider(thickness = 0.5.dp)
}

@Composable
fun SectionView(s: Section) = SectionCard(s.title) { s.metrics.forEach { MetricRow(it) } }

@Composable
fun KeyValue(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(k, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.5f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(v, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.5f))
    }
}
