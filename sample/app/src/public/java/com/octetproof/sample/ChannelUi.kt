package com.octetproof.sample

import android.content.Context
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import com.octetproof.sdk.api.OctetRegion
import com.octetproof.sdk.logging.LogLevel

// This app has the Generate and Verify tabs only, so these hooks do nothing.

@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
fun NavGraphBuilder.channelRoutes(vm: SampleViewModel, nav: NavController) {}

@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
@Composable
fun RowScope.ChannelTabs(vm: SampleViewModel, route: String?, nav: NavController) {}

@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
fun LazyListScope.channelGenerateBanner(vm: SampleViewModel) {}

@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
fun LazyListScope.channelGenerateExtras(vm: SampleViewModel) {}

@Suppress("UNUSED_PARAMETER")
fun Modifier.channelTitleTap(nav: NavController): Modifier = this

@Suppress("UNUSED_PARAMETER")
fun channelLogLevel(context: Context): LogLevel = LogLevel.INFO

val channelGlossary: Map<String, String> = emptyMap()

/** An indeterminate answer shows its reason in plain words only. */
const val channelShowsReasonCode = false

/** Usage reporting goes to the SDK's default Credit endpoint. */
@Suppress("UNUSED_PARAMETER")
fun channelCreditServiceUrl(activationServerUrl: String): String? = null

/** Region types beyond the base set: none in this app. */
val channelRegionKinds: Set<RegionKind> = emptySet()

@Suppress("UNUSED_PARAMETER")
fun channelS2Region(cellId: ULong, heights: HeightBins?): OctetRegion? = null
