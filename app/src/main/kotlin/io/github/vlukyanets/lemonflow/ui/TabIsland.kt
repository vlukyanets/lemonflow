package io.github.vlukyanets.lemonflow.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.vlukyanets.lemonflow.R

/** The main screens, switched by the island at the bottom. */
enum class Tab(@param:DrawableRes val icon: Int, @param:StringRes val label: Int) {
    // "Plan", not "Today": the screen itself switches between today and tomorrow.
    DAY(R.drawable.ic_today, R.string.tab_plan),
    HISTORY(R.drawable.ic_history, R.string.history_title),
    CATALOG(R.drawable.ic_list_alt, R.string.catalog_title),
    SETTINGS(R.drawable.ic_settings, R.string.settings_title),
}

private val ItemPadding = 4.dp

/**
 * The tab bar of the main screens: a floating, opaque rounded island over the bottom of the
 * content, which scrolls on under it and shows beside it. One island for all of them, drawn
 * above the screens by the navigation, so on a switch the highlight animates from the old tab
 * to the new one.
 */
@Composable
fun TabIsland(current: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
        ) {
            Row(Modifier.selectableGroup().padding(ItemPadding)) {
                Tab.entries.forEach { tab -> TabItem(tab, selected = tab == current, onClick = { onSelect(tab) }, Modifier.weight(1f)) }
            }
        }
    }
}

private const val SWITCH_MILLIS = 250
private val MIN_LABEL_SIZE = 7.sp

/**
 * One tab. Its pill grows out from the centre when it is chosen and shrinks back into it when
 * another one is, both at once, so the highlight hands over from the old tab to the new one.
 * No ripple: on a tap it flashed first and the pill grew after it, two highlights for one tap.
 */
@Composable
private fun TabItem(tab: Tab, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val content by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(SWITCH_MILLIS),
        label = "tab content",
    )
    val shown by animateFloatAsState(
        if (selected) 1f else 0f,
        animationSpec = tween(SWITCH_MILLIS, easing = FastOutSlowInEasing),
        label = "tab highlight",
    )
    val pill = MaterialTheme.colorScheme.secondaryContainer
    Box(modifier.clip(CircleShape).selectable(selected = selected, interactionSource = null, indication = null, role = Role.Tab, onClick = onClick)) {
        // Behind the icon and label; matchParentSize, so they alone set the tab's size.
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer {
                    scaleX = shown
                    scaleY = shown
                    alpha = shown
                }
                .background(pill, CircleShape),
        )
        Column(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(painterResource(tab.icon), contentDescription = null, tint = content)
            // One line, the whole word: a long one (a translation, a wide font, large text) is set
            // smaller instead of being cut off.
            val style = MaterialTheme.typography.labelSmall
            Text(
                stringResource(tab.label),
                style = style,
                color = content,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = MIN_LABEL_SIZE, maxFontSize = style.fontSize, stepSize = 0.5.sp),
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/**
 * The room the island takes, for a main screen's Scaffold bottom bar: an invisible copy of it,
 * so the content padding and the snackbars clear the real one whatever the font size.
 */
@Composable
fun TabIslandSpace(current: Tab) {
    TabIsland(current, onSelect = {}, Modifier.alpha(0f).clearAndSetSemantics {})
}

/**
 * A main screen's Scaffold padding without the bottom: the content runs on under the island and
 * beside it, and scrolls up to [belowContent] at its end.
 */
@Composable
fun PaddingValues.aboveIsland(): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(start = calculateStartPadding(direction), top = calculateTopPadding(), end = calculateEndPadding(direction))
}

/** The room after a main screen's content: its end scrolls up to just above the island. */
fun PaddingValues.belowContent(): Dp = calculateBottomPadding() + 8.dp
