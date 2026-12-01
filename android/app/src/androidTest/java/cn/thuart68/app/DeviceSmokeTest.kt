package cn.thuart68.app

import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class DeviceSmokeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(inst)
    private val id = UUID.randomUUID().toString().take(8)
    private val zipName = "yi68-android-smoke-$id.zip"
    private val pngName = "yi68-android-original-$id.png"
    private val marker = "艺68隔离验证首页"
    private val payload = "test-only ZIP fixture from Android"
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jDuoAAAAASUVORK5CYII=")
    private val online = AtomicBoolean(true)
    private val photoRequests = AtomicInteger(0)

    @Test fun independentZipSave() {
        val blob = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("sample.txt"))
                zip.write(payload.toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        val encoded = Base64.getEncoder().encodeToString(blob)
        TestWebFixture.response = { request ->
            if (request.isForMainFrame && request.url.host == "thuart68.cn") {
                if (request.url.path == "/albums") html("""
                    <h1>独立 ZIP 相册</h1><button style="padding:16px" onclick="saveZip()">导出隔离ZIP</button>
                    <p id="status"></p><script>
                    async function saveZip() {
                      try {
                        const picker = await window.showSaveFilePicker({suggestedName:"$zipName",
                            types:[{accept:{"application/zip":[".zip"]}}]});
                        const writable = await picker.createWritable();
                        await writable.write(Uint8Array.from(atob("$encoded"), x => x.charCodeAt(0)));
                        await writable.close();
                        document.getElementById("status").textContent="ZIP 保存确认";
                      } catch (e) { document.getElementById("status").textContent=e.name; }
                    }
                    </script>
                """.trimIndent()) else html("<h1>$marker</h1>")
            } else response("text/plain", ByteArray(0))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                find(marker)
                find("相册").click()
                find("独立 ZIP 相册")
                diagnose("independent ZIP") {
                    find("导出隔离ZIP").click()
                    waitSave()
                    device.pressBack()
                    find("AbortError")
                    find("导出隔离ZIP").click()
                    waitSave().click()
                    find("已保存：$zipName")
                    find("ZIP 保存确认")
                    val bytes = download(zipName)
                    assertArrayEquals(blob, bytes)
                    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                        assertEquals("sample.txt", zip.nextEntry.name)
                        assertEquals(payload, zip.readBytes().decodeToString())
                        assertNull(zip.nextEntry)
                    }
                    record("independent ZIP cancellation, save and bytes matched")
                }
            }
        } finally { TestWebFixture.response = null }
    }

    @Test fun originalImageSave() {
        TestWebFixture.response = { request ->
            when {
                request.url.host != "thuart68.cn" -> response("text/plain", ByteArray(0), 403)
                request.url.path == "/api/yi68-fixture/photo" -> {
                    photoRequests.incrementAndGet()
                    response("image/png", png)
                }
                request.isForMainFrame -> html(
                    "<h1>隔离原图下载</h1><a id='photo' style='display:block;padding:16px 0' " +
                        "href='/api/yi68-fixture/photo' download='$pngName' " +
                        "onclick='document.getElementById(\"clicked\").textContent=\"原图点击已触发\"'>保存测试原图</a>" +
                        "<p id='clicked'></p>")
                else -> response("text/plain", ByteArray(0))
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                find("隔离原图下载")
                diagnose("original image") {
                    find("保存测试原图").click()
                    waitSave().click()
                    find("已保存：$pngName")
                    assertArrayEquals(png, download(pngName))
                    record("independent HTTPS PNG bytes matched; requests=" + photoRequests.get())
                }
            }
        } finally { TestWebFixture.response = null }
    }

    @Test fun blobSystemSave() {
        val encoded = Base64.getEncoder().encodeToString(png)
        TestWebFixture.response = { request ->
            if (request.isForMainFrame && request.url.host == "thuart68.cn") html("""
                <h1>隔离 Blob 下载</h1><button style="padding:16px" onclick="save()">保存测试 Blob</button>
                <script>
                function save() {
                  const bytes = Uint8Array.from(atob("$encoded"), x => x.charCodeAt(0));
                  const url = URL.createObjectURL(new Blob([bytes], {type:"image/png"}));
                  const a = document.createElement("a"); a.href=url; a.download="$pngName";
                  a.click(); setTimeout(() => URL.revokeObjectURL(url), 1000);
                }
                </script>
            """.trimIndent()) else response("text/plain", ByteArray(0))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                find("隔离 Blob 下载")
                diagnose("blob image") {
                    find("保存测试 Blob").click()
                    waitSave().click()
                    find("已保存：$pngName")
                    assertArrayEquals(png, download(pngName))
                    record("independent Blob PNG bytes matched")
                }
            }
        } finally { TestWebFixture.response = null }
    }

    @Test fun retryAfterHttpFailure() {
        TestWebFixture.response = { request ->
            if (request.isForMainFrame && request.url.host == "thuart68.cn") {
                if (online.get()) html("<h1>隔离网络重试</h1>")
                else response("text/html", "offline fixture".toByteArray(), 503)
            } else response("text/plain", ByteArray(0))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                find("隔离网络重试")
                diagnose("manual retry") {
                    online.set(false)
                    find("刷新").click()
                    val cover = device.wait(Until.findObject(By.text("暂时无法打开")), 3500)
                    if (cover != null) {
                        online.set(true)
                        find("重试").click()
                        record("native HTTP error cover was displayed")
                    } else {
                        // Intercepted error responses on some WebViews render the
                        // supplied body rather than dispatching onReceivedHttpError.
                        find("offline fixture")
                        online.set(true)
                        find("刷新").click()
                        record("synthetic HTTP error body used toolbar reload; native cover not exercised")
                    }
                    find("隔离网络重试")
                    record("independent retry after HTTP failure passed")
                }
            }
        } finally { TestWebFixture.response = null }
    }

    @Test fun isolatedStorageAcrossInstall() {
        val phase = InstrumentationRegistry.getArguments().getString("yi68Stage") ?: return
        require(phase == "record" || phase == "check")
        val js = if (phase == "record") """
            localStorage.setItem("yi68_stats_off","1");
            localStorage.setItem("yi68-fixture-signed-in","local-test-only");
        """.trimIndent() else ""
        TestWebFixture.response = { request ->
            if (request.isForMainFrame && request.url.host == "thuart68.cn") {
                response("text/html", ("""
                    <!doctype html><html><head><meta charset="utf-8"></head><body>
                    <h1 id="stored">读取站点设置</h1>
                    <script>$js
                    document.getElementById("stored").textContent =
                      localStorage.getItem("yi68_stats_off") === "1" &&
                      localStorage.getItem("yi68-fixture-signed-in") === "local-test-only"
                      ? "合成会话与统计设置仍在" : "合成状态缺失";
                    </script></body></html>
                """.trimIndent()).toByteArray())
            } else response("text/plain", ByteArray(0))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { find("合成会话与统计设置仍在") }
        } finally { TestWebFixture.response = null }
    }

    @Test fun navigationAndSystemSaves() {
        val blob = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("sample.txt"))
                zip.write(payload.toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        val encoded = Base64.getEncoder().encodeToString(blob)
        TestWebFixture.response = { request ->
            if (request.url.host != "thuart68.cn")
                response("text/plain", "fixture rejects external resource".toByteArray(), 403)
            else if (request.url.path == "/api/yi68-fixture/photo") {
                photoRequests.incrementAndGet()
                response("image/png", png)
            }
            else if (request.isForMainFrame && !online.get())
                response("text/html", "offline fixture".toByteArray(), 503)
            else if (request.isForMainFrame) {
                val body = when (request.url.path) {
                    "/albums" -> """
                        <h1>艺68隔离相册</h1>
                        <button onclick="saveZip()">导出测试ZIP</button>
                        <a style="display:block;padding:16px 0"
                           onclick="document.getElementById('state').textContent='原图点击已触发'"
                           href="/api/yi68-fixture/photo" download="$pngName">保存测试原图</a>
                        <script>
                        async function saveZip() {
                          try {
                            const picker = await window.showSaveFilePicker({suggestedName:"$zipName",
                               types:[{accept:{"application/zip":[".zip"]}}]});
                            const writable = await picker.createWritable();
                            const bytes = Uint8Array.from(atob("$encoded"), x => x.charCodeAt(0));
                            await writable.write(bytes);
                            await writable.close();
                            document.getElementById("state").textContent = "网页已收到保存确认";
                          } catch (e) { document.getElementById("state").textContent = e.name; }
                        }
                        </script><p id="state"></p>
                    """.trimIndent()
                    "/schedule" -> "<h1>艺68隔离日程</h1>"
                    "/admin" -> "<h1>隔离管理登录</h1>"
                    else -> """
                        <h1>$marker</h1><label>测试附件<input type="file" accept="text/plain"></label>
                        <button onclick="this.previousElementSibling.lastElementChild.click()">打开测试选择器</button>
                    """.trimIndent()
                }
                response("text/html", ("<!doctype html><html lang='zh-CN'><head><meta name='viewport' " +
                    "content='width=device-width, initial-scale=1'><meta charset='utf-8'></head><body>" +
                    "<header class='site-header'><nav class='main-nav'>重复网页导航</nav></header>" +
                    "<main>$body</main><footer class='site-footer'><button class='ops-privacy'>统计隐私</button></footer></body></html>")
                    .toByteArray())
            } else response("text/plain", ByteArray(0))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                find(marker)
                assertFalse(device.hasObject(By.text("重复网页导航")))
                record("home rendered; extra site navigation hidden")
                find("日程").click()
                find("艺68隔离日程")
                device.pressBack()
                find(marker)
                record("tab navigation and returns passed")
                find("我的").click()
                find("班务管理").click()
                find("隔离管理登录")
                device.pressBack()
                find("应用设置")
                device.pressBack()
                find(marker)
                find("打开测试选择器").click()
                assertTrue("System chooser was not visible",
                    device.wait(Until.hasObject(By.pkg("com.google.android.documentsui").depth(0)), 6000) ||
                        device.hasObject(By.pkg("com.android.documentsui").depth(0)))
                device.pressBack()
                find(marker)

                find("相册").click()
                record("document chooser opened and cancelled")
                find("艺68隔离相册")
                find("导出测试ZIP").click()
                waitSave()
                device.pressBack()
                find("AbortError")
                find("导出测试ZIP").click()
                waitSave().click()
                find("已保存：$zipName")
                find("网页已收到保存确认")
                val bytes = download(zipName)
                assertArrayEquals(blob, bytes)
                ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                    assertEquals("sample.txt", z.nextEntry.name)
                    assertEquals(payload, z.readBytes().decodeToString())
                    assertNull(z.nextEntry)
                }
                record("ZIP bytes and contents matched")
                find("收起").click()
                device.waitForIdle()
                diagnose("image after ZIP") {
                    find("保存测试原图").click()
                    waitSave().click()
                    find("已保存：$pngName")
                    assertArrayEquals(png, download(pngName))
                    record("PNG bytes matched after ZIP; requests=" + photoRequests.get())
                }
                println("Device " + device.productName + " / WebView " + WebView.getCurrentWebViewPackage()?.versionName)
            }
        } finally { TestWebFixture.response = null }
    }

    private fun find(label: String): UiObject2 =
        requireNotNull(device.wait(Until.findObject(By.text(label)), 12000)) { "Not visible: $label" }
    private fun waitSave(): UiObject2 = requireNotNull(device.wait(
        Until.findObject(By.text(java.util.regex.Pattern.compile("(?i)^(save|保存)$"))), 12000)) {
        "System save action not visible"
    }
    private fun record(check: String) {
        inst.sendStatus(2, Bundle().apply { putString("stream", "\nYi68: $check\n") })
    }
    private fun diagnose(name: String, run: () -> Unit) {
        try { run() } catch (error: Throwable) {
            record("diagnostic $name: photo requests=" + photoRequests.get())
            runCatching {
                val out = ByteArrayOutputStream()
                device.dumpWindowHierarchy(out)
                val text = out.toString("UTF-8")
                val labels = Regex("(?:text|content-desc)=\"([^\"]+)\"").findAll(text)
                    .map { it.groupValues[1] }.distinct().take(35).joinToString(" | ")
                record("diagnostic visible synthetic-screen labels: " + labels.take(1800))
            }
            throw error
        }
    }
    private fun html(body: String) = response("text/html",
        ("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>" +
            "<meta name='viewport' content='width=device-width, initial-scale=1'>" +
            "</head><body>$body</body></html>").toByteArray())
    private fun download(name: String): ByteArray =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand("cat /sdcard/Download/$name"))
            .use { it.readBytes() }
    private fun response(mime: String, bytes: ByteArray, code: Int = 200) =
        WebResourceResponse(mime, if (mime.startsWith("text/")) "UTF-8" else null, code,
            if (code == 200) "OK" else "Unavailable",
            mapOf("Content-Type" to (if (mime.startsWith("text/")) mime + "; charset=UTF-8" else mime),
                "Content-Length" to bytes.size.toString(), "Cache-Control" to "no-store"),
            ByteArrayInputStream(bytes))
}
