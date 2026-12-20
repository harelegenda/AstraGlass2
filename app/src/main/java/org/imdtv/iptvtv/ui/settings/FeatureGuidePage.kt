package org.imdtv.iptvtv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.ui.FocusBox
import org.imdtv.iptvtv.ui.theme.LocalTheme

private enum class GuideCategory(@StringRes val label: Int) {
    ALL(R.string.guide_cat_all), LIVE(R.string.guide_cat_live),
    CATCHUP(R.string.guide_cat_catchup), SPORTS(R.string.guide_cat_sports),
    VOD(R.string.guide_cat_vod), CONTROL(R.string.guide_cat_control),
}

private data class GuideFeature(
    val id: Int,
    val category: GuideCategory,
    @StringRes val title: Int,
    @StringRes val what: Int,
    @StringRes val how: Int,
)

private val guideFeatures = listOf(
    GuideFeature(17, GuideCategory.VOD, R.string.guide_f17_title, R.string.guide_f17_what, R.string.guide_f17_how),
    GuideFeature(18, GuideCategory.VOD, R.string.guide_f18_title, R.string.guide_f18_what, R.string.guide_f18_how),
    GuideFeature(1, GuideCategory.LIVE, R.string.guide_f1_title, R.string.guide_f1_what, R.string.guide_f1_how),
    GuideFeature(2, GuideCategory.LIVE, R.string.guide_f2_title, R.string.guide_f2_what, R.string.guide_f2_how),
    GuideFeature(3, GuideCategory.LIVE, R.string.guide_f3_title, R.string.guide_f3_what, R.string.guide_f3_how),
    GuideFeature(4, GuideCategory.LIVE, R.string.guide_f4_title, R.string.guide_f4_what, R.string.guide_f4_how),
    GuideFeature(5, GuideCategory.CATCHUP, R.string.guide_f5_title, R.string.guide_f5_what, R.string.guide_f5_how),
    GuideFeature(6, GuideCategory.CATCHUP, R.string.guide_f6_title, R.string.guide_f6_what, R.string.guide_f6_how),
    GuideFeature(7, GuideCategory.CATCHUP, R.string.guide_f7_title, R.string.guide_f7_what, R.string.guide_f7_how),
    GuideFeature(8, GuideCategory.SPORTS, R.string.guide_f8_title, R.string.guide_f8_what, R.string.guide_f8_how),
    GuideFeature(9, GuideCategory.SPORTS, R.string.guide_f9_title, R.string.guide_f9_what, R.string.guide_f9_how),
    GuideFeature(10, GuideCategory.SPORTS, R.string.guide_f10_title, R.string.guide_f10_what, R.string.guide_f10_how),
    GuideFeature(11, GuideCategory.SPORTS, R.string.guide_f11_title, R.string.guide_f11_what, R.string.guide_f11_how),
    GuideFeature(12, GuideCategory.VOD, R.string.guide_f12_title, R.string.guide_f12_what, R.string.guide_f12_how),
    GuideFeature(13, GuideCategory.VOD, R.string.guide_f13_title, R.string.guide_f13_what, R.string.guide_f13_how),
    GuideFeature(14, GuideCategory.CONTROL, R.string.guide_f14_title, R.string.guide_f14_what, R.string.guide_f14_how),
    GuideFeature(15, GuideCategory.CONTROL, R.string.guide_f15_title, R.string.guide_f15_what, R.string.guide_f15_how),
    GuideFeature(16, GuideCategory.CONTROL, R.string.guide_f16_title, R.string.guide_f16_what, R.string.guide_f16_how),
)

/** Settings › About: remote-friendly, localized explanations without changing settings. */
@Composable
fun FeatureGuidePage(modifier: Modifier, first: FocusRequester, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val colors = LocalTheme.current.colors
    var category by remember { mutableStateOf(GuideCategory.ALL) }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    LaunchedEffect(category) { listState.scrollToItem(0) }

    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.guide_page_title), fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = colors.text,
            modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GuideCategory.entries.forEach { tab ->
                FocusBox(onClick = { category = tab },
                    modifier = if (tab == GuideCategory.ALL) Modifier.focusRequester(first) else Modifier) { focused ->
                    val active = focused || category == tab
                    Text(stringResource(tab.label), fontSize = 13.sp,
                        color = if (active) colors.onFocus else colors.text,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp))
                            .background(if (active) colors.focus else colors.cell)
                            .padding(horizontal = 12.dp, vertical = 10.dp))
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(guideFeatures.filter { category == GuideCategory.ALL || it.category == category }, key = { it.id }) { feature ->
                FocusBox(onClick = {}, modifier = Modifier.fillMaxWidth(), showFocusBorder = false) { focused ->
                    val textColor = colors.text
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(colors.cell)
                        .border(BorderStroke(if (focused) 2.dp else 1.dp,
                            if (focused) colors.accent else colors.outline), RoundedCornerShape(10.dp))
                        .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(feature.title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                        Text(stringResource(feature.category.label), fontSize = 13.sp,
                            color = colors.muted)
                        Text(stringResource(R.string.guide_label_what) + ":", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                        Text(stringResource(feature.what), fontSize = 14.sp, color = textColor)
                        Text(stringResource(R.string.guide_label_how) + ":", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                        Text(stringResource(feature.how), fontSize = 14.sp, color = textColor)
                    }
                }
            }
        }
    }
}
