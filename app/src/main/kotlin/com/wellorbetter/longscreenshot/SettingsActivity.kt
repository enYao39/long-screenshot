package com.wellorbetter.longscreenshot

import android.os.Bundle
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        val store = application as SettingsStore
        setContent {
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(this)
            else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize(), color = colors.surface) {
                    SettingsScreen(store, version)
                }
            }
        }
    }
}

private val cardShape = RoundedCornerShape(28.dp)

@Composable
private fun SettingsScreen(store: SettingsStore, version: String) {
    var replace by rememberSaveable { mutableStateOf(store.read(ModuleOptions.REPLACE)) }
    var keepFixed by rememberSaveable { mutableStateOf(store.read(ModuleOptions.KEEP_FIXED_BANDS)) }
    var compareFrames by rememberSaveable { mutableStateOf(store.read(ModuleOptions.COMPARE_FIXED_FRAMES)) }
    var debug by rememberSaveable { mutableStateOf(store.read(ModuleOptions.DEBUG)) }
    var hidden by rememberSaveable { mutableStateOf(store.launcherHidden()) }
    val synced by store.synchronizedWithLsposed.collectAsState()
    val scope = rememberCoroutineScope()
    var restartingSystemUi by remember { mutableStateOf(false) }

    Column(
        Modifier.safeDrawingPadding().fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Hero()
        if (!synced) {
            Text(
                stringResource(R.string.pending_sync),
                Modifier.padding(horizontal = 20.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Category(R.string.screenshot_category, R.string.screenshot_summary) {
            SwitchRow(R.string.replace_title, R.string.replace_summary, android.R.drawable.ic_menu_crop,
                replace) {
                store.write(ModuleOptions.REPLACE, it)
                replace = it
            }
            Divider()
            SwitchRow(R.string.keep_fixed_title, R.string.keep_fixed_summary,
                android.R.drawable.ic_menu_agenda, keepFixed) {
                store.write(ModuleOptions.KEEP_FIXED_BANDS, it)
                keepFixed = it
            }
            AnimatedVisibility(keepFixed) {
                Column {
                    Divider()
                    SwitchRow(R.string.compare_fixed_title, R.string.compare_fixed_summary,
                        android.R.drawable.ic_menu_gallery, compareFrames) {
                        store.write(ModuleOptions.COMPARE_FIXED_FRAMES, it)
                        compareFrames = it
                    }
                }
            }
        }
        Category(R.string.module_category, R.string.module_summary) {
            SwitchRow(R.string.debug_title, R.string.debug_summary,
                android.R.drawable.ic_menu_info_details, debug) {
                store.write(ModuleOptions.DEBUG, it)
                debug = it
            }
            Divider()
            SwitchRow(R.string.hide_title, R.string.hide_summary, android.R.drawable.ic_menu_view,
                hidden) {
                store.setLauncherHidden(it)
                hidden = it
            }
            Divider()
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(stringResource(R.string.restart_summary),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                Button(
                    enabled = synced,
                    onClick = {
                        val message = if (store.requestScreenshotRestart()) R.string.restart_sent
                        else R.string.restart_failed
                        Toast.makeText(store, message, Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text(stringResource(R.string.restart_title))
                }
            }
            Divider()
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(stringResource(R.string.restart_systemui_summary),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                Button(
                    enabled = !restartingSystemUi,
                    onClick = {
                        restartingSystemUi = true
                        scope.launch {
                            try {
                                val sent = withContext(Dispatchers.IO) { store.requestSystemUiRestart() }
                                val message = if (sent) R.string.restart_systemui_sent
                                else R.string.restart_systemui_failed
                                Toast.makeText(store, message, Toast.LENGTH_SHORT).show()
                            } finally {
                                restartingSystemUi = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.restart_systemui_title))
                }
            }
        }
        About(version)
    }
}

@Composable
private fun Hero() {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), cardShape, colors.primaryContainer,
        contentColor = colors.onPrimaryContainer) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(68.dp).background(colors.surface, RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    factory = { ImageView(it).apply { setImageResource(R.mipmap.ic_launcher) } },
                    modifier = Modifier.size(54.dp),
                )
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.module_description), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Category(title: Int, summary: Int, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) -90f else 90f, tween(220))
    val arrowLabel = stringResource(if (expanded) R.string.collapse else R.string.expand)
    val arrowColor = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(Modifier.fillMaxWidth(), cardShape, MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Labels(title, summary, Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Canvas(Modifier.size(24.dp).rotate(rotation)
                    .semantics { contentDescription = arrowLabel }) {
                    val centerX = size.width / 2
                    val centerY = size.height / 2
                    val shift = 4.dp.toPx()
                    val tip = Offset(centerX + shift / 2, centerY)
                    for (y in listOf(centerY - shift, centerY + shift)) {
                        drawLine(arrowColor, Offset(centerX - shift / 2, y), tip,
                            2.dp.toPx(), StrokeCap.Round)
                    }
                }
            }
            AnimatedVisibility(
                expanded,
                enter = expandVertically(tween(240)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(200)) + fadeOut(tween(150)),
            ) {
                Column {
                    Divider()
                    content()
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: Int, summary: Int, icon: Int, checked: Boolean,
    onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            val tint = MaterialTheme.colorScheme.onSecondaryContainer.toArgb()
            AndroidView(
                factory = { ImageView(it).apply { setImageResource(icon) } },
                modifier = Modifier.size(22.dp),
                update = { it.setColorFilter(tint) },
            )
        }
        Spacer(Modifier.width(14.dp))
        Labels(title, summary, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun Labels(title: Int, summary: Int, modifier: Modifier) {
    Column(modifier) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(summary), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(horizontal = 20.dp))

@Composable
private fun About(version: String) {
    Surface(Modifier.fillMaxWidth(), cardShape, MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(top = 18.dp, bottom = 8.dp)) {
            Text(stringResource(R.string.about), Modifier.padding(horizontal = 20.dp),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.version), style = MaterialTheme.typography.bodyMedium)
                Text(version, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
