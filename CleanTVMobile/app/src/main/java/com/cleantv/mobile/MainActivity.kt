package com.cleantv.mobile

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cleantv.mobile.ir.PanasonicIrController
import com.cleantv.mobile.relay.StreamSource
import com.cleantv.mobile.service.CastRelayService
import com.cleantv.mobile.tv.PanasonicTvClient
import com.cleantv.mobile.tv.TvStatus
import com.cleantv.mobile.tv.getPhoneWifiIp
import com.cleantv.mobile.youtube.YouTubeStreamExtractor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val tvClient = PanasonicTvClient()
    private var relayService: CastRelayService? = null
    private var isBound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? CastRelayService.LocalBinder
            relayService = binder?.getService()
            isBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            relayService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intent = Intent(this, CastRelayService::class.java)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CleanTVApp(
                    tvClient = tvClient,
                    onCastStream = { source, title ->
                        startRelayAndCast(source, title)
                    },
                    onOpenMiracast = { openSystemMirroring() },
                )
            }
        }
    }

    override fun onDestroy() {
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onDestroy()
    }

    private fun startRelayAndCast(source: StreamSource, title: String) {
        val svcIntent = Intent(this, CastRelayService::class.java).apply {
            putExtra(CastRelayService.EXTRA_URL, source.url)
            putExtra(CastRelayService.EXTRA_REFERER, source.referer)
            putExtra(CastRelayService.EXTRA_UA, source.userAgent)
            putExtra(CastRelayService.EXTRA_COOKIE, source.cookie)
            putExtra(CastRelayService.EXTRA_TITLE, title)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent)
        } else {
            startService(svcIntent)
        }
        relayService?.updateSource(source, title)
    }

    private fun openSystemMirroring() {
        val intents = listOf(
            Intent("android.settings.WIFI_DISPLAY_SETTINGS"),
            Intent(Settings.ACTION_CAST_SETTINGS),
        )
        for (i in intents) {
            if (i.resolveActivity(packageManager) != null) {
                startActivity(i)
                return
            }
        }
        Toast.makeText(this, "Không tìm thấy mục Truyền màn hình trên máy này", Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanTVApp(
    tvClient: PanasonicTvClient,
    onCastStream: (StreamSource, String) -> Unit,
    onOpenMiracast: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val irController = remember { PanasonicIrController(context) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var tvIp by remember { mutableStateOf(tvClient.tvIp) }
    var tvStatus by remember { mutableStateOf(TvStatus(online = false)) }
    var vtvStream by remember { mutableStateOf<StreamSource?>(null) }
    var ytStream by remember { mutableStateOf<StreamSource?>(null) }
    var ytAutoCast by remember { mutableStateOf(true) }
    var lastYtVideoId by remember { mutableStateOf("") }
    var irVariantIndex by remember { mutableIntStateOf(0) }

    fun triggerSmartPower() {
        scope.launch {
            if (tvStatus.online) {
                val wifiOk = runCatching { tvClient.sendKey("NRC_POWER-ONOFF") }.isSuccess
                if (wifiOk) {
                    Toast.makeText(context, "Đã gửi lệnh Nguồn qua Wi-Fi", Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }
            irController.transmitPower(irVariantIndex)
                .onSuccess { v ->
                    Toast.makeText(context, "Đã phát IR: ${v.label}", Toast.LENGTH_SHORT).show()
                }
                .onFailure { err ->
                    Toast.makeText(context, err.message ?: "Lỗi phát IR", Toast.LENGTH_LONG).show()
                }
        }
    }

    LaunchedEffect(tvIp) {
        tvClient.tvIp = tvIp
        while (true) {
            tvStatus = tvClient.getStatus()
            delay(5000)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0F172A)),
                title = {
                    Column {
                        Text("CleanTV", fontWeight = FontWeight.Bold)
                        Text(
                            text = if (tvStatus.online) {
                                "TV Online ($tvIp) • ${tvStatus.transportState}"
                            } else {
                                "TV Offline ($tvIp)"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (tvStatus.online) Color(0xFF22C55E) else Color(0xFFEF4444),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { triggerSmartPower() }) {
                        Icon(
                            Icons.Default.PowerSettingsNew,
                            contentDescription = "Bật/Tắt TV (IR/Wi-Fi)",
                            tint = if (tvStatus.online) Color(0xFF22C55E) else Color(0xFFF97316),
                        )
                    }
                    IconButton(onClick = {
                        scope.launch {
                            val found = tvClient.discoverTvIp()
                            if (found != null) {
                                tvIp = found
                                tvClient.tvIp = found
                                Toast.makeText(context, "Tìm thấy TV: $found", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Không tìm thấy TV qua SSDP", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Tìm TV")
                    }
                    IconButton(onClick = onOpenMiracast) {
                        Icon(Icons.Default.Cast, contentDescription = "Mirror màn hình")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0F172A)) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.LiveTv, contentDescription = null) },
                    label = { Text("VTVgo") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.OndemandVideo, contentDescription = null) },
                    label = { Text("YouTube") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.SettingsRemote, contentDescription = null) },
                    label = { Text("Điều khiển") },
                )
            }
        },
    ) { padding ->
        fun castSource(
            src: StreamSource,
            title: String,
            latestStreamProvider: () -> StreamSource? = { src },
            showToast: Boolean = true,
        ) {
            scope.launch {
                var activeSrc = src
                for (attempt in 0..2) {
                    try {
                        onCastStream(activeSrc, title)
                        val phoneIp = getPhoneWifiIp()
                        val isHls = activeSrc.url.contains(".m3u8", ignoreCase = true)
                        val target = if (isHls) {
                            "http://$phoneIp:8088/live.ts"
                        } else {
                            "http://$phoneIp:8088/proxy"
                        }
                        val mime = if (isHls) "video/vnd.dlna.mpeg-tts" else "video/mp4"
                        tvClient.castStream(target, mime, title)
                        if (showToast && attempt == 0) {
                            Toast.makeText(context, "Đang phát $title lên TV!", Toast.LENGTH_SHORT).show()
                        }

                        // Watchdog: if TV drops back to STOPPED/NO_MEDIA_PRESENT within 3s (e.g. short intro/ad), retry latest stream
                        delay(3500)
                        val status = tvClient.getStatus()
                        val dropped = status.online &&
                            (status.transportState == "STOPPED" || status.transportState == "NO_MEDIA_PRESENT")
                        if (!dropped) break
                        activeSrc = latestStreamProvider() ?: activeSrc
                    } catch (e: Exception) {
                        if (attempt == 2) {
                            Toast.makeText(context, "Lỗi phát TV: ${e.message}", Toast.LENGTH_LONG).show()
                        } else {
                            delay(800)
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color(0xFF020617)),
        ) {
            EmbeddedWebTab(
                homeUrl = "https://vtvgo.vn/",
                defaultReferer = "https://vtvgo.vn/",
                visible = selectedTab == 0,
                detectedStream = vtvStream,
                autoCastEnabled = false,
                interceptMediaRequests = true,
                onStreamDetected = { vtvStream = it },
                onCastClick = { castSource(it, "VTVgo Live", latestStreamProvider = { vtvStream }) },
            )
            EmbeddedWebTab(
                homeUrl = "https://m.youtube.com/",
                defaultReferer = "https://m.youtube.com/",
                visible = selectedTab == 1,
                detectedStream = ytStream,
                autoCastEnabled = ytAutoCast,
                interceptMediaRequests = false,
                onToggleAutoCast = { ytAutoCast = !ytAutoCast },
                onPageUrlChanged = { pageUrl ->
                    val videoId = YouTubeStreamExtractor.extractVideoId(pageUrl) ?: return@EmbeddedWebTab
                    if (videoId == lastYtVideoId) return@EmbeddedWebTab
                    lastYtVideoId = videoId
                    scope.launch {
                        runCatching { YouTubeStreamExtractor.extractPlayableStream(videoId) }
                            .onSuccess { extracted ->
                                ytStream = extracted.source
                                if (ytAutoCast) {
                                    castSource(
                                        extracted.source,
                                        extracted.title,
                                        latestStreamProvider = { ytStream },
                                        showToast = true,
                                    )
                                }
                            }
                            .onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "Không tách được luồng YouTube: ${err.message}",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                    }
                },
                onStreamDetected = { ytStream = it },
                onCastClick = {
                    castSource(it, "YouTube", latestStreamProvider = { ytStream })
                },
            )
            if (selectedTab == 2) {
                RemoteAndMirrorTab(
                    tvIp = tvIp,
                    tvStatus = tvStatus,
                    onIpChange = { tvIp = it },
                    tvClient = tvClient,
                    irController = irController,
                    irVariantIndex = irVariantIndex,
                    onPowerClick = { triggerSmartPower() },
                    onTryNextIr = {
                        irVariantIndex = (irVariantIndex + 1) % irController.variants.size
                        irController.transmitPower(irVariantIndex)
                            .onSuccess { v ->
                                Toast.makeText(context, "Thử mã ${irVariantIndex + 1}/${irController.variants.size}: ${v.label}", Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { err ->
                                Toast.makeText(context, err.message ?: "Lỗi phát IR", Toast.LENGTH_LONG).show()
                            }
                    },
                    onOpenMiracast = onOpenMiracast,
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EmbeddedWebTab(
    homeUrl: String,
    defaultReferer: String,
    visible: Boolean,
    detectedStream: StreamSource?,
    autoCastEnabled: Boolean,
    interceptMediaRequests: Boolean = true,
    onToggleAutoCast: (() -> Unit)? = null,
    onPageUrlChanged: ((String) -> Unit)? = null,
    onStreamDetected: (StreamSource) -> Unit,
    onCastClick: (StreamSource) -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun silencePhonePlayer() {
        webViewRef?.evaluateJavascript(
            "(function(){document.querySelectorAll('video,audio').forEach(function(e){try{e.muted=true;e.pause();}catch(_){}});})();",
            null,
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                            super.doUpdateVisitedHistory(view, url, isReload)
                            if (!url.isNullOrBlank() && onPageUrlChanged != null) {
                                if (autoCastEnabled) silencePhonePlayer()
                                onPageUrlChanged(url)
                            }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            if (!url.isNullOrBlank() && onPageUrlChanged != null) {
                                if (autoCastEnabled) silencePhonePlayer()
                                onPageUrlChanged(url)
                            }
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            if (!interceptMediaRequests) {
                                return super.shouldInterceptRequest(view, request)
                            }
                            val reqUrl = request?.url?.toString().orEmpty()
                            val isAdOrPreview = reqUrl.contains("doubleclick", ignoreCase = true) ||
                                reqUrl.contains("googlesyndication", ignoreCase = true) ||
                                reqUrl.contains("adformat=", ignoreCase = true) ||
                                reqUrl.contains("oad=", ignoreCase = true) ||
                                reqUrl.contains("pagead", ignoreCase = true)
                            if (isAdOrPreview) {
                                return super.shouldInterceptRequest(view, request)
                            }
                            val isMedia = reqUrl.contains(".m3u8", ignoreCase = true) ||
                                reqUrl.contains(".mp4", ignoreCase = true)
                            if (isMedia) {
                                val headers = request?.requestHeaders.orEmpty()
                                val ua = headers["User-Agent"] ?: settings.userAgentString
                                val ref = headers["Referer"] ?: defaultReferer
                                val cookie = CookieManager.getInstance().getCookie(reqUrl).orEmpty()
                                view?.post {
                                    if (autoCastEnabled) {
                                        silencePhonePlayer()
                                    }
                                    onStreamDetected(
                                        StreamSource(
                                            url = reqUrl,
                                            referer = ref,
                                            userAgent = ua,
                                            cookie = cookie,
                                        ),
                                    )
                                }
                            }
                            return super.shouldInterceptRequest(view, request)
                        }
                    }
                    loadUrl(homeUrl)
                }
            },
            update = { webView ->
                webView.visibility = if (visible) View.VISIBLE else View.GONE
            },
        )

        if (visible && onToggleAutoCast != null) {
            FilterChip(
                selected = autoCastEnabled,
                onClick = onToggleAutoCast,
                label = {
                    Text(if (autoCastEnabled) "Tự phát TV: BẬT" else "Tự phát TV: TẮT")
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
            )
        }

        if (visible && detectedStream != null) {
            ExtendedFloatingActionButton(
                onClick = {
                    silencePhonePlayer()
                    onCastClick(detectedStream)
                },
                containerColor = Color(0xFF0284C7),
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
                icon = { Icon(Icons.Default.Cast, contentDescription = null) },
                text = { Text("Phát lên TV", fontWeight = FontWeight.Bold) },
            )
        }
    }
}

@Composable
fun RemoteAndMirrorTab(
    tvIp: String,
    tvStatus: TvStatus,
    onIpChange: (String) -> Unit,
    tvClient: PanasonicTvClient,
    irController: PanasonicIrController,
    irVariantIndex: Int,
    onPowerClick: () -> Unit,
    onTryNextIr: () -> Unit,
    onOpenMiracast: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sliderVol by remember(tvStatus.volume) {
        mutableFloatStateOf((tvStatus.volume ?: 20).toFloat())
    }
    var ipInput by remember(tvIp) { mutableStateOf(tvIp) }

    fun send(key: String) {
        scope.launch {
            runCatching { tvClient.sendKey(key) }
                .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("Mirroring màn hình (Miracast)", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Spacer(Modifier.height(6.dp))
                Text(
                    "Bật chế độ Mirroring trên TV Panasonic (Mạng → Cài đặt Mirroring), sau đó bấm nút bên dưới để ghép từ điện thoại.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFCBD5E1),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onOpenMiracast,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                ) {
                    Icon(Icons.Default.Cast, contentDescription = null)
                    Spacer(Modifier.padding(4.dp))
                    Text("Mở Truyền màn hình (Miracast)")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("Phát DLNA & Âm lượng", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { scope.launch { runCatching { tvClient.play() } } }, modifier = Modifier.weight(1f)) {
                        Text("Phát")
                    }
                    OutlinedButton(onClick = { scope.launch { runCatching { tvClient.pause() } } }, modifier = Modifier.weight(1f)) {
                        Text("Tạm dừng")
                    }
                    OutlinedButton(onClick = { scope.launch { runCatching { tvClient.stop() } } }, modifier = Modifier.weight(1f)) {
                        Text("Dừng")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Âm lượng: ${sliderVol.toInt()}")
                Slider(
                    value = sliderVol,
                    onValueChange = { sliderVol = it },
                    onValueChangeFinished = {
                        scope.launch { runCatching { tvClient.setVolume(sliderVol.toInt()) } }
                    },
                    valueRange = 0f..100f,
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Điều khiển Panasonic", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPowerClick, modifier = Modifier.weight(1f)) {
                        Text(if (tvStatus.online) "Nguồn (Wi-Fi)" else "Nguồn (IR)")
                    }
                    Button(onClick = { send("NRC_HOME-ONOFF") }, modifier = Modifier.weight(1f)) { Text("Home") }
                    Button(onClick = { send("NRC_RETURN-ONOFF") }, modifier = Modifier.weight(1f)) { Text("Trở về") }
                }
                OutlinedButton(onClick = onTryNextIr, modifier = Modifier.fillMaxWidth()) {
                    val hasIr = irController.hasIrEmitter()
                    Text(
                        if (hasIr) {
                            "Thử mã Nguồn IR khác (${irVariantIndex + 1}/${irController.variants.size})"
                        } else {
                            "Điện thoại không có mắt hồng ngoại (IR)"
                        },
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { send("NRC_UP-ONOFF") }, modifier = Modifier.weight(1f)) { Text("▲") }
                    Spacer(Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { send("NRC_LEFT-ONOFF") }, modifier = Modifier.weight(1f)) { Text("◀") }
                    Button(onClick = { send("NRC_ENTER-ONOFF") }, modifier = Modifier.weight(1f)) { Text("OK") }
                    Button(onClick = { send("NRC_RIGHT-ONOFF") }, modifier = Modifier.weight(1f)) { Text("▶") }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { send("NRC_DOWN-ONOFF") }, modifier = Modifier.weight(1f)) { Text("▼") }
                    Spacer(Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { send("NRC_VOLDOWN-ONOFF") }, modifier = Modifier.weight(1f)) { Text("Vol -") }
                    OutlinedButton(onClick = { send("NRC_MUTE-ONOFF") }, modifier = Modifier.weight(1f)) { Text("Tắt tiếng") }
                    OutlinedButton(onClick = { send("NRC_VOLUP-ONOFF") }, modifier = Modifier.weight(1f)) { Text("Vol +") }
                }
            }
        }

        Surface(color = Color(0xFF1E293B), shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("Địa chỉ IP TV", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = { ipInput = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = { onIpChange(ipInput.trim()) }) { Text("Lưu") }
                }
            }
        }
    }
}
