package top.ghhccghk.yadea.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.painterResource
import 御戎.shared.generated.resources.Res
import 御戎.shared.generated.resources.app_launcher

internal const val YuRongSourceUrl = "https://github.com/ghhccghk/YuRong"
private val AboutContentMaxWidth = 560.dp

@Composable
internal fun AboutScreen(
    version: String?,
    onOpenProjectSource: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val dimensions = AppDesign.dimensions
    val showPageHeader = AppDesign.style == UiThemeStyle.Material3
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = appPagePadding(contentPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(dimensions.sectionSpacing),
    ) {
        if (showPageHeader) {
            item {
                AppPageHeader(
                    title = MainRoute.About.title,
                    modifier = Modifier.widthIn(max = AboutContentMaxWidth),
                )
            }
        }
        item {
            AboutAppIdentity(
                version = version,
                modifier = Modifier.widthIn(max = AboutContentMaxWidth),
            )
        }
        item {
            AppSection(
                title = "项目",
                modifier = Modifier.widthIn(max = AboutContentMaxWidth),
            ) {
                AppActionPreference(
                    title = "项目源码",
                    summary = "GitHub · ghhccghk/YuRong",
                    onClick = onOpenProjectSource,
                )
            }
        }
    }
}

@Composable
private fun AboutAppIdentity(version: String?, modifier: Modifier = Modifier) {
    val dimensions = AppDesign.dimensions
    Column(
        modifier = modifier.fillMaxWidth().padding(
            horizontal = dimensions.pageHorizontalPadding,
            vertical = dimensions.sectionSpacing * 2,
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
    ) {
        Image(
            painter = painterResource(Res.drawable.app_launcher),
            contentDescription = "应用图标",
            modifier = Modifier.size(88.dp),
        )
        AppText(
            text = "御戎",
            style = AppDesign.typography.pageTitle,
            color = AppDesign.colors.onBackground,
            textAlign = TextAlign.Center,
        )
        if (!version.isNullOrBlank()) {
            AppText(
                text = "版本 $version",
                style = AppDesign.typography.summary,
                color = AppDesign.colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
