package com.rombench.app.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rombench.app.ui.theme.*

@Composable
fun HomeScreen(
    selectedSystem: Int,
    onSelectSystem: (Int) -> Unit,
    onOpenUtility: (Utility) -> Unit,
    onOpenTool: (ToolId) -> Unit,
    onOpenSettings: () -> Unit
) {
    val system = Systems[selectedSystem.coerceIn(0, Systems.lastIndex)]
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)
    ) {
        HeaderBanner()
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Spacer(Modifier.height(2.dp))
            Text("Select System", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            SystemPicker(selectedSystem, onSelectSystem)
            SystemHero(system)
            SectionTitle("Available Utilities")
            UtilityGrid(system.utilities, onOpenUtility)
            SectionTitle("Quick Actions")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                QuickAction("Open Game", Icons.Default.Search, Modifier.weight(1f)) { onOpenTool(ToolId.INSPECT) }
                QuickAction("Browse", Icons.Default.FolderOpen, Modifier.weight(1f)) { onOpenTool(ToolId.BROWSE) }
                QuickAction("Settings", Icons.Default.Settings, Modifier.weight(1f), onClick = onOpenSettings)
            }
        }
    }
}

@Composable
private fun HeaderBanner() {
    Box(
        Modifier.fillMaxWidth().height(132.dp)
            .background(Brush.horizontalGradient(listOf(Color(0xFF0C1230), Color(0xFF1A0F3A), Color(0xFF2B1060))))
    ) {
        // Diagonal light streaks on the right, like the mockup.
        Canvas(Modifier.matchParentSize()) {
            val w = size.width; val h = size.height
            listOf(0.62f to 0.10f, 0.74f to 0.16f, 0.86f to 0.22f).forEach { (x, a) ->
                drawLine(
                    Brush.linearGradient(listOf(Color.Transparent, VioletBright.copy(alpha = a), Color.Transparent), Offset(w * x, h), Offset(w * (x + 0.25f), 0f)),
                    start = Offset(w * x, h), end = Offset(w * (x + 0.25f), 0f), strokeWidth = 18f
                )
            }
            drawLine(
                Brush.horizontalGradient(listOf(Color.Transparent, VioletBright.copy(alpha = 0.6f))),
                Offset(0f, h - 1f), Offset(w, h - 1f), strokeWidth = 2f
            )
        }
        Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.SportsEsports, contentDescription = null,
                tint = Color(0xFF9F7CFF), modifier = Modifier.size(58.dp)
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    "RomBench",
                    fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, fontStyle = FontStyle.Italic,
                    color = Color.White
                )
                Text(
                    "EXTRACT • CONVERT • UNPACK • MOD",
                    fontSize = 12.sp, letterSpacing = 2.5.sp, fontWeight = FontWeight.Medium,
                    color = Color(0xFFCBD5E1), maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SystemPicker(selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val system = Systems[selected.coerceIn(0, Systems.lastIndex)]
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .border(1.5.dp, VioletBright, RoundedCornerShape(16.dp))
                .background(Color(0xFF14112A))
                .clickable { open = true }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(system.icon, contentDescription = null, tint = Color(0xFF8B7CF6), modifier = Modifier.size(34.dp))
            Spacer(Modifier.width(16.dp))
            Text(system.name, style = MaterialTheme.typography.titleLarge, color = TextPrimary, modifier = Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Choose system", tint = TextPrimary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Systems.forEachIndexed { i, s ->
                DropdownMenuItem(
                    text = { Text(s.name) },
                    leadingIcon = { Icon(s.icon, contentDescription = null) },
                    onClick = { onSelect(i); open = false }
                )
            }
        }
    }
}

@Composable
private fun SystemHero(system: GameSystem) {
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(16.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFF161B33), Color(0xFF1C1F3D))))
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(CardCyan))
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF232845)),
                contentAlignment = Alignment.Center
            ) {
                Icon(system.icon, contentDescription = null, tint = Color(0xFFB8C4E0), modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(system.name, style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
                Text(system.tagline, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Box(Modifier.width(4.dp).height(26.dp).clip(RoundedCornerShape(2.dp)).background(VioletBright))
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
    }
}

@Composable
private fun UtilityGrid(items: List<Utility>, onOpen: (Utility) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max)) {
                row.forEach { u -> UtilityCard(u, Modifier.weight(1f).fillMaxHeight()) { onOpen(u) } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun UtilityCard(u: Utility, modifier: Modifier, onClick: () -> Unit) {
    val available = u.tool != null
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.clip(shape)
            .border(1.5.dp, Brush.verticalGradient(listOf(u.color, u.color.copy(alpha = 0.35f))), shape)
            .background(Brush.verticalGradient(listOf(u.color.copy(alpha = 0.10f), Color(0xFF12131F))))
            .clickable(enabled = available, onClick = onClick)
            .padding(14.dp)
            .alpha(if (available) 1f else 0.55f)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(u.icon, contentDescription = null, tint = u.color, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                u.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextPrimary,
                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (available) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Text(u.description, fontSize = 13.sp, lineHeight = 18.sp, color = TextSecondary)
        if (!available) {
            Spacer(Modifier.height(8.dp))
            Text(
                "COMING SOON", fontSize = 10.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold, color = u.color,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(u.color.copy(alpha = 0.15f)).padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun QuickAction(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.clip(RoundedCornerShape(14.dp))
            .border(1.dp, Color(0xFF4C3D8F), RoundedCornerShape(14.dp))
            .background(Color(0xFF15132A))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = null, tint = VioletBright, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.5.sp, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
