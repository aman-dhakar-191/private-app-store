package com.amandhakar.appstore

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.amandhakar.agenttools.AgentTools

/** About: the store's icon and version, a card to check for (or install) an update, and links. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutPage(
    check: StoreCheck?,
    update: Release?,
    updateDownload: DownloadState?,
    updateActions: DownloadActions,
    onCheck: () -> Unit,
    onInsiderChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val icon = remember { AppIcons.installed(context, context.packageName, BuildConfig.VERSION_NAME) }
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    // Insider apps: the card stays out of sight until the version is tapped enough times, or while it is on.
    var insider by remember { mutableStateOf(InsiderApps.shown(context)) }
    var versionTaps by rememberSaveable { mutableStateOf(0) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(StoreIcons.ArrowBack, contentDescription = "Back") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (icon != null) {
                    DownloadFill(updateDownload, BuildConfig.VERSION_NAME, RoundedCornerShape(24.dp)) {
                        Image(
                            bitmap = icon.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.size(96.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Text("App Store", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                Text(
                    "Version ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // No ripple: the taps that reveal the insider switch are meant to be unnoticeable.
                    modifier = Modifier.clickable(interactionSource = null, indication = null) { versionTaps++ }
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "A small app store for friends. The apps, and their updates, come from GitHub Releases.",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }

            Surface(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (update != null) {
                        Text("Version ${update.version} is available", style = MaterialTheme.typography.titleMedium)
                        if (updateDownload != null) {
                            DownloadStatus(updateDownload, updateActions)
                        } else {
                            Button(onClick = updateActions.onStart, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                                Text("Update store")
                            }
                        }
                    } else {
                        Text("Updates", style = MaterialTheme.typography.titleMedium)
                    }
                    if (check?.checking == true) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(check.message, style = MaterialTheme.typography.bodyMedium)
                        }
                    } else {
                        check?.let {
                            Text(it.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(onClick = onCheck, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                            Text("Check for update")
                        }
                    }
                }
            }

            if (insider || versionTaps >= InsiderApps.TAPS_TO_REVEAL) {
                InsiderCard(insider) {
                    insider = it
                    onInsiderChange(it)
                }
            }

            SilentUpdatesCard()
            AgentsCard()

            GroupCard {
                LinkRow("Store releases on GitHub") { open(AboutLinks.releases(BuildConfig.STORE_REPO)) }
                RowDivider()
                LinkRow("Source and app list on GitHub") { open(AboutLinks.source(BuildConfig.STORE_REPO)) }
            }

            Text(
                "Package ${context.packageName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun LinkRow(text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open $text", onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Icon(StoreIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

/** The hidden switch for apps marked insider in the catalog. */
@Composable
private fun InsiderCard(on: Boolean, onChange: (Boolean) -> Unit) {
    GroupCard {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Show insider apps", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Lists the apps kept for insiders, and checks them for updates.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = on, onCheckedChange = onChange)
        }
    }
}

/**
 * Experimental: whether AI agent apps on this phone may read the store and start updates (Agent Tools SDK).
 * Laid out as the design guide's settings screens are: a short heading, one card, and a whole row per switch.
 */
@Composable
private fun AgentsCard() {
    val context = LocalContext.current
    var tools by remember { mutableStateOf(com.amandhakar.appstore.agent.AgentSettings.tools(context)) }
    var events by remember { mutableStateOf(com.amandhakar.appstore.agent.AgentSettings.events(context)) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.padding(horizontal = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "AI agents",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            Surface(shape = RoundedCornerShape(10.dp), color = storeColors.warnBackground) {
                Text(
                    "Experimental",
                    style = MaterialTheme.typography.labelSmall,
                    color = storeColors.warnText,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        GroupCard {
            SwitchRow(
                title = "Let agent apps use the store",
                detail = "Ones you allow can see its apps, your versions and waiting updates, and start an update. " +
                    "Android still asks before anything installs.",
                checked = tools,
            ) {
                com.amandhakar.appstore.agent.AgentSettings.setTools(context, it)
                tools = it
            }
            AnimatedVisibility(
                visible = tools,
                enter = expandVertically(spring(dampingRatio = 0.8f, stiffness = 200f)) + fadeIn(tween(250)),
                exit = shrinkVertically(spring(dampingRatio = 0.8f, stiffness = 200f)) + fadeOut(tween(150)),
            ) {
                Column {
                    RowDivider()
                    SwitchRow(
                        title = "Tell them about new updates",
                        detail = "When the background check finds one. Kept on this phone.",
                        checked = events,
                    ) {
                        com.amandhakar.appstore.agent.AgentSettings.setEvents(context, it)
                        events = it
                    }
                }
            }
            // Always there, so what agents did can still be looked up after the switch is off.
            RowDivider()
            AgentAppsRow { AgentTools.openAccessSettings(context) }
        }
    }
}

/** Opens the SDK's Agent access screen: the agent apps allowed, and what each one did. */
@Composable
private fun AgentAppsRow(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = "Open Agent access", role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Agent apps", style = MaterialTheme.typography.titleMedium)
            Text(
                "Who is allowed, and what they did",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Icon(StoreIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A setting that applies at once: tapping anywhere on the row flips its switch, and it is read as one thing. */
@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Experimental: the switch for silent updates. */
@Composable
private fun SilentUpdatesCard() {
    val context = LocalContext.current
    // Re-read on every visit, since a refused install can switch it off.
    var on by remember { mutableStateOf(SilentUpdates.enabled(context)) }
    val supported = SilentUpdates.supported
    GroupCard {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Silent updates", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (supported) {
                        "Experimental. Updates of apps the store installed skip Android's confirm screen. " +
                            "Some phones, like Xiaomi's, refuse; the store then asks as usual and switches this off."
                    } else {
                        "Needs Android 12 or newer."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = on && supported,
                enabled = supported,
                onCheckedChange = {
                    SilentUpdates.setEnabled(context, it)
                    on = it
                },
            )
        }
    }
}
