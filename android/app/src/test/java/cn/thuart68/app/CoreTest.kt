package cn.thuart68.app

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private val site = SitePolicy("https://thuart68.cn")

    @Test fun exactOriginAndSafeShare() {
        for (url in listOf("https://thuart68.cn", "https://thuart68.cn:443/albums",
            "https://THUART68.CN/items/123")) assertTrue(url, site.trusted(url))
        for (url in listOf("http://thuart68.cn", "https://thuart68.cn:8443",
            "https://thuart68.cn.attacker.invalid", "https://evilthuart68.cn",
            "https://pre.thuart68.cn", "https://thuart68.cn.", "file:///hello",
            "https://fake@thuart68.cn", "https://evil.invalid\\@thuart68.cn",
            "https://thuart68.cn@evil.invalid", "https://thuart68.cn%2e", "javascript:alert(1)",
            "intent://thuart68.cn/#Intent;scheme=https;end", "https://thuart68.cn/\n")) {
            assertFalse(url, site.trusted(url))
        }
        assertTrue(site.external("https://pre.thuart68.cn/"))
        assertFalse(site.external("intent://pre.thuart68.cn/"))
        assertEquals("https://thuart68.cn/albums", site.publicUrl("https://thuart68.cn/albums?x=1#y"))
        assertNull(site.publicUrl("https://thuart68.cn/admin/analytics?token=temporary"))
        assertEquals("/", site.resumePath("/participation"))
        assertEquals("/", site.resumePath("/albums/%2e%2e"))
        assertEquals(Tab.ALBUMS, site.tabHint("https://thuart68.cn/albums/test"))
    }

    @Test fun filesAndProtocol() {
        assertEquals("班徽.png", FileRules.fromDisposition("attachment; filename=fallback.png; filename*=UTF-8''%E7%8F%AD%E5%BE%BD.png"))
        assertEquals("_CON.jpg", FileRules.clean("CON.jpg", "image/jpeg"))
        assertEquals("艺68文件.zip", FileRules.clean(" .. ", "application/zip"))
        val malicious = FileRules.clean("../w\\a\u0000\u202E.png", "image/png")
        assertFalse(malicious.contains('/'))
        assertFalse(malicious.contains('\\'))
        assertFalse(malicious.contains('\u202E'))
        assertTrue(malicious.endsWith(".png"))
        assertTrue(FileRules.clean("艺".repeat(200) + ".zip", "application/zip").toByteArray().size <= 150)
        assertNull(FileRules.mime("text/html; charset=UTF-8"))
        val html = "<!doctype html><title>Login".toByteArray()
        assertFalse(FileRules.validStart(html, html.size, "application/octet-stream", "fake.jpg"))
        val jpg = byteArrayOf(-1, -40, -1)
        assertTrue(FileRules.validStart(jpg, jpg.size, "image/jpeg", "真图.jpg"))
        assertArrayEquals(byteArrayOf(1, 2, 3), FileRules.decodeChunk("AQID"))
        assertThrows(IllegalArgumentException::class.java) { FileRules.decodeChunk("A".repeat(90000)) }
        val order = StreamOrder(3)
        assertThrows(IllegalArgumentException::class.java) { order.accept(1, 3) }
        order.accept(0, 2)
        assertThrows(IllegalArgumentException::class.java) { order.accept(1, 2) }
        assertThrows(IllegalArgumentException::class.java) { order.finish(1) }
        order.accept(1, 1)
        order.finish(2)
        assertThrows(IllegalArgumentException::class.java) { order.accept(2, 1) }
        val interrupted = StreamOrder(-1)
        interrupted.accept(0, 1)
        interrupted.cancel()
        assertThrows(IllegalArgumentException::class.java) { interrupted.finish(1) }
    }
}
