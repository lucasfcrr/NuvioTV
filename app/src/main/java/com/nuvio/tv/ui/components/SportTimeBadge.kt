package com.nuvio.tv.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Text
import com.nuvio.tv.R
import java.time.LocalDate
import java.time.ZoneId

internal data class SportCalendar(
    val zone: ZoneId = ZoneId.systemDefault(),
    val today: LocalDate = LocalDate.now(zone)
)

internal val LocalSportCalendar = staticCompositionLocalOf<State<SportCalendar>> {
    mutableStateOf(SportCalendar())
}

// One observer for the activity, with no timer or per-card receiver. Only sports read this state.
@Composable
internal fun rememberSportCalendar(): State<SportCalendar> {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val calendar = remember { mutableStateOf(SportCalendar()) }
    DisposableEffect(context, lifecycle) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                calendar.value = SportCalendar()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) calendar.value = SportCalendar()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    return calendar
}

@Composable
internal fun rememberSportTime(apiType: String?, releaseInfo: String?): SportEventTime? {
    if (releaseInfo?.trimEnd()?.endsWith(" UTC") != true) return null
    val zone = LocalSportCalendar.current.value.zone
    return remember(apiType, releaseInfo, zone) { SportEventTime.from(apiType, releaseInfo, zone) }
}

@Composable
internal fun SportTimeBadge(event: SportEventTime, cardHeight: Dp, modifier: Modifier = Modifier) {
    val today = LocalSportCalendar.current.value.today
    val label = stringResource(R.string.cw_airs_today_short).uppercase()
    val text = remember(event, today, label) { event.badge(today, label) }
    // The UTC ribbon is part of the artwork and reaches 115 / 720 of a landscape poster.
    val height = (cardHeight * 0.17f).coerceAtLeast(14.dp)
    val size = with(LocalDensity.current) { (height * 0.69f).coerceAtMost(16.dp).toSp() }
    Box(
        modifier = modifier.fillMaxWidth().height(height).background(Color(0xFF10131A)).zIndex(1.8f),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = Color.White,
            style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold),
            maxLines = 1,
            softWrap = false
        )
    }
}
