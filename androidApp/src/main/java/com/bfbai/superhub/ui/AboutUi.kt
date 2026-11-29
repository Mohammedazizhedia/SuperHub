// Built with BFB.AI — Built For Benefits, by AI
package com.bfbai.superhub.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** محتوى قسم "حول التطبيق": التوقيع والإصدار والمكتبات والصلاحيات وسبب كل واحدة */
@Composable
fun AboutContent() {
    val ctx = LocalContext.current
    val p = LocalPal.current
    val ver = remember {
        try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    Text("HubSync $ver", color = p.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    Text(
        t("الرف الذكي لنسخ ولصق النصوص والصور.", "A smart shelf for copied text and images."),
        color = p.sub, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)
    )
    Spacer(Modifier.height(10.dp))

    Text("Built with BFB.AI", color = p.accent, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
    Text("BFB.AI · Built For Benefits, by AI", color = p.sub, fontSize = 12.sp)
    Text(
        t("صُنع لأجل المنفعة، بواسطة الذكاء الاصطناعي", "Built For Benefits, by AI"),
        color = p.sub, fontSize = 12.sp
    )

    Spacer(Modifier.height(12.dp))
    Text(t("الصلاحيات وسبب كل واحدة", "Permissions and why"), color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    PermLine(
        t("خدمة الإتاحة", "Accessibility service"),
        t(
            "عرض الرف فوق التطبيقات، ومعرفة اسم التطبيق وزرار \"نسخ\"، ولصق النص في الخانة المفتوحة. ما بنقراش محتوى الشاشة ولا بنبعته.",
            "Show the shelf over apps, detect the app name and the Copy button, and paste into the focused field. Screen content is not read or sent."
        )
    )
    PermLine(
        t("الإنترنت وحالة الشبكة", "Internet and network state"),
        t("المزامنة بين أجهزتك فقط، والمحتوى مشفّر من جهاز لجهاز.", "Syncing between your own devices only; content is end-to-end encrypted.")
    )
    PermLine(
        t("اكتشاف الأجهزة على الواي فاي", "Wi-Fi device discovery"),
        t("إيجاد جهازك التاني على نفس الشبكة للمزامنة المباشرة.", "Find your other device on the same network for direct sync.")
    )
    PermLine(
        t("قراءة الصور", "Read images"),
        t("قبول الصور اللي بتسحبها من المعرض للرف.", "Accept images you drag from the gallery to the shelf.")
    )

    Spacer(Modifier.height(12.dp))
    Text(t("المكتبات (مفتوحة المصدر)", "Libraries (open source)"), color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Text(
        "AndroidX (Core, Activity, Compose, Material 3) · Kotlin & kotlinx.coroutines · Gson — Apache License 2.0",
        color = p.sub, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)
    )
    Text(
        t("المزامنة عبر النت بتستخدم خدمة ntfy (Apache 2.0 / GPLv2) أو سيرفر تحدده.", "Internet sync uses the ntfy service (Apache 2.0 / GPLv2) or a server you choose."),
        color = p.sub, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)
    )

    Spacer(Modifier.height(12.dp))
    Text(t("الخصوصية", "Privacy"), color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Text(
        t(
            "كل البيانات على جهازك. لا تحليلات ولا إعلانات ولا تتبّع. المزامنة اختيارية ومشفّرة، وبتشتغل بس بعد ما تربط جهازك بنفسك.",
            "All data stays on your device. No analytics, ads or tracking. Sync is optional, encrypted, and works only after you pair your own devices."
        ),
        color = p.sub, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)
    )
}

@Composable
private fun PermLine(title: String, why: String) {
    val p = LocalPal.current
    Text(title, color = p.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp))
    Text(why, color = p.sub, fontSize = 11.sp)
}
