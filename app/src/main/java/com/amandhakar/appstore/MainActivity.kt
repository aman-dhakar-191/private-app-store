package com.amandhakar.appstore

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.graphics.Bitmap
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        UpdateWorker.schedule(this)
        askNotificationPermission()
        setContent { StoreTheme { StoreScreen() } }
    }

    override fun onStart() {
        super.onStart()
        Installer.storeVisible = true
    }

    override fun onStop() {
        Installer.storeVisible = false
        super.onStop()
    }

    /** Needed on Android 13+ for the background update notifications. Android asks only once. */
    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun StoreScreen(vm: StoreViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Re-checked on every resume, so the card disappears after coming back from Settings.
    var installAllowed by remember { mutableStateOf(canInstall(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.refreshInstalled()
        installAllowed = canInstall(context)
    }
    LaunchedEffect(Unit) {
        Installer.results.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            vm.refreshInstalled()
        }
    }

    // Which home tab is open. Kept here, above the early returns for the About and app pages, so it survives opening one.
    var experimentalTab by rememberSaveable { mutableStateOf(false) }
    // Each tab's place in its list, kept here for the same reason, so Back returns to where you were.
    val appsList = rememberLazyListState()
    val experimentalList = rememberLazyListState()

    // An experimental app that isn't installed yet asks "are you sure" first; the dialog is further down.
    var warnPackage by rememberSaveable { mutableStateOf<String?>(null) }
    val onInstall: (AppItem) -> Unit = { item ->
        when {
            !canInstall(context) -> askInstallPermission(context)
            HomeTabs.needsWarning(item) -> warnPackage = item.app.packageName
            else -> vm.install(item)
        }
    }
    state.items.firstOrNull { it.app.packageName == warnPackage }?.let { item ->
        ExperimentalInstallDialog(
            appName = item.app.name,
            onConfirm = {
                warnPackage = null
                vm.install(item)
            },
            onDismiss = { warnPackage = null },
        )
    }

    // What the Install / Update, Cancel, Retry and Dismiss buttons of an app, and of the store, do.
    val actionsFor = { item: AppItem ->
        DownloadActions(
            onStart = { onInstall(item) },
            onCancel = { vm.cancelDownload(item) },
            onDismiss = { vm.dismissFailure(item) },
            onConfirm = { Installer.showConfirm(context, item.app.packageName) },
        )
    }
    val storeActions = DownloadActions(
        onStart = { if (canInstall(context)) vm.updateStore() else askInstallPermission(context) },
        onCancel = vm::cancelStoreDownload,
        onDismiss = vm::dismissStoreFailure,
        onConfirm = { Installer.showConfirm(context, BuildConfig.APPLICATION_ID) },
    )

    // The About page replaces the list while it is open; Back returns to the list.
    var showAbout by rememberSaveable { mutableStateOf(false) }
    if (showAbout) {
        BackHandler { showAbout = false }
        AboutPage(
            check = state.storeCheck,
            update = state.storeUpdate,
            updateDownload = state.storeDownload,
            updateActions = storeActions,
            onCheck = vm::checkStoreUpdate,
            onInsiderChange = vm::setInsiderShown,
            onBack = { showAbout = false },
        )
        return
    }

    // The failed row whose reason is open, by package name (the store's own for the store).
    var detailsFor by rememberSaveable { mutableStateOf<String?>(null) }
    detailsFor?.let { pkg ->
        val store = pkg == BuildConfig.APPLICATION_ID
        val item = if (store) null else state.items.firstOrNull { it.app.packageName == pkg }
        val failed = (if (store) state.storeDownload else item?.download) as? DownloadState.Failed
        if (failed == null) {
            LaunchedEffect(pkg) { detailsFor = null }
        } else {
            FailureSheet(
                name = item?.app?.name ?: "App Store",
                message = failed.message,
                actions = item?.let(actionsFor) ?: storeActions,
                onClose = { detailsFor = null },
            )
        }
    }

    // An app's page replaces the list while it is open; Back returns to the list. The app's icon
    // travels from its row to the page, and back again.
    val open = state.openApp?.let { pkg -> state.items.firstOrNull { it.app.packageName == pkg } }
    BackHandler(enabled = open != null, onBack = vm::closeApp)
    SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AnimatedContent(
            targetState = open?.app?.packageName,
            transitionSpec = { fadeIn(tween(SCREEN_FADE_MS)) togetherWith fadeOut(tween(SCREEN_FADE_MS)) },
            label = "screen",
        ) { openPackage ->
            val travel: @Composable (String) -> Modifier = { pkg ->
                Modifier.sharedElement(
                    rememberSharedContentState(key = "icon-$pkg"),
                    animatedVisibilityScope = this@AnimatedContent,
                    boundsTransform = SoftLanding,
                )
            }
            if (openPackage != null) {
                state.items.firstOrNull { it.app.packageName == openPackage }?.let { item ->
                    AppPage(
                        item,
                        state.appChecks[openPackage],
                        history = state.histories[openPackage],
                        onLoadHistory = { vm.loadHistory(item) },
                        onBack = vm::closeApp,
                        actions = actionsFor(item),
                        iconModifier = travel(openPackage),
                    )
                }
            } else {
                HomeList(
                    state = state,
                    vm = vm,
                    experimentalTab = experimentalTab,
                    onTab = { experimentalTab = it == HomeTab.Experimental },
                    appsList = appsList,
                    experimentalList = experimentalList,
                    installAllowed = installAllowed,
                    actionsFor = actionsFor,
                    storeActions = storeActions,
                    onAbout = { showAbout = true },
                    onDetails = { detailsFor = it },
                    travel = travel,
                )
            }
        }
    }
}

private const val SCREEN_FADE_MS = 250

/** The design guide's soft landing: a gentle spring with a slight settle. */
@OptIn(ExperimentalSharedTransitionApi::class)
private val SoftLanding = BoundsTransform { _, _ -> spring(dampingRatio = 0.8f, stiffness = 200f) }

/** The list of apps, with its tabs, and Update all pinned to the bottom. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeList(
    state: StoreState,
    vm: StoreViewModel,
    experimentalTab: Boolean,
    onTab: (HomeTab) -> Unit,
    appsList: LazyListState,
    experimentalList: LazyListState,
    installAllowed: Boolean,
    actionsFor: (AppItem) -> DownloadActions,
    storeActions: DownloadActions,
    onAbout: () -> Unit,
    onDetails: (String) -> Unit,
    travel: @Composable (String) -> Modifier,
) {
    val context = LocalContext.current
    val showTabs = HomeTabs.showTabs(state.items)
    // Falls back to Apps if the experimental apps disappear from the catalog while that tab is open.
    val tab = if (experimentalTab && showTabs) HomeTab.Experimental else HomeTab.Apps
    val tabItems = HomeTabs.items(state.items, tab)
    // The store's own update belongs to the Apps tab only.
    val sections = HomeGrouping.group(tabItems, if (tab == HomeTab.Apps) state.storeUpdate else null)
    val pending = UpdateAll.pending(tabItems)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (state.updateAll != null || pending.size >= 2) {
                UpdateAllBar(
                    count = pending.size,
                    run = state.updateAll,
                    onUpdateAll = { if (canInstall(context)) vm.updateAll(experimental = tab == HomeTab.Experimental) else askInstallPermission(context) },
                    onCancel = vm::cancelUpdateAll,
                )
            }
        },
    ) { padding ->
        // Keeps "Checked 4 min ago" fresh while the screen is open.
        val now by produceState(System.currentTimeMillis()) {
            while (true) {
                delay(30_000)
                value = System.currentTimeMillis()
            }
        }
        PullToRefreshBox(
            isRefreshing = state.loading,
            onRefresh = vm::refresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = if (tab == HomeTab.Experimental) experimentalList else appsList,
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                item(key = "header") {
                    HomeHeader(checkedText = TimeText.checked(now, state.checkedAtMillis), onAbout = onAbout)
                }
                if (showTabs) {
                    item(key = "tabs") {
                        HomeTabRow(
                            selected = tab,
                            updates = HomeTab.entries.associateWith { HomeTabs.updateCount(state.items, it, state.storeUpdate) },
                            onSelect = onTab,
                        )
                    }
                    if (tab == HomeTab.Experimental) item(key = "experimental-notice") { ExperimentalNotice() }
                }
                if (!installAllowed) {
                    item(key = "install-permission") {
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            InstallPermissionCard(onAllow = { askInstallPermission(context) })
                        }
                    }
                }
                state.error?.let { error ->
                    item(key = "error") {
                        Text(
                            error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                }
                if (state.items.isNotEmpty() && tabItems.isEmpty()) {
                    item(key = "empty-tab") { Text("Nothing here yet.", modifier = Modifier.padding(24.dp)) }
                }
                if (state.items.isEmpty() && !state.loading && state.error == null) {
                    item(key = "empty") {
                        Text("No apps in the store yet.", modifier = Modifier.padding(24.dp))
                    }
                }
                if (sections.updates.isNotEmpty()) {
                    item(key = "updates-header") {
                        SectionHeader("Updates", sections.updates.size)
                    }
                    item(key = "updates") {
                        GroupCard {
                            sections.updates.forEachIndexed { index, row ->
                                if (index > 0) RowDivider()
                                when (row) {
                                    is HomeRow.App -> AppRow(
                                        row.item,
                                        onOpen = { vm.openApp(row.item) },
                                        actions = actionsFor(row.item),
                                        onDetails = { onDetails(row.item.app.packageName) },
                                        iconModifier = travel(row.item.app.packageName),
                                    )
                                    is HomeRow.Store -> StoreRow(
                                        row.release,
                                        state.storeDownload,
                                        storeActions,
                                        onOpen = onAbout,
                                        onDetails = { onDetails(BuildConfig.APPLICATION_ID) },
                                    )
                                }
                            }
                        }
                    }
                }
                if (sections.installed.isNotEmpty()) {
                    item(key = "installed-header") { SectionHeader("Installed", sections.installed.size) }
                    item(key = "installed") {
                        GroupCard {
                            sections.installed.forEachIndexed { index, item ->
                                if (index > 0) RowDivider()
                                AppRow(
                                    item,
                                    onOpen = { vm.openApp(item) },
                                    actions = actionsFor(item),
                                    onDetails = { onDetails(item.app.packageName) },
                                    iconModifier = travel(item.app.packageName),
                                )
                            }
                        }
                    }
                }
                if (sections.notInstalled.isNotEmpty()) {
                    item(key = "not-installed-header") { SectionHeader("Not installed", sections.notInstalled.size) }
                    item(key = "not-installed") {
                        GroupCard {
                            sections.notInstalled.forEachIndexed { index, item ->
                                if (index > 0) RowDivider()
                                AppRow(
                                    item,
                                    onOpen = { vm.openApp(item) },
                                    actions = actionsFor(item),
                                    onDetails = { onDetails(item.app.packageName) },
                                    iconModifier = travel(item.app.packageName),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InstallPermissionCard(onAllow: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Allow installing apps", style = MaterialTheme.typography.titleMedium)
            Text(
                "Android asks you once to let App Store install apps. Turn on " +
                    "\"Allow from this source\", then come back.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = onAllow) { Text("Allow") }
        }
    }
}

/**
 * The app's icon, rounded. An installed app shows its own icon; otherwise the icon is downloaded
 * from the store repo. With neither, nothing is drawn, which is how the list looked before icons.
 */
@Composable
fun AppIcon(item: AppItem, size: Dp, modifier: Modifier = Modifier, placeholder: Boolean = false) {
    val context = LocalContext.current
    val packageName = item.app.packageName
    val installed = remember(packageName, item.installedVersion) {
        if (item.installedVersion != null) AppIcons.installed(context, packageName, item.installedVersion) else null
    }
    val downloaded by produceState<Bitmap?>(initialValue = AppIcons.cachedRemote(item.app), packageName, item.app.icon, installed == null) {
        if (installed == null) value = AppIcons.remote(context.applicationContext, item.app)
    }
    val bitmap = installed ?: downloaded
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = modifier.size(size).clip(RoundedCornerShape(size * 0.22f)),
        )
    } else if (placeholder) {
        // No icon yet (or none in the store repo): the app's first letter on a soft tile.
        Box(
            modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                item.app.name.take(1).uppercase(),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

/**
 * Where a download and install are up to: the step in words, the amount downloaded, a bar, and the
 * button that fits (Cancel while it can still be stopped, Retry and Dismiss after a failure).
 */
@Composable
fun DownloadStatus(state: DownloadState, actions: DownloadActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (state is DownloadState.Failed) {
            Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.onStart) { IconLabel(StoreIcons.Refresh, "Retry") }
                TextButton(onClick = actions.onDismiss) { Text("Dismiss") }
            }
        } else if (state == DownloadState.Confirm) {
            Text(DownloadText.line(state), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.onConfirm) { Text("Install") }
                TextButton(onClick = actions.onCancel) { Text("Cancel") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(DownloadText.line(state), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                if (state is DownloadState.Downloading || state is DownloadState.Queued) {
                    TextButton(onClick = actions.onCancel) { Text("Cancel") }
                }
            }
            if (state !is DownloadState.Queued) {
                val bar = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                val fraction = DownloadText.fraction(state)
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, modifier = bar)
                } else {
                    LinearProgressIndicator(modifier = bar) // size unknown, or waiting on Android: keeps moving
                }
            }
        }
    }
}

/** What the buttons under a download do: start (or retry), cancel, clear a failure, open Android's confirm screen. */
class DownloadActions(
    val onStart: () -> Unit,
    val onCancel: () -> Unit,
    val onDismiss: () -> Unit,
    val onConfirm: () -> Unit,
)

/** A small icon followed by text, for buttons and headings. */
@Composable
private fun IconLabel(icon: ImageVector, text: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(text)
}

/** The latest release's notes as plain text, or null when there are none worth showing. */
internal fun whatsNew(item: AppItem): String? =
    item.release?.notes?.let { ReleaseNotes.clean(it) }?.takeIf { it.isNotBlank() }

private fun canInstall(context: android.content.Context): Boolean =
    context.packageManager.canRequestPackageInstalls()

private fun askInstallPermission(context: android.content.Context) {
    Toast.makeText(context, "Turn on \"Allow from this source\", then come back", Toast.LENGTH_LONG).show()
    context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
    )
}
