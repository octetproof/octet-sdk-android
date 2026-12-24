package com.octetproof.sample

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker

/** The Generate tab: pipeline + region picker + map + generate + result. */
@Composable
fun GenerateScreen(vm: SampleViewModel, nav: NavController) {
    var regionSheet by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Header(vm, nav) }
        channelGenerateBanner(vm)
        item { PipelineCard(vm) }
        listOfNotNull(vm.locationNotice, vm.licenseNotice).forEach { notice ->
            item {
                Text(
                    notice,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Theme.warn.copy(alpha = 0.15f))
                        .padding(8.dp),
                )
            }
        }
        item { RegionSection(vm, onPickCountry = { regionSheet = true }) }
        item { OsmMap(vm.userLocation, Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(14.dp))) }
        item {
            Button(
                onClick = { vm.generate() },
                enabled = vm.isReady && !vm.isGenerating && vm.region.problem == null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (vm.isGenerating) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (vm.isGenerating) "Generating…" else "Generate Proof", fontWeight = FontWeight.Bold)
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Force fresh proof", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Bypass the cache and mint a brand-new proof each time",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                    )
                }
                Switch(
                    checked = vm.forceFresh,
                    onCheckedChange = { vm.forceFresh = it },
                    enabled = !vm.isGenerating,
                )
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Answer area questions at PLAUSIBLE", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Lets city, circle, ellipse and box questions be answered from a plausible location, " +
                            "not only a verified one. Off is the SDK default. Changing it restarts the SDK.",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                    )
                }
                Switch(
                    checked = vm.settings.answerAreaAtPlausible,
                    onCheckedChange = { vm.setAnswerAreaAtPlausible(it) },
                    enabled = !vm.isGenerating && vm.sdkState !is SdkState.Starting,
                )
            }
        }
        vm.lastResult?.let { item { ResultCard(it, nav) } }
        channelGenerateExtras(vm)
    }

    if (regionSheet) {
        RegionPickerSheet(
            includeAny = false,
            selectedIso = vm.selectedCountry.iso,
            onPick = { iso -> iso?.let { code -> demoCountries.firstOrNull { it.iso == code }?.let(vm::userSelectedCountry) }; regionSheet = false },
            onDismiss = { regionSheet = false },
        )
    }
}

@Composable
private fun Header(vm: SampleViewModel, nav: NavController) {
    Column(modifier = Modifier.fillMaxWidth().channelTitleTap(nav)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Octetproof", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("  · Sample", style = MaterialTheme.typography.titleMedium, color = Color.Gray)
        }
        Text(
            "SDK v${com.octetproof.sdk.api.Octet.SDK_VERSION} · " +
                (vm.licenseLine.ifEmpty { vm.sdkState.label }),
            style = MaterialTheme.typography.bodySmall,
            color = Color.Gray,
        )
    }
}

/**
 * Region type dropdown, then that type's parameters, then why Generate is
 * disabled (if it is). Every field writes into `vm.region`, which validates and
 * persists it. Mirrors iOS GenerateView.regionRow + RegionParamsView.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegionSection(vm: SampleViewModel, onPickCountry: () -> Unit) {
    val r = vm.region
    val enabled = !vm.isGenerating
    val set: ((RegionChoice) -> RegionChoice) -> Unit = vm::updateRegion
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Region type", color = Color.Gray)
            Spacer(Modifier.weight(1f))
            var open by remember { mutableStateOf(false) }
            Box {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable(enabled) { open = true },
                ) {
                    Text(r.kind.title, color = Theme.accent)
                    Icon(Icons.Filled.ArrowDropDown, null, tint = Theme.accent)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    RegionKind.offered.forEach { k ->
                        DropdownMenuItem(
                            text = { Text(k.title) },
                            onClick = { set { it.copy(kind = k) }; open = false },
                        )
                    }
                }
            }
        }
        when (r.kind) {
            RegionKind.COUNTRY -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Country", color = Color.Gray)
                Spacer(Modifier.weight(1f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable(enabled) { onPickCountry() },
                ) {
                    Text("${vm.selectedCountry.name} (${vm.selectedCountry.iso})", color = Theme.accent)
                    Icon(Icons.Filled.ChevronRight, null, tint = Theme.accent)
                }
            }
            RegionKind.SUBDIVISION -> ParamField("ISO 3166-2 code", r.subdivision, "GB-ENG", enabled, caps = true) { v ->
                set { it.copy(subdivision = v) }
            }
            RegionKind.CITY -> ParamField("City", r.city, "London", enabled) { v -> set { it.copy(city = v) } }
            RegionKind.CIRCLE -> {
                CentreFields(vm, r, enabled)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    circleRadiiM.forEach { m ->
                        FilterChip(
                            selected = r.radiusM == m,
                            onClick = { set { it.copy(radiusM = m) } },
                            label = { Text(if (m >= 1_000) "${m / 1_000} km" else "$m m") },
                            enabled = enabled,
                        )
                    }
                }
            }
            RegionKind.ELLIPSE -> {
                CentreFields(vm, r, enabled)
                ParamField("Semi-major axis (m)", r.semiMajorM, "200", enabled, KeyboardType.Decimal) { v ->
                    set { it.copy(semiMajorM = v) }
                }
                ParamField("Semi-minor axis (m)", r.semiMinorM, "100", enabled, KeyboardType.Decimal) { v ->
                    set { it.copy(semiMinorM = v) }
                }
                ParamField("Rotation (°)", r.rotationDeg, "0", enabled, KeyboardType.Decimal) { v ->
                    set { it.copy(rotationDeg = v) }
                }
            }
            RegionKind.BOX -> {
                LocationButton(vm, enabled)
                ParamField("Latitude min", r.latMin, "", enabled, SIGNED) { v -> set { it.copy(latMin = v) } }
                ParamField("Latitude max", r.latMax, "", enabled, SIGNED) { v -> set { it.copy(latMax = v) } }
                ParamField("Longitude min", r.lonMin, "", enabled, SIGNED) { v -> set { it.copy(lonMin = v) } }
                ParamField("Longitude max", r.lonMax, "", enabled, SIGNED) { v -> set { it.copy(lonMax = v) } }
                AltitudeFields(vm, r, enabled)
            }
            RegionKind.CELLS -> CellFields(vm, r, enabled)
            RegionKind.EARTH -> ParamField("Max altitude (m)", r.earthMaxAltM, "10000", enabled, KeyboardType.Decimal) { v ->
                set { it.copy(earthMaxAltM = v) }
            }
            RegionKind.VOXELS -> {
                CellFields(vm, r, enabled)
                AltitudeFields(vm, r, enabled)
            }
        }
        r.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.warn) }
    }
}

/** Signed numbers (coordinates, altitudes): the decimal keypad has no minus key. */
private val SIGNED = KeyboardType.Text

@Composable
private fun LocationButton(vm: SampleViewModel, enabled: Boolean) {
    TextButton(onClick = { vm.useCurrentLocation() }, enabled = enabled && vm.userLocation != null) {
        Icon(Icons.Filled.MyLocation, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Use my location")
    }
}

@Composable
private fun CentreFields(vm: SampleViewModel, r: RegionChoice, enabled: Boolean) {
    LocationButton(vm, enabled)
    ParamField("Centre latitude", r.lat, "", enabled, SIGNED) { v -> vm.updateRegion { it.copy(lat = v) } }
    ParamField("Centre longitude", r.lon, "", enabled, SIGNED) { v -> vm.updateRegion { it.copy(lon = v) } }
}

@Composable
private fun AltitudeFields(vm: SampleViewModel, r: RegionChoice, enabled: Boolean) {
    ParamField("Altitude min (m)", r.altMinM, "-100", enabled, SIGNED) { v -> vm.updateRegion { it.copy(altMinM = v) } }
    ParamField("Altitude max (m)", r.altMaxM, "1000", enabled, SIGNED) { v -> vm.updateRegion { it.copy(altMaxM = v) } }
}

/** The SDK has no public lat/lon → S2 cell helper, so the cell is a token:
 *  typed in, or a sample cell (London) at a chosen level. */
@Composable
private fun CellFields(vm: SampleViewModel, r: RegionChoice, enabled: Boolean) {
    ParamField("S2 cell token", r.s2Token, "487604cc", enabled) { v -> vm.updateRegion { it.copy(s2Token = v) } }
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = enabled) {
            Icon(Icons.Filled.GridOn, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Sample cell (London) at level…")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            S2Token.sampleLevels.forEach { level ->
                DropdownMenuItem(
                    text = { Text("Level $level") },
                    onClick = {
                        val token = S2Token.token(S2Token.parent(S2Token.SAMPLE_LEAF, level))
                        vm.updateRegion { it.copy(s2Token = token) }
                        open = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ParamField(
    label: String,
    value: String,
    placeholder: String,
    enabled: Boolean,
    keyboard: KeyboardType = KeyboardType.Text,
    caps: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            capitalization = if (caps) KeyboardCapitalization.Characters else KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = keyboard,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PipelineCard(vm: SampleViewModel) {
    SampleCard {
        Text("PIPELINE", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        Spacer(Modifier.height(8.dp))
        vm.steps.forEach { step ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                StatusDot(step.kind)
                Spacer(Modifier.width(8.dp))
                Text(
                    step.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (step.state == StepState.PENDING) Color.Gray else Color.Unspecified,
                )
                Spacer(Modifier.weight(1f))
                step.seconds?.let { Text("%.1fs".format(it), fontFamily = FontFamily.Monospace, color = Color.Gray) }
            }
        }
    }
}

@Composable
private fun ResultCard(result: GenerateResult, nav: NavController) {
    val kind = when (result.result) {
        com.octetproof.sdk.api.OctetVerdict.Result.YES -> StatusKind.OK
        com.octetproof.sdk.api.OctetVerdict.Result.NO -> StatusKind.BAD
        com.octetproof.sdk.api.OctetVerdict.Result.INDETERMINATE -> StatusKind.WARN
    }
    // The answer, then the question, e.g. "Yes · Within 50 m of 51.50, −0.12".
    val headline = when (result.result) {
        com.octetproof.sdk.api.OctetVerdict.Result.YES -> "Yes · ${result.regionLabel}"
        com.octetproof.sdk.api.OctetVerdict.Result.NO -> "No · ${result.regionLabel}"
        com.octetproof.sdk.api.OctetVerdict.Result.INDETERMINATE -> "Indeterminate · ${result.regionLabel}"
    }
    // Fade + slight scale-in on every new result so a fresh run is unmistakable
    // even when it's fast (keyed on `result`, so each Generate re-animates).
    val appear = remember(result) { Animatable(0f) }
    LaunchedEffect(result) { appear.animateTo(1f, tween(350)) }
    SampleCard(
        modifier = Modifier.graphicsLayer {
            alpha = appear.value
            val s = 0.97f + 0.03f * appear.value
            scaleX = s; scaleY = s
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(kind)
            Spacer(Modifier.width(8.dp))
            Text(headline, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val bucket = result.bucket
            if (bucket != null && result.score != null) {
                Chip(bucket.label, bucket.tint.color())
                Text("%.2f".format(result.score), fontFamily = FontFamily.Monospace, color = Color.Gray)
            }
            if (result.stored != null) {
                if (result.fresh) Chip("✓ fresh", Theme.pass) else Chip("cached")
            }
        }
        result.reasonText?.let { text ->
            Spacer(Modifier.height(6.dp))
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
        result.reasonCode?.let { code ->
            Text(code, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = Color.Gray)
        }
        result.battery?.let { b ->
            Spacer(Modifier.height(6.dp))
            BatteryLine(b)
        }
        val stored = result.stored
        if (stored != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Verify ▸",
                color = Theme.accent,
                modifier = Modifier.clickable { nav.navigate("verifyDetail/${stored.id}") },
            )
        } else {
            Text("No proof produced under current conditions.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
    }
}

/** Per-proof battery consumption, measured from the hardware charge counter. */
@Composable
private fun BatteryLine(b: BatteryCost) {
    val text = when {
        b.charging -> "Battery: shown only off-charger — unplug the charger to measure a proof's consumption"
        b.mAh != null -> {
            val pct = b.pct?.takeIf { it > 0 }?.let { " ($it%)" } ?: ""
            val avg = b.avgMa?.let { " · ~$it mA avg" } ?: ""
            "Battery: %.2f mAh%s%s · %.1fs".format(b.mAh, pct, avg, b.durationSec)
        }
        else -> "Battery: below the charge counter's resolution this run (%.1fs)".format(b.durationSec)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        InfoDot("Battery used")
    }
}

@Composable
fun OsmMap(location: Pair<Double, Double>?, modifier: Modifier) {
    val ctx = LocalContext.current
    val mapView = remember {
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(4.0)
            controller.setCenter(GeoPoint(47.5, 14.5))
            onResume()
        }
    }
    var zoomed by remember { mutableStateOf(false) }
    AndroidView(factory = { mapView }, modifier = modifier, update = { mv ->
        location?.let { (lat, lon) ->
            val pt = GeoPoint(lat, lon)
            mv.overlays.clear()
            mv.overlays.add(Marker(mv).apply {
                position = pt
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = "You"
            })
            if (!zoomed) { mv.controller.setZoom(14.0); mv.controller.animateTo(pt); zoomed = true }
            mv.invalidate()
        }
    })
}

/**
 * Reusable searchable region picker (Generate + Verify). A bottom sheet with a
 * LazyColumn — smooth scrolling, no menu rebuild. `includeAny` adds an
 * "Any region" row (Verify) that clears the selection.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegionPickerSheet(
    includeAny: Boolean,
    selectedIso: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query) {
        val q = query.trim()
        if (q.isEmpty()) demoCountries
        else demoCountries.filter { it.name.contains(q, true) || it.iso.contains(q, true) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            keyboardOptions = KeyboardOptions.Default,
            placeholder = { Text("Search country") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().height(420.dp)) {
            if (includeAny && query.isBlank()) {
                item {
                    ListItem(
                        headlineContent = { Text("Any region — don't check") },
                        trailingContent = { if (selectedIso == null) Icon(Icons.Filled.ChevronRight, null, tint = Theme.accent) },
                        modifier = Modifier.clickable { onPick(null) },
                    )
                    HorizontalDivider()
                }
            }
            items(filtered) { c ->
                ListItem(
                    headlineContent = { Text("${c.name} (${c.iso})") },
                    trailingContent = { if (selectedIso == c.iso) Icon(Icons.Filled.ChevronRight, null, tint = Theme.accent) },
                    modifier = Modifier.clickable { onPick(c.iso) },
                )
            }
        }
    }
}
