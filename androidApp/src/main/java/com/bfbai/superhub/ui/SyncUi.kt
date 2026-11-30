// Built with BFB.AI — Built For Benefits, by AI
package com.bfbai.superhub.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bfbai.superhub.service.tr
import com.bfbai.superhub.sync.DEFAULT_RELAY
import com.bfbai.superhub.sync.SyncManager
import com.bfbai.superhub.sync.SyncPrefs
import com.bfbai.superhub.utils.HistoryRepository

@Composable
private fun TField(
    value: String,
    hint: String,
    mono: Boolean = false,
    onChange: (String) -> Unit
) {
    val p = LocalPal.current

    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = TextStyle(
            color = p.text,
            fontSize = 13.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default
        ),
        cursorBrush = SolidColor(p.accent),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(p.card2)
                    .border(1.dp, p.stroke, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                if (value.isEmpty()) {
                    Text(hint, color = p.sub, fontSize = 13.sp)
                }
                inner()
            }
        }
    )
}

@Composable
private fun Dlg(
    title: String,
    ok: String,
    danger: Boolean,
    onOk: () -> Unit,
    onCancel: () -> Unit,
    body: @Composable () -> Unit
) {
    val p = LocalPal.current

    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = p.card,
        title = { Text(title, color = p.text) },
        text = { body() },
        confirmButton = {
            TextButton(onClick = onOk) {
                Text(
                    ok,
                    color = if (danger) p.danger else p.accent
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(t("إلغاء", "Cancel"), color = p.sub)
            }
        }
    )
}

// نسخ نص حساس: بيتعلّم كحساس وما بيتسجّلش في الرف
private fun copySensitive(
    ctx: Context,
    label: String,
    text: String
) {
    HistoryRepository.ignoreClipUntil =
        System.currentTimeMillis() + 4000

    val cm = ctx.getSystemService(
        Context.CLIPBOARD_SERVICE
    ) as ClipboardManager

    val clip = ClipData.newPlainText(label, text)

    if (Build.VERSION.SDK_INT >= 33) {
        val b = PersistableBundle()
        b.putBoolean("android.content.extra.IS_SENSITIVE", true)
        clip.description.extras = b
    }

    cm.setPrimaryClip(clip)
}

/** محتوى قسم المزامنة في الإعدادات */
@Composable
fun SyncContent() {
    val ctx = LocalContext.current
    val p = LocalPal.current

    SyncPrefs.init(ctx)

    val status by SyncManager.status.collectAsState()

    var tick by remember { mutableStateOf(0) }
    var dlg by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }

    val paired = remember(tick) {
        SyncPrefs.paired()
    }

    val enabled = remember(tick) {
        SyncPrefs.enabled
    }

    var nameText by remember(tick) {
        mutableStateOf(SyncPrefs.deviceName)
    }

    var urlText by remember(tick) {
        mutableStateOf(SyncPrefs.relayUrl)
    }

    LaunchedEffect(tick) {
        SyncManager.refresh()
    }

    fun toast(m: String) {
        Toast.makeText(ctx, m, Toast.LENGTH_LONG).show()
    }

    SwitchLine(
        t("تفعيل المزامنة", "Enable sync"),
        t(
            "النصوص والروابط والصور. أكواد التحقق ما بتتزامنش أبداً.",
            "Text, links and images. OTP codes are never synced."
        ),
        enabled
    ) {
        if (it && !SyncPrefs.paired()) {
            toast(tr("اربط جهاز الأول", "Pair a device first"))
        } else {
            SyncPrefs.enabled = it
            tick++
            SyncManager.restart()
        }
    }

    Text(
        t("الحالة: ", "Status: ") + status,
        color = p.accent,
        fontSize = 12.sp,
        modifier = Modifier.padding(vertical = 4.dp)
    )

    Text(
        t("اسم الجهاز", "Device name"),
        color = p.sub,
        fontSize = 12.sp,
        modifier = Modifier.padding(top = 8.dp)
    )

    TField(nameText, "Phone / Tablet") {
        nameText = it
        SyncPrefs.deviceName = it.take(24)
    }

    Text(
        t("سيرفر المزامنة عبر النت (ntfy)", "Internet relay server (ntfy)"),
        color = p.sub,
        fontSize = 12.sp,
        modifier = Modifier.padding(top = 8.dp)
    )

    TField(urlText, DEFAULT_RELAY, mono = true) {
        urlText = it
        SyncPrefs.relayUrl = it.trim()
    }

    Btn(t("استخدم الافتراضي (ntfy.sh)", "Use default (ntfy.sh)")) {
        SyncPrefs.relayUrl = DEFAULT_RELAY
        tick++
        SyncManager.restart()
    }

    if (!paired) {
        Btn(
            t(
                "إنشاء ربط جديد (على الجهاز الأول)",
                "Create new pairing (first device)"
            ),
            filled = true
        ) {
            SyncPrefs.newSecret()
            tick++
            dlg = "show"
        }

        Btn(
            t(
                "عندي كود ربط (على الجهاز التاني)",
                "I have a pairing code (second device)"
            )
        ) {
            input = ""
            dlg = "enter"
        }
    } else {
        Btn(t("عرض كود الربط", "Show pairing code")) {
            dlg = "show"
        }

        Btn(t("فك الربط", "Unpair"), danger = true) {
            dlg = "unpair"
        }
    }

    SwitchLine(
        t("نفس الواي فاي (مباشر)", "Same Wi-Fi (direct)"),
        null,
        SyncPrefs.lan
    ) {
        SyncPrefs.lan = it
        tick++
        SyncManager.restart()
    }

    SwitchLine(
        t("عبر النت", "Over the internet"),
        null,
        SyncPrefs.relay
    ) {
        SyncPrefs.relay = it
        tick++
        SyncManager.restart()
    }

    SwitchLine(
        t("مزامنة الصور", "Sync images"),
        t("لحد 4MB للصورة", "Up to 4MB per image"),
        SyncPrefs.images
    ) {
        SyncPrefs.images = it
        tick++
    }

    SwitchLine(
        t("حط النص الواصل في الحافظة", "Put received text on the clipboard"),
        t("عشان تلصقه على طول", "so you can paste it right away"),
        SyncPrefs.setClipboard
    ) {
        SyncPrefs.setClipboard = it
        tick++
    }

    Btn(t("إعادة الاتصال", "Reconnect")) {
        SyncManager.restart()
        toast(tr("جاري إعادة الاتصال", "Reconnecting"))
    }

    Btn(t("إرسال رسالة تجريبية", "Send a test message")) {
        if (SyncPrefs.enabled && SyncPrefs.paired()) {
            SyncManager.sendTest()
            toast(
                tr(
                    "اتبعتت. شوفها على الجهاز التاني",
                    "Sent. Check it on the other device"
                )
            )
        } else {
            toast(
                tr(
                    "فعّل المزامنة واربط الأول",
                    "Enable sync and pair first"
                )
            )
        }
    }

    Text(
        t("يدوي (احتياطي)", "Manual (backup)"),
        color = p.sub,
        fontSize = 12.sp,
        modifier = Modifier.padding(top = 10.dp)
    )

    Btn(
        t(
            "نسخ حزمة آخر 20 نص (مشفرة)",
            "Copy a pack of the last 20 texts (encrypted)"
        )
    ) {
        if (!SyncPrefs.paired()) {
            toast(tr("اربط الأول", "Pair first"))
        } else {
            copySensitive(
                ctx,
                "hubsync-pack",
                SyncManager.buildPack()
            )

            toast(
                tr(
                    "اتنسخت. الصقها على الجهاز التاني",
                    "Copied. Paste it on the other device"
                )
            )
        }
    }

    Btn(
        t(
            "استيراد حزمة من الحافظة",
            "Import a pack from the clipboard"
        )
    ) {
        val cm = ctx.getSystemService(
            Context.CLIPBOARD_SERVICE
        ) as ClipboardManager

        val txt = try {
            cm.primaryClip
                ?.getItemAt(0)
                ?.coerceToText(ctx)
                ?.toString()
        } catch (e: Exception) {
            null
        }

        val n = if (
            txt.isNullOrBlank() || !SyncPrefs.paired()
        ) {
            -1
        } else {
            SyncManager.importPack(txt)
        }

        toast(
            if (n >= 0) {
                tr("اتضاف $n عنصر", "Added $n items")
            } else {
                tr(
                    "الحزمة مش صالحة (أو مش مربوط)",
                    "Invalid pack (or not paired)"
                )
            }
        )
    }

    Spacer(Modifier.height(4.dp))

    Text(
        t(
            "الرسائل مشفّرة من جهاز لجهاز (AES-256)، وخدمة ntfy بتشوف بيانات مشفّرة بس. كود الربط هو المفتاح، فما تشاركوش مع حد.",
            "Messages are end-to-end encrypted (AES-256); ntfy only sees encrypted data. The pairing code is the key, do not share it."
        ),
        color = p.sub,
        fontSize = 11.sp
    )

    if (dlg == "show") {
        val code = SyncPrefs.pairingCode()

        Dlg(
            t("كود الربط", "Pairing code"),
            t("نسخ", "Copy"),
            false,
            {
                copySensitive(ctx, "hubsync-pair", code)

                toast(
                    tr(
                        "اتنسخ. الصقه على الجهاز التاني أو صفحة الويب",
                        "Copied. Paste it on the other device or web page"
                    )
                )

                dlg = ""
            },
            {
                dlg = ""
            }
        ) {
            Text(
                t(
                    "على الجهاز التاني: إعدادات ← المزامنة ← عندي كود ربط. وعلى الكمبيوتر الصق الكود في صفحة HubSync Web.",
                    "On the other device: Settings → Sync → I have a pairing code. On a PC, paste the code in the HubSync Web page."
                ),
                color = p.sub,
                fontSize = 12.sp
            )

            Spacer(Modifier.height(8.dp))

            Text(
                code,
                color = p.text,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 8
            )
        }
    }

    if (dlg == "enter") {
        Dlg(
            t("إدخال كود الربط", "Enter pairing code"),
            t("ربط", "Pair"),
            false,
            {
                if (SyncPrefs.applyPairingCode(input)) {
                    SyncPrefs.enabled = true
                    tick++
                    SyncManager.restart()

                    toast(
                        tr(
                            "اتربط وفعّلت المزامنة",
                            "Paired and sync enabled"
                        )
                    )

                    dlg = ""
                } else {
                    toast(
                        tr(
                            "الكود مش صالح",
                            "Invalid code"
                        )
                    )
                }
            },
            {
                dlg = ""
            }
        ) {
            TField(input, "HUBSYNC1:...", mono = true) {
                input = it
            }
        }
    }

    if (dlg == "unpair") {
        Dlg(
            t("فك الربط؟", "Unpair?"),
            t("فك", "Unpair"),
            true,
            {
                SyncPrefs.unpair()
                tick++
                SyncManager.restart()
                dlg = ""
            },
            {
                dlg = ""
            }
        ) {
            Text(
                t(
                    "المزامنة هتقف على الجهاز ده. السجل ما بيتمسحش.",
                    "Sync stops on this device. History is kept."
                ),
                color = p.sub
            )
        }
    }
}
