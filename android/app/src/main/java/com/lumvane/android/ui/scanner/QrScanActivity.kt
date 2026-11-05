package com.lumvane.android.ui.scanner

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.zxing.BarcodeFormat
import com.google.zxing.DecodeHintType
import com.google.zxing.ResultPoint
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.journeyapps.barcodescanner.Size
import com.lumvane.android.R
import com.lumvane.android.data.ThemeMode
import com.lumvane.android.importer.QrImages
import com.lumvane.android.ui.LocaleHelper
import com.lumvane.android.ui.theme.LumvaneTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class QrScanActivity : ComponentActivity() {
    private val delivered = AtomicBoolean()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(LocaleHelper.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = when (LocaleHelper.theme(this)) {
                ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            LumvaneTheme(darkTheme = dark) { Scanner() }
        }
    }

    private fun complete(text: String) {
        if (text.isBlank() || !delivered.compareAndSet(false, true)) return
        setResult(RESULT_OK, Intent().putExtra(Intents.Scan.RESULT, text)
            .putExtra(Intents.Scan.RESULT_FORMAT, BarcodeFormat.QR_CODE.name))
        finish()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Scanner() {
        var permission by remember { mutableStateOf(cameraPermission()) }
        var denied by rememberSaveable { mutableStateOf(false) }
        var torch by rememberSaveable { mutableStateOf(false) }
        var cameraError by remember { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        var readingImage by remember { mutableStateOf(false) }
        val hasCamera = remember { packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
        val hasFlash = remember { packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH) }
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permission = it
            denied = !it
        }
        val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                readingImage = true
                try {
                    val text = withContext(Dispatchers.IO) { runCatching { QrImages.decode(this@QrScanActivity, uri) }.getOrNull() }
                    if (text.isNullOrBlank()) snackbar.showSnackbar(getString(R.string.qr_image_not_found)) else complete(text)
                } finally { readingImage = false }
            }
        }
        LaunchedEffect(Unit) {
            if (hasCamera && !permission && !denied) requestPermission.launch(Manifest.permission.CAMERA)
        }
        DisposableEffect(Unit) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) permission = cameraPermission()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(stringResource(R.string.add_scan_qr)) }, navigationIcon = {
                    IconButton(onClick = { finish() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_close))
                    }
                })
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Text(stringResource(R.string.add_scan_prompt), style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center)
                Box(Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)),
                    contentAlignment = Alignment.Center) {
                    if (hasCamera && permission && !cameraError) {
                        key(retry) { Camera(torch, !readingImage, ::complete, { cameraError = true }) }
                    } else {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Box(Modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                                Text(stringResource(when {
                                    !hasCamera -> R.string.qr_no_camera
                                    cameraError -> R.string.qr_camera_error
                                    else -> R.string.qr_camera_permission
                                }), textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
                if (hasCamera && !permission) {
                    Button(onClick = {
                        if (denied && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + packageName)))
                        } else requestPermission.launch(Manifest.permission.CAMERA)
                    }) { Text(stringResource(R.string.qr_allow_camera)) }
                }
                if (cameraError) {
                    OutlinedButton(onClick = { torch = false; retry++; cameraError = false }) {
                        Text(stringResource(R.string.qr_retry_camera))
                    }
                }
                if (hasFlash && permission && !cameraError) {
                    OutlinedButton(onClick = { torch = !torch }, enabled = !readingImage) {
                        Icon(if (torch) Icons.Filled.FlashlightOff else Icons.Filled.FlashlightOn, null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (torch) R.string.qr_flash_off else R.string.qr_flash_on))
                    }
                }
                OutlinedButton(onClick = { pickImage.launch(arrayOf("image/*")) }, enabled = !readingImage) {
                    if (readingImage) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.Image, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.qr_choose_image))
                }
                Text(stringResource(R.string.qr_scan_hint), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }

    private fun cameraPermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @Composable
    private fun Camera(torch: Boolean, active: Boolean, onResult: (String) -> Unit, onError: () -> Unit) {
        val context = LocalContext.current
        val resultCallback by rememberUpdatedState(onResult)
        val errorCallback by rememberUpdatedState(onError)
        val scanner = remember(context) {
            DecoratedBarcodeView(context).apply {
                setStatusText("")
                viewFinder.setLaserVisibility(false)
                val side = (220 * resources.displayMetrics.density).toInt()
                barcodeView.framingRectSize = Size(side, side)
                barcodeView.decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE),
                    mapOf(DecodeHintType.TRY_HARDER to true), "UTF-8", Intents.Scan.MIXED_SCAN)
                barcodeView.addStateListener(object : CameraPreview.StateListener {
                    override fun previewSized() {}
                    override fun previewStarted() {}
                    override fun previewStopped() {}
                    override fun cameraClosed() {}
                    override fun cameraError(error: Exception?) { errorCallback() }
                })
                decodeSingle(object : BarcodeCallback {
                    override fun barcodeResult(result: BarcodeResult?) { result?.text?.let(resultCallback) }
                    override fun possibleResultPoints(resultPoints: List<ResultPoint>?) {}
                })
            }
        }
        AndroidView(factory = { scanner }, modifier = Modifier.fillMaxSize(), update = {
            if (torch) it.setTorchOn() else it.setTorchOff()
        })
        DisposableEffect(scanner, active) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> if (active) scanner.resume() else scanner.pause()
                    Lifecycle.Event.ON_PAUSE -> scanner.pause()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            if (active && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) scanner.resume() else scanner.pause()
            onDispose { lifecycle.removeObserver(observer); scanner.pause() }
        }
    }
}
