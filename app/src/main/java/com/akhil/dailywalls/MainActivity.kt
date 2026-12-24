package com.akhil.dailywalls

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import java.time.LocalDateTime

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Scheduler.ensure(this)
        History.cleanup(this)
        val sp = Prefs.sp(this)
        // Opening the app also catches up if midnight's change hasn't happened yet.
        if (Daily.isNewDay(this)) {
            Prefs.setBusy(this, true)
            val app = applicationContext
            Thread {
                try { Daily.changeNowIfNewDay(app) } catch (_: Throwable) { } finally {
                    if (!Daily.isNewDay(app) || Engine.poolCount(app) > 0) Prefs.setBusy(app, false)
                    WallWidget.refresh(app)
                }
            }.start()
        }
        if (Engine.poolCount(this) < 3 && !NextService.start(this, NextService.FILL)) Scheduler.refill(this)
        // Redraw the widget so its Next button uses the new, sleep-proof path.
        WallWidget.refresh(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        setContent {
            val scheme = dynamicDarkColorScheme(this).copy(
                background = Color(0xFF0D0D10), surface = Color(0xFF0D0D10)
            )
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    var screen by remember { mutableStateOf("home") }
                    BackHandler(enabled = screen != "home") { screen = if (screen == "settings") "home" else "settings" }
                    when (screen) {
                        "settings" -> SettingsScreen(onBack = { screen = "home" }, open = { screen = it })
                        "themes" -> SubPage("Themes", onBack = { screen = "settings" }) { ThemesSection(onChanged = { Engine.clearPool(this@MainActivity); Scheduler.refill(this@MainActivity) }) }
                        "taste" -> SubPage("Your taste", onBack = { screen = "settings" }) { TastePage() }
                        else -> Home(onSettings = { screen = "settings" })
                    }
                }
            }
        }
    }
}

private val White70 = Color.White.copy(alpha = 0.72f)
private val Heart = Color(0xFFFF3040)

private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

private fun timeLeft(): Pair<String, Float> {
    val now = LocalDateTime.now()
    val mins = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).toMinutes()
    val text = if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
    return text to (1f - mins / 1440f).coerceIn(0f, 1f)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Home(onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val sp = remember { Prefs.sp(ctx) }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }

    // Re-read state whenever settings change, the screen comes back, or every 30 s for the countdown.
    val listener = remember { SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tick++ } }
    DisposableEffect(Unit) {
        sp.registerOnSharedPreferenceChangeListener(listener)
        onDispose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }

    val t = tick
    val theme = remember(t) { sp.getString("curTheme", null) }
    val busy = remember(t) { Prefs.isBusy(ctx) }
    val liked = remember(t) { sp.getBoolean("curLiked", false) }
    val day = remember(t) { sp.getInt("day", 1) }
    val size = remember(t) { sp.getString("curSize", "") ?: "" }
    val upNext = remember(t) { Engine.upNext(ctx) }
    val ready = remember(t) { Engine.poolCount(ctx) }
    val stamp = remember(t) { Engine.currentFile(ctx).lastModified() }

    val hero by produceState<ImageBitmap?>(null, stamp) {
        value = withContext(Dispatchers.IO) {
            val f = Engine.currentFile(ctx)
            if (f.exists()) BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 2 })
                ?.asImageBitmap() else null
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = 18.dp, vertical = 8.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Daily Walls", fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                Text("A new 4K wallpaper every night", fontSize = 13.sp, color = White70)
            }
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable { onSettings() },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.Settings, "Settings", tint = Color.White, modifier = Modifier.size(22.dp)) }
        }

        // ---------- Hero: today's wallpaper ----------
        Box(
            Modifier.fillMaxWidth().height(480.dp).clip(RoundedCornerShape(30.dp)).background(Color(0xFF1A1A1F))
        ) {
            hero?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.35f), 0.2f to Color.Transparent,
                        0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f)
                    )
                )
            )
            Row(Modifier.align(Alignment.TopStart).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Tag("4K")
                if (size.isNotEmpty()) Tag(size)
            }
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(20.dp)) {
                Text("DAY $day", fontSize = 12.sp, letterSpacing = 1.5.sp, color = White70)
                Text(
                    theme ?: "No wallpaper yet", fontSize = 26.sp, fontWeight = FontWeight.SemiBold,
                    color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (upNext != null) "Up next · $upNext" else "",
                        fontSize = 13.sp, color = White70, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    HeartButton(liked) {
                        if (theme == null) return@HeartButton
                        val now = !liked
                        sp.edit().putBoolean("curLiked", now).commit()
                        WallWidget.refresh(ctx)
                        scope.launch {
                            val msg = withContext(Dispatchers.IO) { WallWidget.likeWork(ctx, now) }
                            toast(ctx, msg)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Box(
                        Modifier.size(56.dp).clip(CircleShape).background(Color.White)
                            .clickable(enabled = !busy) {
                                if (Engine.poolCount(ctx) > 0) {
                                    scope.launch(Dispatchers.IO) { WallWidget.nextNow(ctx) }
                                } else WallWidget.nextWork(ctx)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(painterResource(R.drawable.ic_next), "Next wallpaper", tint = Color(0xFF111111), modifier = Modifier.size(26.dp))
                    }
                }
            }
            if (busy) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp)
                        Spacer(Modifier.height(12.dp))
                        Text(if (ready > 0) "Setting wallpaper…" else "Finding a 4K wallpaper…", color = Color.White)
                    }
                }
            }
        }

        // ---------- Countdown ----------
        val (left, progress) = remember(t) { timeLeft() }
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Next wallpaper in", fontSize = 13.sp, color = White70)
                    Text(left, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                }
                Text("changes after\n12:00 AM", fontSize = 12.sp, color = White70, lineHeight = 15.sp)
            }
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { progress }, modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary, trackColor = Color.White.copy(alpha = 0.1f)
            )
        }

        // ---------- Recent ----------
        val history = remember(t) { History.list(ctx) }
        var pick by remember { mutableStateOf<History.Item?>(null) }
        if (history.isNotEmpty()) {
            Section("Recent")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(history, key = { it.id }) { item -> HistoryThumb(item) { pick = item } }
            }
        }
        pick?.let { item ->
            AlertDialog(
                onDismissRequest = { pick = null },
                title = { Text("Use this one again?") },
                text = { Text(item.theme + " · downloads it again from Pinterest") },
                confirmButton = {
                    TextButton(onClick = {
                        pick = null
                        scope.launch {
                            val ok = Engine.reapply(ctx, item)
                            toast(ctx, if (ok) "Wallpaper set" else "Couldn't set it")
                        }
                    }) { Text("Set wallpaper") }
                },
                dismissButton = { TextButton(onClick = { pick = null }) { Text("Cancel") } }
            )
        }

        Spacer(Modifier.height(28.dp))
        Text(
            "Daily Walls · build ${Updater.currentBuild(ctx)}", fontSize = 12.sp, color = White70.copy(alpha = 0.5f),
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun HeartButton(liked: Boolean, onClick: () -> Unit) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(liked) {
        if (liked) {
            scale.snapTo(0.5f)
            scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = 380f))
        }
    }
    Box(
        Modifier.size(56.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.16f)).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            if (liked) "Unlike" else "Like",
            tint = if (liked) Heart else Color.White,
            modifier = Modifier.size(28.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        )
    }
}

@Composable
private fun Tag(text: String) {
    Surface(shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.4f)) {
        Text(text, fontSize = 11.sp, color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
private fun Chip(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color) {
    Surface(shape = RoundedCornerShape(50), color = Color.White.copy(alpha = 0.07f)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, fontSize = 13.sp, color = Color.White)
        }
    }
}

@Composable
private fun Section(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        shape = RoundedCornerShape(22.dp),
        color = Color.White.copy(alpha = 0.06f)
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

@Composable
private fun HistoryThumb(item: History.Item, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, item.id) {
        value = withContext(Dispatchers.IO) {
            val f = History.thumb(ctx, item)
            if (f.exists()) BitmapFactory.decodeFile(f.path)?.asImageBitmap() else null
        }
    }
    Column(Modifier.width(96.dp)) {
        Box(Modifier.width(96.dp).height(200.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF1A1A1F)).clickable { onClick() }) {
            img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (item.liked) Icon(
                Icons.Filled.Favorite, null, tint = Heart,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(16.dp)
            )
        }
        Text(item.theme, fontSize = 12.sp, color = White70, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp))
    }
}

@Composable
private fun ThemesSection(onChanged: () -> Unit) {
    val ctx = LocalContext.current
    var rows by remember { mutableStateOf(Themes.rows(ctx)) }
    var adding by remember { mutableStateOf(false) }
    fun save(new: List<Themes.Row>) {
        if (new.none { it.enabled }) { toast(ctx, "Keep at least one theme on"); return }
        rows = new
        Themes.saveRows(ctx, new)
        onChanged()
    }
    Section("Your themes", action = "+ Add") { adding = true }
    Text("${rows.count { it.enabled }} of ${rows.size} on · one per day, in this order", fontSize = 13.sp, color = White70)
    Card {
        rows.forEachIndexed { i, r ->
            if (i > 0) HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, fontSize = 15.sp, color = if (r.enabled) Color.White else White70)
                    Text(r.query, fontSize = 12.sp, color = White70.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Switch(checked = r.enabled, onCheckedChange = { on ->
                    save(rows.mapIndexed { j, x -> if (j == i) x.copy(enabled = on) else x })
                })
                Box(
                    Modifier.size(40.dp).clip(CircleShape).clickable { save(rows.filterIndexed { j, _ -> j != i }) },
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Filled.Delete, "Delete", tint = White70, modifier = Modifier.size(20.dp)) }
            }
        }
        TextButton(onClick = {
            Prefs.sp(ctx).edit().remove("themes").apply()
            rows = Themes.rows(ctx)
            onChanged()
        }) { Text("Reset to default themes") }
    }
    if (adding) {
        var name by remember { mutableStateOf("") }
        var words by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add a theme") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, placeholder = { Text("Waterfalls") }, singleLine = true)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(words, { words = it }, label = { Text("Pinterest search words") }, placeholder = { Text("waterfall jungle") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) {
                        save(rows + Themes.Row(name.trim(), words.ifBlank { name }.trim(), true))
                        adding = false
                    }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun AppSection(t: Int) {
    val ctx = LocalContext.current
    val sp = remember { Prefs.sp(ctx) }
    val scope = rememberCoroutineScope()
    val batteryOk = remember(t) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val canInstall = remember(t) { Updater.canInstall(ctx) }
    val build = remember { Updater.currentBuild(ctx) }
    val latest = remember(t) { sp.getInt("latestBuild", 0) }
    val updError = remember(t) { sp.getString("updateError", null) }
    var updStatus by remember { mutableStateOf<String?>(null) }
    var updating by remember { mutableStateOf(false) }

    Card {
        SettingRow(
            icon = if (batteryOk) Icons.Filled.CheckCircle else Icons.Filled.Warning,
            iconTint = if (batteryOk) Color(0xFF5DCAA5) else Color(0xFFEF9F27),
            title = "Midnight change",
            subtitle = if (batteryOk) "Allowed to run in the background" else "Samsung may block it. Allow background use.",
            button = if (batteryOk) null else "Allow"
        ) {
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(vertical = 6.dp))
        SettingRow(
            icon = Icons.Filled.Refresh,
            iconTint = MaterialTheme.colorScheme.primary,
            title = "Updates",
            subtitle = updStatus ?: updError ?: when {
                latest > build -> "New version ready (build $latest)"
                else -> "Build $build · checks automatically twice a day"
            },
            button = when {
                updating -> null
                !canInstall -> "Allow"
                latest > build -> "Install"
                else -> "Check"
            }
        ) {
            if (!canInstall) {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
                return@SettingRow
            }
            updating = true
            updStatus = "Checking…"
            scope.launch {
                updStatus = withContext(Dispatchers.IO) {
                    try {
                        val info = Updater.check(ctx)
                        when {
                            info == null -> "You're on the latest version"
                            Updater.downloadAndInstall(ctx, info) -> "Installing build ${info.build}…"
                            else -> "Download failed. Try again."
                        }
                    } catch (e: Exception) {
                        e.message ?: "Couldn't check"
                    }
                }
                updating = false
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(vertical = 6.dp))
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(vertical = 6.dp))
        SettingRow(
            icon = Icons.Filled.Lock, iconTint = White70, title = "Safety",
            subtitle = "Images only from Pinterest's servers, checked and re-saved as clean JPEGs. Nothing downloaded is ever run."
        )
    }
}

@Composable
private fun SettingRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    button: String? = null,
    onButton: () -> Unit = {}
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = iconTint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = Color.White)
            Text(subtitle, fontSize = 12.sp, color = White70, lineHeight = 16.sp)
        }
        if (button != null) {
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onButton, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)) { Text(button) }
        }
    }
}


// ---------------- Settings ----------------

@Composable
private fun SubPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.systemBars).padding(horizontal = 18.dp, vertical = 8.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).clickable { onBack() }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.ArrowBack, "Back", tint = Color.White)
            }
            Spacer(Modifier.width(6.dp))
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        }
        content()
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 6.dp, top = 22.dp, bottom = 8.dp))
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = Color.White.copy(alpha = 0.06f)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { content() }
    }
}

@Composable
private fun Divider() = HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

/** A tappable row: title, subtitle, and whatever goes on the right (arrow, switch, value). */
@Composable
private fun Item(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable { onClick() } else it }.padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, color = Color.White)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = White70, lineHeight = 17.sp)
        }
        trailing()
    }
}

@Composable
private fun Arrow() = Icon(Icons.Filled.KeyboardArrowRight, null, tint = White70)

@Composable
private fun SettingsScreen(onBack: () -> Unit, open: (String) -> Unit) {
    val ctx = LocalContext.current
    val sp = remember { Prefs.sp(ctx) }
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val t = tick
    SubPage("Settings", onBack) {
        // Wallpaper
        Group("Wallpaper") {
            var mood by remember { mutableStateOf(Taste.mood(ctx)) }
            var open1 by remember { mutableStateOf(false) }
            Item("Mood", "Shapes which wallpapers it picks", onClick = { open1 = true }) {
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(mood.label, fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                        Icon(Icons.Filled.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    DropdownMenu(expanded = open1, onDismissRequest = { open1 = false }) {
                        Taste.Mood.values().forEach { m ->
                            DropdownMenuItem(text = { Text(m.label) }, onClick = {
                                open1 = false
                                if (m != mood) {
                                    mood = m; Taste.setMood(ctx, m); Engine.clearPool(ctx); Scheduler.refill(ctx)
                                }
                            }, trailingIcon = { if (m == mood) Icon(Icons.Filled.CheckCircle, null) })
                        }
                    }
                }
            }
            Divider()
            val rows = remember(t) { Themes.rows(ctx) }
            Item("Themes", "${rows.count { it.enabled }} of ${rows.size} on · one per day", onClick = { open("themes") }) { Arrow() }
            Divider()
            Item("Changes at", "Every night, just after midnight") { Text("12:00 AM", fontSize = 14.sp, color = White70) }
            Divider()
            var quality by remember { mutableStateOf(sp.getString("quality", "uhd") ?: "uhd") }
            var openQ by remember { mutableStateOf(false) }
            Item("Quality", "Upright, phone-shaped images only", onClick = { openQ = true }) {
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (quality == "qhd") "Quad HD+" else "4K only", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                        Icon(Icons.Filled.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    DropdownMenu(expanded = openQ, onDismissRequest = { openQ = false }) {
                        listOf("uhd" to "4K only (2160 × 3840+)", "qhd" to "Quad HD or better (1440 × 2560+)").forEach { (k, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                openQ = false
                                if (k != quality) { quality = k; sp.edit().putString("quality", k).apply(); Engine.clearPool(ctx); Scheduler.refill(ctx) }
                            }, trailingIcon = { if (k == quality) Icon(Icons.Filled.CheckCircle, null) })
                        }
                    }
                }
            }
        }

        // Widget
        Group("Widget") {
            var spin by remember { mutableStateOf(sp.getBoolean("spin", true)) }
            Item("Spinning record", "Spins for a short while after each change, then rests") {
                Switch(checked = spin, onCheckedChange = {
                    spin = it; sp.edit().putBoolean("spin", it).apply(); WallWidget.refresh(ctx)
                })
            }
            Divider()
            var help by remember { mutableStateOf(false) }
            Item("How to add the widget", if (help) null else "Put it in your Spotify stack", onClick = { help = !help }) {
                Icon(if (help) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight, null, tint = White70)
            }
            if (help) Text(
                "1. Long-press your Spotify widget → Create stack.\n2. Add \"Daily Walls\" and \"Daily Walls · blank\".\n3. Tap the record cover to see what's up next.",
                fontSize = 13.sp, color = White70, lineHeight = 19.sp, modifier = Modifier.padding(bottom = 14.dp)
            )
        }

        // Taste
        Group("Your taste") {
            val likes = remember(t) { Taste.likes(ctx) }
            val avoids = remember(t) { Taste.avoids(ctx) }
            Item(
                "What it has learned",
                if (likes.isEmpty() && avoids.isEmpty()) "Nothing yet. Use ♡ and Next." else "${likes.size} likes · ${avoids.size} avoids",
                onClick = { open("taste") }
            ) { Arrow() }
        }

        // Status
        Group("Download status") {
            val log = remember(t) { sp.getString("fetchLog", null) }
            val at = remember(t) { sp.getLong("fetchLogAt", 0) }
            val ready = remember(t) { Engine.poolCount(ctx) }
            Item("Ready wallpapers", "Downloaded and waiting, so Next is instant") { Text("$ready of 3", fontSize = 14.sp, color = White70) }
            Divider()
            val ago = if (at == 0L) "" else " · " + android.text.format.DateUtils.getRelativeTimeSpanString(at).toString()
            Item("Last search", (log ?: "No searches yet") + ago)
            Divider()
            Item("Search again now", "Fills up the ready wallpapers", onClick = {
                Prefs.sp(ctx).edit().remove("refillFailAt").apply()
                if (!NextService.start(ctx, NextService.FILL)) Scheduler.refill(ctx)
                toast(ctx, "Searching Pinterest…")
            }) { Arrow() }
            Divider()
            val tapAt = remember(t) { sp.getLong("nextTapAt", 0) }
            val tapRes = remember(t) { sp.getString("nextResult", null) }
            val drawErr = remember(t) { sp.getString("drawError", null) }
            Item(
                "Last widget Next tap",
                (if (tapAt == 0L) "No taps received from the widget yet"
                else (tapRes ?: "") + " · " + android.text.format.DateUtils.getRelativeTimeSpanString(tapAt)) +
                    (if (drawErr != null) "\nWidget draw problem: $drawErr" else "")
            )
            Divider()
            val crashes = remember(t) { Crashes.summary(ctx) }
            Item("Crashes", crashes)
        }

        // App
        Text("App", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 6.dp, top = 22.dp, bottom = 8.dp))
        AppSection(t)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TastePage() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val t = tick
    val likes = remember(t) { Taste.likes(ctx) }
    val avoids = remember(t) { Taste.avoids(ctx) }
    Text("Tap ♡ on wallpapers you love and Next on ones you don't. It learns from both and skips look-alikes.",
        fontSize = 14.sp, color = White70, lineHeight = 20.sp, modifier = Modifier.padding(top = 8.dp))
    Group("Likes") {
        if (likes.isEmpty()) Text("Nothing yet", color = White70, modifier = Modifier.padding(vertical = 14.dp))
        else FlowRow(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            likes.forEach { Chip(it, Icons.Filled.Favorite, Heart) }
        }
    }
    Group("Avoids") {
        if (avoids.isEmpty()) Text("Nothing yet", color = White70, modifier = Modifier.padding(vertical = 14.dp))
        else FlowRow(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            avoids.forEach { Chip(it, Icons.Filled.Close, White70) }
        }
    }
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }, modifier = Modifier.padding(top = 12.dp)) { Text("Forget everything it learned") }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Reset your taste?") },
        text = { Text("Likes, avoids and look-alike memory will be cleared.") },
        confirmButton = { TextButton(onClick = { Taste.reset(ctx); confirm = false; tick++; toast(ctx, "Taste reset") }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}
