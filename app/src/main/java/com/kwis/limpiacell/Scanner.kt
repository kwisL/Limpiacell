package com.kwis.limpiacell

import android.app.usage.StorageStatsManager
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.BaseColumns
import android.provider.ContactsContract
import android.provider.MediaStore
import android.util.Size
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import kotlin.math.abs

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val date: Long,
    val width: Int,
    val height: Int,
    val duration: Long = 0,
)

data class ScoredPhoto(val item: MediaItem, val score: Double, val best: Boolean, val reason: String)

data class PhotoGroup(val photos: List<ScoredPhoto>, val exact: Boolean)

data class StorageSummary(
    val total: Long,
    val free: Long,
    val images: Long,
    val imageCount: Int,
    val videos: Long,
    val videoCount: Int,
    val audio: Long,
) {
    val used: Long get() = (total - free).coerceAtLeast(0)
    val other: Long get() = (used - images - videos - audio).coerceAtLeast(0)
}

data class ContactInfo(val id: Long, val lookupKey: String, val name: String, val numbers: List<String>)

data class ContactGroup(val contacts: List<ContactInfo>, val reason: String)

object Scanner {

    // ---------- Almacenamiento ----------

    suspend fun storage(ctx: Context): StorageSummary = withContext(Dispatchers.IO) {
        val ssm = ctx.getSystemService(StorageStatsManager::class.java)
        val total = runCatching { ssm.getTotalBytes(StorageManager.UUID_DEFAULT) }.getOrDefault(0L)
        val free = runCatching { ssm.getFreeBytes(StorageManager.UUID_DEFAULT) }.getOrDefault(0L)
        val (img, imgN) = sumSizes(ctx, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL))
        val (vid, vidN) = sumSizes(ctx, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL))
        val (aud, _) = sumSizes(ctx, MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL))
        StorageSummary(total, free, img, imgN, vid, vidN, aud)
    }

    private fun sumSizes(ctx: Context, uri: Uri): Pair<Long, Int> {
        var total = 0L
        var n = 0
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    total += c.getLong(0); n++
                }
            }
        }
        return total to n
    }

    // ---------- Fotos y videos ----------

    suspend fun images(ctx: Context): List<MediaItem> =
        queryMedia(ctx, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), false)

    suspend fun videos(ctx: Context): List<MediaItem> =
        queryMedia(ctx, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true)

    private suspend fun queryMedia(ctx: Context, col: Uri, video: Boolean): List<MediaItem> =
        withContext(Dispatchers.IO) {
            val cols = mutableListOf(
                BaseColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
            )
            if (video) cols += MediaStore.MediaColumns.DURATION
            val out = mutableListOf<MediaItem>()
            runCatching {
                ctx.contentResolver.query(
                    col, cols.toTypedArray(), null, null,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val taken = c.getLong(3)
                        out += MediaItem(
                            id = id,
                            uri = ContentUris.withAppendedId(col, id),
                            name = c.getString(1) ?: "",
                            size = c.getLong(2),
                            date = if (taken > 0) taken else c.getLong(4) * 1000,
                            width = c.getInt(5),
                            height = c.getInt(6),
                            duration = if (video) c.getLong(7) else 0,
                        )
                    }
                }
            }
            out
        }

    fun thumb(ctx: Context, uri: Uri, px: Int): Bitmap? = try {
        val b = ctx.contentResolver.loadThumbnail(uri, Size(px, px), null)
        if (b.config == Bitmap.Config.HARDWARE) {
            b.copy(Bitmap.Config.ARGB_8888, false).also { b.recycle() }
        } else b
    } catch (e: Exception) {
        null
    }

    private fun lum(c: Int): Double =
        0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)

    /** Huella visual de 64 bits: fotos parecidas dan huellas parecidas. */
    private fun dHash(bmp: Bitmap): Long {
        val s = Bitmap.createScaledBitmap(bmp, 9, 8, true)
        val px = IntArray(72)
        s.getPixels(px, 0, 9, 0, 0, 9, 8)
        if (s != bmp) s.recycle()
        var h = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (lum(px[y * 9 + x]) > lum(px[y * 9 + x + 1])) h = h or (1L shl bit)
            bit++
        }
        return h
    }

    /** Nitidez: varianza del Laplaciano. Más alto = más nítida. */
    private fun sharpness(bmp: Bitmap): Double {
        val w = 128
        val h = (bmp.height * 128 / bmp.width.coerceAtLeast(1)).coerceIn(32, 256)
        val s = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        s.getPixels(px, 0, w, 0, 0, w, h)
        if (s != bmp) s.recycle()
        val g = DoubleArray(w * h) { lum(px[it]) }
        var sum = 0.0
        var sq = 0.0
        var n = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val v = g[i - 1] + g[i + 1] + g[i - w] + g[i + w] - 4 * g[i]
            sum += v; sq += v * v; n++
        }
        if (n == 0) return 0.0
        val mean = sum / n
        return sq / n - mean * mean
    }

    private fun md5(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.openInputStream(uri)?.use { ins ->
            val md = MessageDigest.getInstance("MD5")
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = ins.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }
    } catch (e: Exception) {
        null
    }

    suspend fun photoGroups(
        ctx: Context,
        onProgress: (Float, String) -> Unit,
    ): List<PhotoGroup> = withContext(Dispatchers.Default) {
        val items = images(ctx).filter { it.size > 0 }
        val n = items.size
        if (n < 2) return@withContext emptyList()

        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var a = x
            while (parent[a] != a) {
                parent[a] = parent[parent[a]]; a = parent[a]
            }
            return a
        }
        fun union(a: Int, b: Int) {
            val ra = find(a); val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }

        // 1) Copias idénticas: mismo tamaño y misma huella MD5
        onProgress(0f, "Buscando copias idénticas…")
        val exactIdx = HashSet<Int>()
        items.indices.groupBy { items[it].size }.values.filter { it.size > 1 }.forEach { idxs ->
            idxs.groupBy { md5(ctx, items[it].uri) }.forEach { (hash, g) ->
                if (hash != null && g.size > 1) {
                    exactIdx += g
                    for (k in 1 until g.size) union(g[0], g[k])
                }
            }
        }

        // 2) Fotos parecidas: huella visual + nitidez
        val hashes = LongArray(n)
        val sharp = DoubleArray(n)
        val ok = BooleanArray(n)
        for (i in 0 until n) {
            if (i % 10 == 0) onProgress(i.toFloat() / n, "Analizando foto ${i + 1} de $n…")
            val bmp = thumb(ctx, items[i].uri, 256) ?: continue
            hashes[i] = dHash(bmp)
            sharp[i] = sharpness(bmp)
            ok[i] = true
            bmp.recycle()
        }
        onProgress(1f, "Comparando fotos…")
        val order = (0 until n).filter { ok[it] }.sortedBy { items[it].date }
        for (a in order.indices) {
            val i = order[a]
            for (b in a + 1 until order.size) {
                val j = order[b]
                val d = java.lang.Long.bitCount(hashes[i] xor hashes[j])
                if (d <= 3) {
                    union(i, j)
                } else if (d <= 10 && abs(items[j].date - items[i].date) < 120_000) {
                    union(i, j)
                }
            }
        }

        // 3) Elegir la mejor de cada grupo
        val groups = (0 until n).groupBy { find(it) }.values.filter { it.size > 1 }
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
        )
        val result = mutableListOf<PhotoGroup>()
        groups.forEachIndexed { gi, g ->
            onProgress(gi.toFloat() / groups.size, "Eligiendo la mejor foto de cada grupo…")
            val exact = g.all { it in exactIdx } && g.map { items[it].size }.distinct().size == 1
            if (exact) {
                val sorted = g.sortedBy { items[it].date }
                result += PhotoGroup(
                    sorted.mapIndexed { k, i ->
                        ScoredPhoto(items[i], 0.0, k == 0, if (k == 0) "Original (la más antigua)" else "")
                    },
                    true
                )
            } else {
                result += scoreGroup(ctx, items, g, sharp, detector)
            }
        }
        detector.close()
        result.sortedByDescending { grp -> grp.photos.filter { !it.best }.sumOf { it.item.size } }
    }

    private suspend fun scoreGroup(
        ctx: Context,
        items: List<MediaItem>,
        g: List<Int>,
        sharp: DoubleArray,
        detector: FaceDetector,
    ): PhotoGroup {
        val maxSharp = g.maxOf { sharp[it] }.coerceAtLeast(1e-6)
        val maxRes = g.maxOf { items[it].width.toLong() * items[it].height }.coerceAtLeast(1L)
        val eyes = DoubleArray(g.size) { -1.0 }
        for (k in g.indices) {
            val bmp = thumb(ctx, items[g[k]].uri, 480) ?: continue
            val faces = runCatching { detector.process(InputImage.fromBitmap(bmp, 0)).await() }.getOrNull()
            if (!faces.isNullOrEmpty()) {
                eyes[k] = faces.map { f ->
                    minOf(f.leftEyeOpenProbability ?: 0.5f, f.rightEyeOpenProbability ?: 0.5f).toDouble()
                }.average()
            }
            bmp.recycle()
        }
        val anyFaces = eyes.any { it >= 0 }
        val scores = g.mapIndexed { k, i ->
            val s = sharp[i] / maxSharp
            val r = (items[i].width.toLong() * items[i].height).toDouble() / maxRes
            if (anyFaces) 0.5 * s + 0.4 * eyes[k].coerceAtLeast(0.0) + 0.1 * r else 0.85 * s + 0.15 * r
        }
        val bestK = scores.indices.maxByOrNull { scores[it] } ?: 0
        val reason = if (anyFaces && eyes[bestK] > 0.6) "La más nítida y con ojos abiertos" else "La más nítida"
        return PhotoGroup(
            g.mapIndexed { k, i -> ScoredPhoto(items[i], scores[k], k == bestK, if (k == bestK) reason else "") },
            false
        )
    }

    // ---------- Contactos ----------

    private fun norm(s: String): String = s.filter { it.isDigit() }.takeLast(8)

    suspend fun contactGroups(ctx: Context): List<ContactGroup> = withContext(Dispatchers.IO) {
        val map = LinkedHashMap<Long, Triple<String, String, MutableList<String>>>()
        val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val proj = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        ctx.contentResolver.query(phone, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val e = map.getOrPut(id) {
                    Triple(c.getString(1) ?: "", c.getString(2) ?: "(Sin nombre)", mutableListOf())
                }
                val num = c.getString(3)
                if (num != null && num !in e.third) e.third += num
            }
        }
        val contacts = map.map { (id, t) -> ContactInfo(id, t.first, t.second, t.third) }
        val n = contacts.size
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var a = x
            while (parent[a] != a) {
                parent[a] = parent[parent[a]]; a = parent[a]
            }
            return a
        }
        val seen = HashMap<String, Int>()
        contacts.forEachIndexed { i, ct ->
            val keys = ct.numbers.map { "n:" + norm(it) }.filter { it.length >= 9 }.toMutableSet()
            val nm = ct.name.trim().lowercase()
            if (nm.isNotEmpty() && nm != "(sin nombre)") keys += "m:$nm"
            keys.forEach { k ->
                val j = seen.putIfAbsent(k, i)
                if (j != null) {
                    val ra = find(i); val rb = find(j)
                    if (ra != rb) parent[ra] = rb
                }
            }
        }
        (0 until n).groupBy { find(it) }.values.filter { it.size > 1 }.map { g ->
            val list = g.map { contacts[it] }
            val allNums = list.flatMap { ct -> ct.numbers.map { norm(it) }.distinct() }
            val reason = if (allNums.size != allNums.distinct().size) "Mismo número" else "Mismo nombre"
            ContactGroup(list, reason)
        }.sortedBy { it.contacts.first().name.lowercase() }
    }

    fun contactUri(c: ContactInfo): Uri = ContactsContract.Contacts.getLookupUri(c.id, c.lookupKey)

    fun deleteContact(ctx: Context, c: ContactInfo): Boolean =
        runCatching { ctx.contentResolver.delete(contactUri(c), null, null) > 0 }.getOrDefault(false)
}
