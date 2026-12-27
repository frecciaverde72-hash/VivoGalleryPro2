package com.vivo.gallerypro

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

private val VivoBlue = Color(0xFF415FFF)
private val VivoZeiss = Color(0xFF0055A5)
private val VivoDarkBg = Color(0xFF0B0D12)
private val VivoSurface = Color(0xFF141821)
private val VivoCard = Color(0xFF1B202C)
private val BadgeJpeg = Color(0xFF0EA5E9)
private val BadgeRaw = Color(0xFFF59E0B)
private val BadgeSRaw = Color(0xFF10B981)

enum class PhotoFormat(val label: String, val bitDepth: String) {
    ALL("Tutti", "Universale"),
    JPEG("JPEG", "8-bit sRGB"),
    RAW("RAW", "12-bit DNG"),
    S_RAW("S-RAW", "14-bit SuperRAW")
}

data class VivoExifData(
    val deviceModel: String = Build.MODEL ?: "vivo Smartphone",
    val iso: String = "Auto",
    val aperture: String = "f/1.8",
    val shutter: String = "1/100s",
    val focalLength: String = "24mm"
)

data class VivoPhoto(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val format: PhotoFormat,
    val sizeMB: Double,
    val albumName: String,
    val width: Int,
    val height: Int,
    val isFavorite: Boolean = false
)

data class LabSettings(
    val exposure: Float = 1.0f,
    val contrast: Float = 1.0f,
    val saturation: Float = 1.0f,
    val warmth: Float = 0.0f,
    val watermarkEnabled: Boolean = false
)

object ThumbnailCache {
    private val cache = object : LruCache<Long, Bitmap>(60) {}
    fun get(id: Long): Bitmap? = cache.get(id)
    fun put(id: Long, bitmap: Bitmap) {
        if (cache.get(id) == null) cache.put(id, bitmap)
    }
}

object VivoMediaRepository {
    suspend fun scanDevicePhotos(context: Context): List<VivoPhoto> = withContext(Dispatchers.IO) {
        val photos = mutableListOf<VivoPhoto>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "IMG_$id.jpg"
                    val sizeBytes = cursor.getLong(sizeCol)
                    val sizeMB = sizeBytes / (1024.0 * 1024.0)
                    val mime = (cursor.getString(mimeCol) ?: "").lowercase(Locale.ROOT)
                    val bucket = cursor.getString(bucketCol) ?: "Fotocamera"
                    val width = cursor.getInt(widthCol)
                    val height = cursor.getInt(heightCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

                    photos.add(
                        VivoPhoto(
                            id = id,
                            uri = uri,
                            displayName = name,
                            format = detectVivoFormat(name, mime, sizeMB),
                            sizeMB = sizeMB,
                            albumName = bucket,
                            width = width,
                            height = height
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        photos
    }

    private fun detectVivoFormat(fileName: String, mimeType: String, sizeMB: Double): PhotoFormat {
        val lower = fileName.lowercase(Locale.ROOT)
        val isRawFile = lower.endsWith(".dng") || lower.endsWith(".raw") ||
            lower.endsWith(".sraw") || mimeType.contains("dng") || mimeType.contains("raw")

        return when {
            lower.contains("sraw") || lower.contains("superraw") || lower.contains("super_raw") -> PhotoFormat.S_RAW
            isRawFile && sizeMB >= 35.0 -> PhotoFormat.S_RAW
            isRawFile -> PhotoFormat.RAW
            else -> PhotoFormat.JPEG
        }
    }

    suspend fun loadThumbnailBitmap(context: Context, photo: VivoPhoto): Bitmap? = withContext(Dispatchers.IO) {
        ThumbnailCache.get(photo.id)?.let { return@withContext it }
        try {
            val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(photo.uri, Size(420, 420), null)
            } else {
                decodeSampledBitmap(context, photo.uri, 420)
            }
            if (bmp != null) ThumbnailCache.put(photo.id, bmp)
            bmp
        } catch (e: Exception) {
            decodeSampledBitmap(context, photo.uri, 420)
        }
    }

    suspend fun loadFullBitmap(context: Context, uri: Uri, maxDim: Int = 1920): Bitmap? = withContext(Dispatchers.IO) {
        decodeSampledBitmap(context, uri, maxDim)
    }

    private fun decodeSampledBitmap(context: Context, uri: Uri, reqSize: Int): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, boundsOpts)
            }
            var sampleSize = 1
            val maxSide = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxSide / sampleSize > reqSize && sampleSize < 16) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            }
        } catch (e: Exception) {
            null
        }
    }

    suspend fun readExif(context: Context, uri: Uri): VivoExifData = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)
                    ?.takeIf { it.isNotBlank() } ?: (Build.MODEL ?: "vivo Smartphone")
                val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                    ?: exif.getAttribute("ISOSpeedRatings") ?: "Auto"
                val fNum = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" } ?: "f/1.8"
                val expRaw = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()
                val shutter = when {
                    expRaw == null || expRaw <= 0.0 -> "Auto"
                    expRaw < 1.0 -> "1/${(1.0 / expRaw).toInt()}s"
                    else -> "${String.format(Locale.US, "%.1f", expRaw)}s"
                }
                val focalVal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
                val focal = if (focalVal > 0) "${focalVal.toInt()}mm" else "24mm"

                VivoExifData(model, iso, fNum, shutter, focal)
            } ?: VivoExifData()
        } catch (e: Exception) {
            VivoExifData()
        }
    }
}

object VivoImageProcessor {
    fun buildColorMatrixValues(lab: LabSettings): FloatArray {
        val cm = android.graphics.ColorMatrix()
        val satMatrix = android.graphics.ColorMatrix().apply { setSaturation(lab.saturation) }
        cm.postConcat(satMatrix)

        val c = lab.contrast
        val e = lab.exposure
        val translate = (-0.5f * c + 0.5f) * 255f
        val expCon = android.graphics.ColorMatrix(
            floatArrayOf(
                c * e, 0f, 0f, 0f, translate,
                0f, c * e, 0f, 0f, translate,
                0f, 0f, c * e, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(expCon)

        if (lab.warmth > 0f) {
            val rBoost = 1f + lab.warmth * 0.25f
            val bReduce = 1f - lab.warmth * 0.22f
            val warmMatrix = android.graphics.ColorMatrix(
                floatArrayOf(
                    rBoost, 0f, 0f, 0f, 0f,
                    0f, 1f, 0f, 0f, 0f,
                    0f, 0f, bReduce, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(warmMatrix)
        }
        return cm.array
    }

    suspend fun exportToJpeg(
        context: Context,
        sourceBitmap: Bitmap,
        photo: VivoPhoto,
        exif: VivoExifData,
        lab: LabSettings
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val imgW = sourceBitmap.width
            val imgH = sourceBitmap.height
            val wmHeight = if (lab.watermarkEnabled) (imgH * 0.11f).toInt().coerceAtLeast(110) else 0

            val outBitmap = Bitmap.createBitmap(imgW, imgH + wmHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(outBitmap)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(buildColorMatrixValues(lab))
            }
            canvas.drawBitmap(sourceBitmap, 0f, 0f, paint)

            if (lab.watermarkEnabled && wmHeight > 0) {
                val bgPaint = Paint().apply { color = android.graphics.Color.WHITE }
                canvas.drawRect(0f, imgH.toFloat(), imgW.toFloat(), (imgH + wmHeight).toFloat(), bgPaint)

                val padX = imgW * 0.035f
                val midY = imgH + wmHeight * 0.56f

                val devicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.parseColor("#0F172A")
                    textSize = wmHeight * 0.32f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                canvas.drawText(exif.deviceModel, padX, midY, devicePaint)

                val sepX = padX + devicePaint.measureText(exif.deviceModel) + 24f
                val sepPaint = Paint().apply {
                    color = android.graphics.Color.parseColor("#CBD5E1")
                    strokeWidth = 3f
                }
                canvas.drawLine(sepX, imgH + wmHeight * 0.25f, sepX, imgH + wmHeight * 0.75f, sepPaint)

                val zeissPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.parseColor("#0055A5")
                    textSize = wmHeight * 0.28f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                canvas.drawText("ZEISS", sepX + 24f, midY, zeissPaint)

                val exifPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.parseColor("#1E293B")
                    textSize = wmHeight * 0.23f
                    textAlign = Paint.Align.RIGHT
                    typeface = Typeface.MONOSPACE
                }
                val exifText = "${exif.focalLength}  ${exif.aperture}  ${exif.shutter}  ISO${exif.iso}"
                canvas.drawText(exifText, imgW - padX, imgH + wmHeight * 0.44f, exifPaint)

                val fmtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.parseColor("#64748B")
                    textSize = wmHeight * 0.19f
                    textAlign = Paint.Align.RIGHT
                }
                canvas.drawText("${photo.format.label} · ${photo.format.bitDepth}", imgW - padX, imgH + wmHeight * 0.72f, fmtPaint)
            }

            val fileName = "VIVO_${photo.format.label}_${System.currentTimeMillis()}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/VivoGalleryPro")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val resolver = context.contentResolver
            val outUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Impossibile creare il file in Galleria")

            resolver.openOutputStream(outUri)?.use { stream ->
                outBitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            } ?: throw IOException("Errore apertura stream di scrittura")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(outUri, values, null, null)
            }
            outBitmap.recycle()
            Result.success(fileName)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = VivoBlue,
                    background = VivoDarkBg,
                    surface = VivoSurface,
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = VivoDarkBg) {
                    VivoGalleryApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VivoGalleryApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val requiredPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, requiredPermission) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    var allPhotos by remember { mutableStateOf<List<VivoPhoto>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var activeFormat by remember { mutableStateOf(PhotoFormat.ALL) }
    var activeAlbum by remember { mutableStateOf("Tutti") }
    var selectedPhoto by remember { mutableStateOf<VivoPhoto?>(null) }

    fun reloadGallery() {
        scope.launch {
            isLoading = true
            allPhotos = VivoMediaRepository.scanDevicePhotos(context)
            isLoading = false
        }
    }

    LaunchedEffect(hasPermission) {
        if (hasPermission) reloadGallery()
    }

    val albums = remember(allPhotos) {
        listOf("Tutti", "Preferiti") + allPhotos.map { it.albumName }.distinct().sorted()
    }

    val filteredPhotos = remember(allPhotos, activeFormat, activeAlbum) {
        allPhotos.filter { photo ->
            val matchFmt = activeFormat == PhotoFormat.ALL || photo.format == activeFormat
            val matchAlbum = when (activeAlbum) {
                "Tutti" -> true
                "Preferiti" -> photo.isFavorite
                else -> photo.albumName == activeAlbum
            }
            matchFmt && matchAlbum
        }
    }

    Scaffold(
        containerColor = VivoDarkBg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = VivoSurface),
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("vivo Galleria", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "ZEISS LAB",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF38BDF8),
                                modifier = Modifier
                                    .background(VivoZeiss.copy(alpha = 0.25f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = "${Build.MODEL ?: "vivo"} · JPEG · RAW · S-RAW",
                            fontSize = 11.sp,
                            color = Color.Gray
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { if (hasPermission) reloadGallery() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Aggiorna", tint = Color.White)
                    }
                }
            )
        }
    ) { padding ->
        if (!hasPermission) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = VivoBlue, modifier = Modifier.size(64.dp))
                    Spacer(Modifier.height(16.dp))
                    Text("Accesso alla Galleria vivo", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Concedi il permesso per leggere e sviluppare i tuoi scatti JPEG, RAW (DNG) e S-RAW direttamente sullo smartphone.",
                        color = Color.LightGray,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = { permissionLauncher.launch(requiredPermission) },
                        colors = ButtonDefaults.buttonColors(containerColor = VivoBlue),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Consenti Accesso Foto", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PhotoFormat.values().forEach { fmt ->
                        val count = if (fmt == PhotoFormat.ALL) allPhotos.size else allPhotos.count { it.format == fmt }
                        val selected = activeFormat == fmt
                        FilterChip(
                            selected = selected,
                            onClick = { activeFormat = fmt },
                            label = { Text("${fmt.label} ($count)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = VivoBlue,
                                selectedLabelColor = Color.White,
                                containerColor = VivoCard,
                                labelColor = Color.LightGray
                            )
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    albums.forEach { album ->
                        val selected = activeAlbum == album
                        Text(
                            text = album,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) VivoBlue else Color.Gray,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) VivoBlue.copy(alpha = 0.16f) else VivoSurface)
                                .clickable { activeAlbum = album }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                when {
                    isLoading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = VivoBlue)
                        }
                    }
                    filteredPhotos.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Nessuna foto trovata per questo filtro.", color = Color.Gray, fontSize = 13.sp)
                        }
                    }
                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 115.dp),
                            contentPadding = PaddingValues(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(filteredPhotos, key = { it.id }) { photo ->
                                PhotoGridCard(
                                    photo = photo,
                                    onClick = { selectedPhoto = photo },
                                    onToggleFavorite = {
                                        allPhotos = allPhotos.map {
                                            if (it.id == photo.id) it.copy(isFavorite = !it.isFavorite) else it
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selectedPhoto?.let { current ->
        PhotoProViewerModal(
            photo = current,
            onDismiss = { selectedPhoto = null },
            onToggleFavorite = {
                allPhotos = allPhotos.map {
                    if (it.id == current.id) it.copy(isFavorite = !it.isFavorite) else it
                }
                selectedPhoto = current.copy(isFavorite = !current.isFavorite)
            },
            onChangeFormatTag = { newFormat ->
                allPhotos = allPhotos.map {
                    if (it.id == current.id) it.copy(format = newFormat) else it
                }
                selectedPhoto = current.copy(format = newFormat)
            },
            onExportSuccess = { fileName ->
                scope.launch {
                    snackbarHostState.showSnackbar("Esportata in Pictures/VivoGalleryPro/$fileName")
                    reloadGallery()
                }
            },
            onExportError = { msg ->
                scope.launch { snackbarHostState.showSnackbar("Errore export: $msg") }
            }
        )
    }
}

@Composable
fun PhotoGridCard(
    photo: VivoPhoto,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    val context = LocalContext.current
    var thumb by remember(photo.id) { mutableStateOf(ThumbnailCache.get(photo.id)) }

    LaunchedEffect(photo.id) {
        if (thumb == null) thumb = VivoMediaRepository.loadThumbnailBitmap(context, photo)
    }

    val badgeColor = when (photo.format) {
        PhotoFormat.S_RAW -> BadgeSRaw
        PhotoFormat.RAW -> BadgeRaw
        else -> BadgeJpeg
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(VivoCard)
            .clickable(onClick = onClick)
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = photo.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Image, contentDescription = null, tint = Color.DarkGray)
            }
        }

        Text(
            text = photo.format.label,
            fontSize = 9.sp,
            fontWeight = FontWeight.ExtraBold,
            color = if (photo.format == PhotoFormat.RAW) Color.Black else Color.White,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .background(badgeColor, RoundedCornerShape(5.dp))
                .padding(horizontal = 5.dp, vertical = 2.dp)
        )

        IconButton(
            onClick = onToggleFavorite,
            modifier = Modifier.align(Alignment.TopEnd).size(32.dp).padding(4.dp)
        ) {
            Icon(
                imageVector = if (photo.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = "Preferito",
                tint = if (photo.isFavorite) Color(0xFFF43F5E) else Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(16.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Text(
                text = String.format(Locale.US, "%.1f MB", photo.sizeMB),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = Color.White,
                maxLines = 1
            )
        }
    }
}

@Composable
fun PhotoProViewerModal(
    photo: VivoPhoto,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onChangeFormatTag: (PhotoFormat) -> Unit,
    onExportSuccess: (String) -> Unit,
    onExportError: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var fullBitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var exif by remember(photo.id) { mutableStateOf(VivoExifData()) }
    var lab by remember(photo.id) { mutableStateOf(LabSettings()) }
    var activeTab by remember { mutableStateOf(0) }
    var compareMode by remember { mutableStateOf(false) }
    var splitFraction by remember { mutableStateOf(0.5f) }
    var isExporting by remember { mutableStateOf(false) }

    LaunchedEffect(photo.id) {
        fullBitmap = VivoMediaRepository.loadFullBitmap(context, photo.uri)
        exif = VivoMediaRepository.readExif(context, photo.uri)
    }

    val colorMatrixFilter = remember(lab) {
        ColorFilter.colorMatrix(ColorMatrix(VivoImageProcessor.buildColorMatrixValues(lab)))
    }

    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            modifier = Modifier.fillMaxWidth().background(VivoSurface).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Chiudi", tint = Color.White)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(photo.displayName, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White)
                Text("${photo.format.label} · ${exif.deviceModel}", fontSize = 11.sp, color = Color.Gray, maxLines = 1)
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (photo.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "Preferito",
                    tint = if (photo.isFavorite) Color(0xFFF43F5E) else Color.White
                )
            }
            TextButton(
                onClick = { compareMode = !compareMode },
                colors = ButtonDefaults.textButtonColors(contentColor = if (compareMode) VivoBlue else Color.White)
            ) {
                Text("A/B", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Button(
                onClick = {
                    val bmp = fullBitmap ?: return@Button
                    scope.launch {
                        isExporting = true
                        val result = VivoImageProcessor.exportToJpeg(context, bmp, photo, exif, lab)
                        isExporting = false
                        result.onSuccess(onExportSuccess).onFailure { onExportError(it.message ?: "Errore sconosciuto") }
                    }
                },
                enabled = !isExporting && fullBitmap != null,
                colors = ButtonDefaults.buttonColors(containerColor = VivoBlue),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(if (isExporting) "..." else "Esporta", fontSize = 12.sp)
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            if (fullBitmap == null) {
                CircularProgressIndicator(color = VivoBlue)
            } else {
                var boxWidthPx by remember { mutableStateOf(1f) }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                            .onSizeChanged { boxWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                            .pointerInput(compareMode) {
                                if (compareMode) {
                                    detectHorizontalDragGestures { _, dragAmount ->
                                        splitFraction = (splitFraction + dragAmount / boxWidthPx).coerceIn(0.05f, 0.95f)
                                    }
                                }
                            }
                    ) {
                        Image(
                            bitmap = fullBitmap!!.asImageBitmap(),
                            contentDescription = "Sviluppata",
                            contentScale = ContentScale.Fit,
                            colorFilter = colorMatrixFilter,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (compareMode) {
                            val leftClip = GenericShape { size, _ ->
                                moveTo(0f, 0f)
                                lineTo(size.width * splitFraction, 0f)
                                lineTo(size.width * splitFraction, size.height)
                                lineTo(0f, size.height)
                                close()
                            }
                            Image(
                                bitmap = fullBitmap!!.asImageBitmap(),
                                contentDescription = "Originale",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth().clip(leftClip)
                            )
                            Box(modifier = Modifier.matchParentSize()) {
                                Text(
                                    "ORIGINALE",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(8.dp)
                                        .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                                Text(
                                    "SVILUPPATA",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp)
                                        .background(VivoBlue.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    if (lab.watermarkEnabled) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color.White, RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(exif.deviceModel, color = Color(0xFF0F172A), fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                Text("  |  ", color = Color.LightGray, fontSize = 12.sp)
                                Text("ZEISS", color = VivoZeiss, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    "${exif.focalLength} · ${exif.aperture} · ${exif.shutter} · ISO${exif.iso}",
                                    color = Color(0xFF1E293B),
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp
                                )
                                Text("${photo.format.label} · ${photo.format.bitDepth}", color = Color.Gray, fontSize = 9.sp)
                            }
                        }
                    }
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth().height(275.dp).background(VivoSurface).padding(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(10.dp)).padding(4.dp)) {
                listOf("Dati EXIF & Formato", "Laboratorio RAW / S-RAW").forEachIndexed { idx, title ->
                    val active = activeTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) VivoBlue else Color.Transparent)
                            .clickable { activeTab = idx }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (active) Color.White else Color.Gray)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            if (activeTab == 0) {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ExifChip("ISO", exif.iso, Modifier.weight(1f))
                        ExifChip("Apertura", exif.aperture, Modifier.weight(1f))
                        ExifChip("Tempo", exif.shutter, Modifier.weight(1f))
                        ExifChip("Focale", exif.focalLength, Modifier.weight(1f))
                    }
                    Text(
                        "Risoluzione: ${photo.width}×${photo.height} · Peso: ${String.format(Locale.US, "%.2f", photo.sizeMB)} MB · ${photo.format.bitDepth}",
                        fontSize = 11.sp,
                        color = Color.LightGray,
                        fontFamily = FontFamily.Monospace
                    )
                    Text("Etichetta Formato (JPEG / RAW / S-RAW):", fontSize = 11.sp, color = Color.Gray)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(PhotoFormat.JPEG, PhotoFormat.RAW, PhotoFormat.S_RAW).forEach { fmt ->
                            val isCurrent = photo.format == fmt
                            OutlinedButton(
                                onClick = { onChangeFormatTag(fmt) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (isCurrent) VivoBlue.copy(alpha = 0.25f) else Color.Transparent,
                                    contentColor = Color.White
                                )
                            ) {
                                Text(fmt.label, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PresetButton("ZEISS Natural", Modifier.weight(1f)) { lab = lab.copy(exposure = 1.0f, contrast = 0.96f, saturation = 0.92f, warmth = 0.05f) }
                        PresetButton("vivo Vivid", Modifier.weight(1f)) { lab = lab.copy(exposure = 1.04f, contrast = 1.18f, saturation = 1.35f, warmth = 0.08f) }
                        PresetButton("B&W Pro", Modifier.weight(1f)) { lab = lab.copy(exposure = 1.02f, contrast = 1.28f, saturation = 0.0f, warmth = 0.0f) }
                        PresetButton("Reset", Modifier.weight(0.7f)) { lab = LabSettings(watermarkEnabled = lab.watermarkEnabled) }
                    }
                    LabSliderRow("Esposizione", lab.exposure, 0.5f..1.5f) { lab = lab.copy(exposure = it) }
                    LabSliderRow("Contrasto", lab.contrast, 0.5f..1.6f) { lab = lab.copy(contrast = it) }
                    LabSliderRow("Saturazione", lab.saturation, 0.0f..2.0f) { lab = lab.copy(saturation = it) }
                    LabSliderRow("Calore WB", lab.warmth, 0.0f..0.5f) { lab = lab.copy(warmth = it) }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Cornice Watermark vivo × ZEISS", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Switch(
                            checked = lab.watermarkEnabled,
                            onCheckedChange = { lab = lab.copy(watermarkEnabled = it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = VivoBlue)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExifChip(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(10.dp)).padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, fontSize = 10.sp, color = Color.Gray)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
    }
}

@Composable
private fun PresetButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(VivoCard)
            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
    }
}

@Composable
private fun LabSliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 11.sp, color = Color.LightGray, modifier = Modifier.width(78.dp))
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = VivoBlue, activeTrackColor = VivoBlue),
            modifier = Modifier.weight(1f).height(28.dp)
        )
    }
}
