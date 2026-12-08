package com.example.linkshortcut

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.text.TextPaint
import android.text.TextUtils
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.TypedValue
import android.widget.Toast
import com.android.apksig.ApkSigner
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.security.auth.x500.X500Principal

object ApkGenerator {
    private const val GEN_PACKAGE = "com.example.linkshortcut"
    private const val GEN_LABEL = "Link Generator"   // = manifestPlaceholders["appLabel"]
    private const val KEY_ALIAS = "linkgen"

    /** Returns the URL if this app is a clone (it has assets/url.txt), otherwise null. */
    fun readCloneUrl(ctx: Context): String? = try {
        ctx.assets.open("url.txt").bufferedReader().use { it.readText().trim() }.ifEmpty { null }
    } catch (e: Exception) { null }

    /** Prepared tile: data for the preview and for building the APK. */
    class Prepared(val url: String, val name: String, val banner: Bitmap, val icon: Bitmap)

    /** Tile ingredients fetched from the network (slow); they depend only on the page URL and the image URL. */
    class Sources(val url: String, val host: String, val title: String?, val fav: Bitmap?, val img: Bitmap?)

    fun fetchSources(rawUrl: String, rawImageUrl: String): Sources {
        val t = rawUrl.trim()
        require(t.isNotEmpty()) { "Enter an address" }
        val url = if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
        val host = Uri.parse(url).host
        require(host != null && host.contains('.')) { "Enter a full page address" }

        val fav = fetchFavicon(host)
        val title = fetchTitle(url)?.let { shortenTitle(it) }

        var img: Bitmap? = null
        val imgUrl = rawImageUrl.trim()
        if (imgUrl.isNotEmpty()) {
            img = fetchImage(if (imgUrl.startsWith("http://") || imgUrl.startsWith("https://")) imgUrl else "https://$imgUrl")
                ?: throw IllegalArgumentException("Could not download the image from the given address")
        }
        return Sources(url, host, title, fav, img)
    }

    /** Quickly composes both tile sizes (16:9 banner and square icon) from the fetched ingredients. */
    fun compose(src: Sources, rawName: String, nameOnImage: Boolean): Prepared {
        val name = rawName.trim().ifEmpty { src.title ?: src.host }.take(40)
        return Prepared(
            src.url, name,
            tile(src.img, src.fav, name, 640, 360, nameOnImage),
            tile(src.img, src.fav, name, 256, 256)
        )
    }

    /** Builds, signs and installs the APK for a prepared tile. */
    fun build(ctx: Context, prep: Prepared, progress: (String) -> Unit) {
        progress("Building APK…")
        val pkg = GEN_PACKAGE + ".l" + Integer.toHexString(prep.url.hashCode())
        val unsigned = File(ctx.cacheDir, "unsigned.apk")
        val signed = File(ctx.cacheDir, "link.apk")
        rewrite(ctx, unsigned, pkg, prep.name, prep.url, png(prep.banner), png(prep.icon))

        progress("Signing…")
        sign(unsigned, signed)

        progress("Starting installer…")
        install(ctx, signed)
    }

    // ---------- repackaging our own APK ----------

    private fun resPath(ctx: Context, id: Int): String {
        val tv = TypedValue()
        ctx.resources.getValue(id, tv, true)
        return tv.string.toString()
    }

    private fun rewrite(ctx: Context, out: File, pkg: String, label: String, url: String, banner: ByteArray, icon: ByteArray) {
        val replaced = mapOf(
            resPath(ctx, R.drawable.clone_banner) to banner,
            resPath(ctx, R.drawable.clone_icon) to icon
        )
        ZipFile(ctx.applicationInfo.sourceDir).use { zf ->
            ZipOutputStream(out.outputStream().buffered()).use { zos ->
                for (e in zf.entries()) {
                    if (e.name.startsWith("META-INF/")) continue   // old signatures
                    val data: ByteArray = when (e.name) {
                        "AndroidManifest.xml" -> AxmlPatcher.patch(
                            zf.getInputStream(e).readBytes(),
                            mapOf(GEN_PACKAGE to pkg, GEN_LABEL to label)
                        )
                        else -> replaced[e.name] ?: zf.getInputStream(e).readBytes()
                    }
                    zos.putNextEntry(ZipEntry(e.name)); zos.write(data); zos.closeEntry()
                }
                zos.putNextEntry(ZipEntry("assets/url.txt")); zos.write(url.toByteArray()); zos.closeEntry()
            }
        }
    }

    // ---------- signing (key in AndroidKeyStore, created once) ----------

    private fun sign(input: File, output: File) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEY_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            kpg.initialize(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .setKeySize(2048)
                    .setCertificateSubject(X500Principal("CN=LinkGenerator"))
                    .setCertificateNotBefore(Date(System.currentTimeMillis() - 86_400_000L))
                    .setCertificateNotAfter(Date(System.currentTimeMillis() + 30L * 365 * 86_400_000L))
                    .build()
            )
            kpg.generateKeyPair()
        }
        val key = ks.getKey(KEY_ALIAS, null) as PrivateKey
        val cert = ks.getCertificate(KEY_ALIAS) as X509Certificate
        val cfg = ApkSigner.SignerConfig.Builder("linkgen", key, listOf(cert)).build()
        output.delete()
        ApkSigner.Builder(listOf(cfg))
            .setInputApk(input)
            .setOutputApk(output)
            .setMinSdkVersion(24)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(false)
            .build()
            .sign()
    }

    // ---------- installation ----------

    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        pi.openSession(id).use { s ->
            apk.inputStream().use { input ->
                s.openWrite("link.apk", 0, apk.length()).use { o -> input.copyTo(o); s.fsync(o) }
            }
            val pending = PendingIntent.getBroadcast(
                ctx, id, Intent(ctx, InstallReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            s.commit(pending.intentSender)
        }
    }

    // ---------- icon and title ----------

    private fun fetchFavicon(host: String): Bitmap? = try {
        val c = URL("https://www.google.com/s2/favicons?domain=$host&sz=256").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.inputStream.use { BitmapFactory.decodeStream(it) }
    } catch (e: Exception) { null }

    private fun fetchTitle(url: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        val buf = ByteArray(65536)
        var n = 0
        c.inputStream.use { i ->
            while (n < buf.size) { val r = i.read(buf, n, buf.size - n); if (r < 0) break; n += r }
        }
        Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(String(buf, 0, n))?.groupValues?.get(1)?.trim()?.replace(Regex("\\s+"), " ")?.ifEmpty { null }
    } catch (e: Exception) { null }

    private fun fetchImage(url: String): Bitmap? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        val bytes = c.inputStream.use { i ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            var total = 0
            while (true) {
                val r = i.read(buf)
                if (r < 0) break
                total += r
                if (total > 8_000_000) throw IllegalStateException("Image too large")
                out.write(buf, 0, r)
            }
            out.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (e: Exception) { null }

    /** "Example Site - Everything you need" -> "Example Site" */
    private fun shortenTitle(title: String): String {
        val first = title.split(Regex("\\s[-–—|:·•]\\s|[|:]")).map { it.trim() }.firstOrNull { it.isNotEmpty() }
        return first ?: title
    }

    /**
     * Tile background: the dominant color of the opaque pixels.
     * When the image is mostly transparent (a bare glyph/logo), a neutral background that contrasts
     * with the glyph is used so the logo does not blend into it.
     */
    private fun backgroundFor(b: Bitmap): Int {
        val n = 24
        val s = Bitmap.createScaledBitmap(b, n, n, true)
        val buckets = HashMap<Int, IntArray>()   // key -> [count, sum R, sum G, sum B]
        var transparent = 0
        for (y in 0 until n) for (x in 0 until n) {
            val px = s.getPixel(x, y)
            if (Color.alpha(px) < 128) { transparent++; continue }
            val key = ((Color.red(px) shr 4) shl 8) or ((Color.green(px) shr 4) shl 4) or (Color.blue(px) shr 4)
            val e = buckets.getOrPut(key) { IntArray(4) }
            e[0]++; e[1] += Color.red(px); e[2] += Color.green(px); e[3] += Color.blue(px)
        }
        val top = buckets.values.maxByOrNull { it[0] } ?: return Color.parseColor("#263238")
        val dominant = Color.rgb(top[1] / top[0], top[2] / top[0], top[3] / top[0])
        return if (transparent > n * n * 0.3) {
            if (isDark(dominant)) Color.parseColor("#ECEFF1") else Color.parseColor("#263238")
        } else dominant
    }

    private fun isDark(color: Int): Boolean =
        (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0 < 0.5

    /** Custom image: cover when its aspect ratio is close to the tile's, otherwise contain on a background from its dominant color. */
    private fun drawFitted(c: Canvas, img: Bitmap, w: Int, h: Int, p: Paint) {
        val ratioMatch = (img.width.toFloat() / img.height) / (w.toFloat() / h)
        val sx = w.toFloat() / img.width
        val sy = h.toFloat() / img.height
        val scale = if (ratioMatch in 0.9f..1.1f) maxOf(sx, sy) else minOf(sx, sy) * 0.9f
        val dw = img.width * scale
        val dh = img.height * scale
        c.drawBitmap(img, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), p)
    }

    /** Name centered at the bottom of the tile; the font shrinks and, as a last resort, the text is ellipsized. */
    private fun drawLabel(c: Canvas, p: Paint, name: String, w: Int, h: Int, color: Int) {
        p.color = color; p.textAlign = Paint.Align.CENTER
        val maxW = w * 0.88f
        var size = h * 0.13f
        p.textSize = size
        while (p.measureText(name) > maxW && size > h * 0.075f) { size -= 1f; p.textSize = size }
        val shown = TextUtils.ellipsize(name, TextPaint(p), maxW, TextUtils.TruncateAt.END).toString()
        c.drawText(shown, w / 2f, h * 0.88f, p)
    }

    /** One tile at the given size. w > h = banner (with name), w == h = square icon (no name). */
    private fun tile(img: Bitmap?, fav: Bitmap?, name: String, w: Int, h: Int, showName: Boolean = false): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val source = img ?: fav
        val bg = if (source != null) backgroundFor(source) else Color.parseColor("#263238")
        c.drawColor(bg)

        if (img != null) {
            drawFitted(c, img, w, h, p)
            if (showName && w > h) {   // name only on the banner, on a semi-transparent strip
                p.style = Paint.Style.FILL
                p.color = Color.argb(160, 0, 0, 0)
                c.drawRect(0f, h * 0.74f, w.toFloat(), h.toFloat(), p)
                drawLabel(c, p, name, w, h, Color.WHITE)
            }
            return bmp
        }

        val wide = w > h
        val fg = if (isDark(bg)) Color.WHITE else Color.parseColor("#1B2428")
        val box = if (wide) h * 0.5f else h * 0.6f
        val cy = if (wide) h * 0.38f else h * 0.5f
        if (fav != null) {
            c.drawBitmap(fav, null, RectF(w / 2f - box / 2, cy - box / 2, w / 2f + box / 2, cy + box / 2), p)
        } else {
            p.color = fg; p.textSize = box; p.textAlign = Paint.Align.CENTER
            c.drawText(name.take(1).uppercase(), w / 2f, cy + box / 3, p)
        }
        if (wide) drawLabel(c, p, name, w, h, fg)
        return bmp
    }

    private fun png(b: Bitmap): ByteArray =
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}

/** Receives the install status and shows the system confirmation dialog. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (confirm != null) ctx.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS ->
                Toast.makeText(ctx, "Installed – the tile is in your launcher", Toast.LENGTH_LONG).show()
            else -> Toast.makeText(
                ctx, "Installation failed (${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)} / $status)",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

/**
 * Minimal editor of the string pool in a binary AndroidManifest.xml:
 * it replaces whole strings (e.g. the package name and label); the rest of the file stays
 * untouched because references are by index.
 */
object AxmlPatcher {
    fun patch(src: ByteArray, map: Map<String, String>): ByteArray {
        val bb = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN)
        val pool = 8
        require(bb.getShort(pool).toInt() == 0x0001) { "Unexpected manifest format" }
        val poolSize = bb.getInt(pool + 4)
        val count = bb.getInt(pool + 8)
        val styles = bb.getInt(pool + 12)
        val flags = bb.getInt(pool + 16)
        val strStart = bb.getInt(pool + 20)
        require(styles == 0) { "Manifest with styles is not supported" }
        val utf8 = (flags and 0x100) != 0

        val strings = ArrayList<String>(count)
        for (i in 0 until count) {
            var p = pool + strStart + bb.getInt(pool + 28 + i * 4)
            if (utf8) {
                p += if ((src[p].toInt() and 0x80) != 0) 2 else 1
                var len = src[p].toInt() and 0xFF
                if ((len and 0x80) != 0) { len = ((len and 0x7F) shl 8) or (src[p + 1].toInt() and 0xFF); p += 2 } else p += 1
                strings += String(src, p, len, Charsets.UTF_8)
            } else {
                var len = bb.getShort(p).toInt() and 0xFFFF; p += 2
                if ((len and 0x8000) != 0) { len = ((len and 0x7FFF) shl 16) or (bb.getShort(p).toInt() and 0xFFFF); p += 2 }
                strings += String(src, p, len * 2, Charsets.UTF_16LE)
            }
        }

        val data = ByteArrayOutputStream()
        val offsets = IntArray(count)
        strings.forEachIndexed { i, original ->
            val s = map[original] ?: original
            offsets[i] = data.size()
            if (utf8) {
                val b = s.toByteArray(Charsets.UTF_8)
                writeLen8(data, s.length); writeLen8(data, b.size); data.write(b); data.write(0)
            } else {
                data.write(s.length and 0xFF); data.write((s.length shr 8) and 0xFF)
                data.write(s.toByteArray(Charsets.UTF_16LE)); data.write(0); data.write(0)
            }
        }
        while (data.size() % 4 != 0) data.write(0)

        val dataStart = 28 + count * 4
        val newPoolSize = dataStart + data.size()
        val rest = src.copyOfRange(pool + poolSize, src.size)
        val total = 8 + newPoolSize + rest.size

        val res = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        res.put(src, 0, 4); res.putInt(total)
        res.putShort(1.toShort()).putShort(28.toShort()).putInt(newPoolSize)
            .putInt(count).putInt(0).putInt(flags).putInt(dataStart).putInt(0)
        offsets.forEach { res.putInt(it) }
        res.put(data.toByteArray()); res.put(rest)
        return res.array()
    }

    private fun writeLen8(o: ByteArrayOutputStream, l: Int) {
        if (l > 0x7F) { o.write((l shr 8) or 0x80); o.write(l and 0xFF) } else o.write(l)
    }
}
