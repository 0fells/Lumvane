package com.lumvane.android.importer

import android.app.Activity
import android.content.Intent
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.lumvane.android.ui.scanner.QrScanActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QrScannerTest {
    @Test fun scannerUsesLumvaneActivityAndOnlyQrFormat() {
        val intent = ScanContract().createIntent(RuntimeEnvironment.getApplication(), QrImages.scanOptions("Scan"))
        assertEquals(QrScanActivity::class.java.name, intent.component?.className)
        assertEquals("QR_CODE", intent.getStringExtra(Intents.Scan.FORMATS))
        assertFalse(intent.getBooleanExtra(Intents.Scan.BEEP_ENABLED, true))
        assertFalse(intent.getBooleanExtra(Intents.Scan.ORIENTATION_LOCKED, true))
    }
    @Test fun scannerResultPreservesConnectionParameters() {
        val text = "vless://00000000-0000-4000-8000-000000000001@192.0.2.1:443?security=reality&flow=xtls-rprx-vision#Phone"
        val intent = Intent().putExtra(Intents.Scan.RESULT, text).putExtra(Intents.Scan.RESULT_FORMAT, "QR_CODE")
        assertEquals(text, ScanContract().parseResult(Activity.RESULT_OK, intent).contents)
        assertNull(ScanContract().parseResult(Activity.RESULT_CANCELED, null).contents)
    }
    @Test fun qrImageRoundTripPreservesUtf8AndParameters() {
        val text = "hysteria2://example@192.0.2.1:443?obfs=salamander&obfs-password=sample#Телефон"
        val bitmap = QrImages.render(text)
        try { assertEquals(text, QrImages.decode(bitmap)) } finally { bitmap.recycle() }
    }
}
