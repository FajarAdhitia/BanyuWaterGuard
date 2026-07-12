package com.example.banyuapplication.data.repository

import android.content.Context
import android.util.Log
import com.example.banyuapplication.data.source.firebase.RealtimeDatabaseSource
import com.example.banyuapplication.ml.WaterQualityPredictor
import com.example.banyuapplication.model.Prediction
import com.example.banyuapplication.model.SensorData
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File
import java.io.FileOutputStream

class PredictionRepository(
    private val realtimeDbSource: RealtimeDatabaseSource = RealtimeDatabaseSource(),
    private val context: Context? = null
) {
    private val TAG = "PredictionRepository"
    private val database = FirebaseDatabase.getInstance()
    private val predictionsRef = database.getReference("predictions")

    // Penyimpanan jadwal prediksi dalam path yang memiliki izin akses
    private val NEXT_PREDICTION_TYPE_KEY = "predictionType"
    private val NEXT_PREDICTION_TIME_KEY = "nextPredictionTime"

    // Enum untuk tipe prediksi berikutnya
    enum class NextPredictionType {
        NONE,       // Tidak ada prediksi berikutnya yang dijadwalkan
        FOLLOW_UP   // Prediksi lanjutan (yang otomatis menampilkan notifikasi)
    }

    // Konstanta untuk interval prediksi (3 jam dalam milidetik)
    private val PREDICTION_INTERVAL_MS = 3 * 60 * 60 * 1000L
//    private val PREDICTION_INTERVAL_MS = 2 * 60 * 1000L

    // Fungsi untuk mengambil prediksi terbaru dari Realtime Database
    fun getRecentPredictions(userId: String, deviceId: String): Flow<List<Prediction>> = callbackFlow {
        Log.d(TAG, "Mengambil prediksi terbaru untuk perangkat: $deviceId")

        val listener = predictionsRef.child(userId).child(deviceId)
            .limitToLast(5) // Ambil 5 prediksi terakhir
            .addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    try {
                        if (!snapshot.exists()) {
                            Log.d(TAG, "Tidak ada prediksi untuk perangkat $deviceId")
                            trySend(emptyList())
                            return
                        }

                        val predictions = mutableListOf<Prediction>()

                        for (predictionSnapshot in snapshot.children) {
                            try {
                                val predictedTemp = predictionSnapshot.child("predictedTemperature").getValue(Float::class.java) ?: 0f
                                val predictedPH = predictionSnapshot.child("predictedPH").getValue(Float::class.java)
                                val predictedTDS = predictionSnapshot.child("predictedTDS").getValue(Int::class.java)
                                val timestamp = predictionSnapshot.child("timestamp").getValue(Long::class.java) ?: 0L
                                val accuracy = predictionSnapshot.child("accuracy").getValue(Float::class.java) ?: 0f

                                val prediction = Prediction(
                                    deviceId = deviceId,
                                    predictedTemperature = predictedTemp,
                                    predictedPH = predictedPH,
                                    predictedTDS = predictedTDS,
                                    timestamp = timestamp,
                                    accuracy = accuracy
                                )

                                predictions.add(prediction)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error parsing prediction: ${predictionSnapshot.key}", e)
                            }
                        }

                        // Urutkan berdasarkan timestamp (terbaru dulu)
                        val sortedPredictions = predictions.sortedByDescending { it.timestamp }
                        Log.d(TAG, "Ditemukan ${sortedPredictions.size} prediksi untuk perangkat $deviceId")

                        trySend(sortedPredictions)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error mengambil prediksi", e)
                        trySend(emptyList())
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Error database saat mengambil prediksi: ${error.message}", error.toException())
                    trySend(emptyList())
                }
            })

        awaitClose {
            Log.d(TAG, "Menutup listener prediksi untuk perangkat: $deviceId")
            predictionsRef.child(userId).child(deviceId).removeEventListener(listener)
        }
    }

    // Fungsi untuk memeriksa jadwal follow-up dan menentukan apakah perlu prediksi baru
    // PERBAIKI: Gunakan path yang sudah ada dan memiliki izin akses
    suspend fun shouldMakeNewPrediction(userId: String, deviceId: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val scheduleRef = predictionsRef.child(userId)
                    .child(deviceId)
                    .child("schedule")

                val snapshot = scheduleRef.get().await()

                if (snapshot.exists()) {
                    val nextPredictionTypeStr = snapshot.child(NEXT_PREDICTION_TYPE_KEY).getValue(String::class.java)
                    val nextPredictionTime = snapshot.child(NEXT_PREDICTION_TIME_KEY).getValue(Long::class.java) ?: 0L
                    val currentTime = System.currentTimeMillis()

                    // 🔧 UBAH INI - Buffer dari 5 menit ke 30 detik
                    if (nextPredictionTypeStr == NextPredictionType.FOLLOW_UP.name &&
//                        Math.abs(currentTime - nextPredictionTime) < 30 * 1000) { // Buffer 30 detik
                        Math.abs(currentTime - nextPredictionTime) < 5 * 60 * 1000) {

                        Log.d(TAG, "Waktu untuk prediksi follow-up pada ${formatTimestamp(nextPredictionTime)}")
                        logToFile("Time for follow-up prediction at ${formatTimestamp(nextPredictionTime)}")
                        return@withContext true
                    }
                }

                // Logic ini menggunakan PREDICTION_INTERVAL_MS yang sudah diubah di atas
                val lastPredictionTime = getLastPredictionTime(userId, deviceId)
                val currentTime = System.currentTimeMillis()

                val shouldPredict = lastPredictionTime == 0L || (currentTime - lastPredictionTime >= PREDICTION_INTERVAL_MS)

                // 🔧 TAMBAHAN LOG UNTUK TESTING
                if (!shouldPredict) {
                    val timeRemaining = (lastPredictionTime + PREDICTION_INTERVAL_MS) - currentTime
                    val secondsRemaining = timeRemaining / 1000
                    Log.d(TAG, "Device: $deviceId - Waktu tersisa untuk prediksi berikutnya: $secondsRemaining detik")
                }

                Log.d(TAG, "Device: $deviceId - Waktu prediksi terakhir: ${formatTimestamp(lastPredictionTime)}")
                Log.d(TAG, "Device: $deviceId - Perlu prediksi baru: $shouldPredict")

                return@withContext shouldPredict
            } catch (e: Exception) {
                Log.e(TAG, "Error checking prediction schedule", e)
                logToFile("Error checking prediction schedule: ${e.message}")
                return@withContext false
            }
        }
    }

    // Fungsi untuk menghasilkan prediksi baru dengan menggunakan model TFLite
    fun generatePrediction(userId: String, deviceId: String, historyData: List<SensorData>): Flow<Result<Prediction>> = flow {
        try {
            if (historyData.size < 8) {
                logToFile("Insufficient data: ${historyData.size} items (need 8)")
                emit(Result.failure(IllegalArgumentException("Diperlukan minimal 8 data historis untuk prediksi")))
                return@flow
            }

            // Jika context null, tidak bisa membuat prediksi
            if (context == null) {
                logToFile("Context is null, cannot create predictor")
                emit(Result.failure(IllegalStateException("Context tidak tersedia untuk prediksi")))
                return@flow
            }

            logToFile("Starting prediction with ${historyData.size} history data points")

            // Gunakan WaterQualityPredictor dengan callback listener
            val prediction = withContext(Dispatchers.IO) {
                val resultDeferred = kotlinx.coroutines.CompletableDeferred<Result<Prediction>>()

                val predictor = WaterQualityPredictor(context, object : WaterQualityPredictor.PredictorListener {
                    override fun onError(error: String) {
                        logToFile("Prediction error: $error")
                        resultDeferred.complete(Result.failure(Exception(error)))
                    }

                    override fun onResults(prediction: Prediction, inferenceTime: Long) {
                        logToFile("Prediction successful in ${inferenceTime}ms")
                        resultDeferred.complete(Result.success(prediction))
                    }
                })

                try {
                    // Mulai proses prediksi
                    predictor.predict(historyData)

                    // Tunggu hasil atau error
                    val result = resultDeferred.await()

                    // Tutup predictor
                    predictor.close()

                    result
                } catch (e: Exception) {
                    logToFile("Exception during prediction: ${e.message}")
                    predictor.close()
                    Result.failure(e)
                }
            }

            // Proses hasil prediksi
            val finalResult = when {
                prediction.isSuccess && prediction.getOrNull() != null -> {
                    // Jika prediksi berhasil, simpan dan kembalikan
                    val predictionData = prediction.getOrNull()!!
                    savePrediction(userId, deviceId, predictionData)

                    // Jadwalkan follow-up prediction 3 jam kemudian
                    scheduleFollowUpPrediction(userId, deviceId)

                    logToFile("Prediction saved successfully and follow-up scheduled")
                    Result.success(predictionData)
                }
                else -> {
                    // Jika prediksi gagal, coba fallback
                    logToFile("Prediction failed or is null, trying fallback. Error: ${prediction.exceptionOrNull()?.message}")
                    val fallbackPrediction = generateFallbackPrediction(historyData)

                    if (fallbackPrediction != null) {
                        savePrediction(userId, deviceId, fallbackPrediction)

                        // Jadwalkan follow-up prediction 3 jam kemudian
                        scheduleFollowUpPrediction(userId, deviceId)

                        logToFile("Fallback prediction saved and follow-up scheduled")
                        Result.success(fallbackPrediction)
                    } else {
                        // Jika fallback juga gagal, kembalikan error asli
                        logToFile("Fallback prediction also failed")
                        prediction.exceptionOrNull()?.let {
                            Result.failure(it)
                        } ?: Result.failure(Exception("Prediksi gagal tanpa pesan error"))
                    }
                }
            }

            // Emit hasil akhir (hanya satu kali)
            emit(finalResult)

        } catch (e: Exception) {
            // Jangan biarkan CancellationException tertangkap di sini
            if (e is CancellationException) throw e

            // Tangani error di level flow
            logToFile("Error in generatePrediction flow: ${e.message}")
            Log.e(TAG, "Error dalam flow generatePrediction", e)
            emit(Result.failure(e))
        }
    }
        .catch { e ->
            // Abaikan semua CancellationException
            if (e is CancellationException) throw e

            logToFile("Flow exception caught in catch operator: ${e.message}")
            emit(Result.failure(Exception("Error dalam flow prediksi: ${e.message}")))
        }
        .flowOn(Dispatchers.IO)

    /**
     * Menjadwalkan prediksi follow-up 3 jam kemudian
     * PERBAIKI: Gunakan path yang sudah memiliki izin akses
     */
    private suspend fun scheduleFollowUpPrediction(userId: String, deviceId: String) {
        withContext(Dispatchers.IO) {
            try {
                val currentTime = System.currentTimeMillis()
                val followUpTime = currentTime + PREDICTION_INTERVAL_MS

                // Simpan informasi jadwal di dalam struktur prediksi yang sudah ada
                val scheduleRef = predictionsRef.child(userId)
                    .child(deviceId)
                    .child("schedule") // Gunakan "schedule" di bawah path prediksi

                val scheduleData = mapOf(
                    NEXT_PREDICTION_TYPE_KEY to NextPredictionType.FOLLOW_UP.name,
                    NEXT_PREDICTION_TIME_KEY to followUpTime
                )

                scheduleRef.setValue(scheduleData).await()

                Log.d(TAG, "Follow-up prediction scheduled for ${formatTimestamp(followUpTime)}")
                logToFile("Follow-up prediction scheduled for ${formatTimestamp(followUpTime)}")
            } catch (e: Exception) {
                Log.e(TAG, "Error scheduling follow-up prediction", e)
                logToFile("Error scheduling follow-up prediction: ${e.message}")
            }
        }
    }


    suspend fun getLastPredictionTime(userId: String, deviceId: String): Long {
        try {
            val predictions = getRecentPredictions(userId, deviceId).first()
            return if (predictions.isNotEmpty()) {
                // Dapatkan waktu timestamp terbaru dari prediksi yang ada
                predictions.maxByOrNull { it.timestamp }?.timestamp ?: 0L
            } else {
                // Jika tidak ada prediksi, kembalikan 0 agar selalu memicu prediksi baru
                0L
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error mendapatkan waktu prediksi terakhir: ${e.message}", e)
            logToFile("Error getting last prediction time: ${e.message}")
            return 0L
        }
    }

    // Metode prediksi statistik yang lebih robust untuk fallback
    private fun predictNextValueStatistical(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        if (values.size == 1) return values[0]

        // For just 2 values, use simple linear extrapolation
        if (values.size == 2) {
            val diff = values[1] - values[0]
            return values.last() + diff
        }

        // For 3+ values, use weighted moving average with trend
        val recentValues = values.takeLast(minOf(5, values.size))

        // Calculate weighted average (more recent = more weight)
        var weightedSum = 0f
        var weightSum = 0f

        recentValues.forEachIndexed { index, value ->
            val weight = index + 1
            weightedSum += value * weight
            weightSum += weight
        }

        val weightedAvg = weightedSum / weightSum

        // Calculate trend from last few points
        val diffs = recentValues.zipWithNext { a, b -> b - a }

        // Weighted trend (more recent changes have more weight)
        var trendWeightedSum = 0f
        var trendWeightSum = 0f

        diffs.forEachIndexed { index, diff ->
            val weight = index + 1
            trendWeightedSum += diff * weight
            trendWeightSum += weight
        }

        val trend = if (trendWeightSum > 0) trendWeightedSum / trendWeightSum else 0f

        // Prediction for 3 hours ahead using damping factor
        val dampingFactor = 0.8f
        return weightedAvg + (trend * 3 * dampingFactor)
    }

    // Fungsi fallback untuk membuat prediksi jika model ML gagal
    private fun generateFallbackPrediction(historyData: List<SensorData>): Prediction? {
        try {
            if (historyData.size < 3) return null

            val sortedData = historyData.sortedBy { it.timestamp }.takeLast(8)

            // Prediksi suhu dengan metode statistik
            val tempValues = sortedData.map { it.temperature }
            val predictedTemp = predictNextValueStatistical(tempValues)

            // Prediksi pH jika ada
            val phValues = sortedData.mapNotNull { it.pH }
            val predictedPH = if (phValues.isNotEmpty()) predictNextValueStatistical(phValues) else null

            // Prediksi TDS jika ada
            val tdsValues = sortedData.mapNotNull { it.tds?.toFloat() }
            val predictedTDS = if (tdsValues.isNotEmpty()) predictNextValueStatistical(tdsValues).toInt() else null

            // Gunakan Locale.US untuk memastikan format angka selalu menggunakan titik
            // sebagai pemisah desimal, bukan koma
            return Prediction(
                deviceId = sortedData.first().deviceId,
                predictedTemperature = parseFloatSafe(String.format(Locale.US, "%.1f", predictedTemp)),
                predictedPH = predictedPH?.let { parseFloatSafe(String.format(Locale.US, "%.1f", it)) },
                predictedTDS = predictedTDS,
                timestamp = System.currentTimeMillis(),
                accuracy = 0.7f // Default accuracy for fallback prediction
            )
        } catch (e: Exception) {
            logToFile("Failed to generate fallback prediction: ${e.message}")
            Log.e(TAG, "Error generating fallback prediction", e)
            return null
        }
    }

    /**
     * Fungsi untuk mengkonversi string ke float dengan menangani format angka berbeda
     * Mendukung format seperti "29,2" (koma sebagai pemisah desimal) dan "29.2" (titik sebagai pemisah desimal)
     */
    private fun parseFloatSafe(value: String): Float {
        return try {
            // Coba parsing langsung, untuk menangani angka dengan format US/internasional (titik)
            value.toFloat()
        } catch (e: NumberFormatException) {
            try {
                // Jika gagal, coba ganti koma dengan titik (untuk format angka Indonesia/Eropa)
                value.replace(',', '.').toFloat()
            } catch (e: NumberFormatException) {
                // Jika masih gagal, log error dan lempar exception
                logToFile("Error parsing float value: $value - ${e.message}")
                throw NumberFormatException("Tidak dapat mengkonversi nilai '$value' ke angka")
            }
        }
    }

    /**
     * Fungsi untuk mengkonversi string ke integer dengan menangani format angka berbeda
     * Mendukung format dengan koma dan titik sebagai pemisah ribuan
     */
    private fun parseIntSafe(value: String): Int {
        return try {
            // Coba parsing langsung
            value.toInt()
        } catch (e: NumberFormatException) {
            try {
                // Jika gagal, coba bersihkan dari karakter non-digit kecuali minus di awal
                val cleaned = if (value.startsWith("-")) {
                    "-" + value.substring(1).filter { it.isDigit() }
                } else {
                    value.filter { it.isDigit() }
                }
                cleaned.toInt()
            } catch (e: NumberFormatException) {
                // Jika masih gagal, log error dan lempar exception
                logToFile("Error parsing integer value: $value - ${e.message}")
                throw NumberFormatException("Tidak dapat mengkonversi nilai '$value' ke integer")
            }
        }
    }

    // Fungsi untuk menyimpan prediksi ke Realtime Database
    suspend fun savePrediction(userId: String, deviceId: String, prediction: Prediction) {
        withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "Menyimpan prediksi untuk perangkat $deviceId: temp=${prediction.predictedTemperature}, pH=${prediction.predictedPH}, TDS=${prediction.predictedTDS}")
                logToFile("Saving prediction: temp=${prediction.predictedTemperature}, pH=${prediction.predictedPH}, TDS=${prediction.predictedTDS}")

                // Gunakan timestamp sebagai key untuk memudahkan pengurutan
                val predictionId = prediction.timestamp.toString()

                // Simpan ke Realtime Database
                predictionsRef.child(userId)
                    .child(deviceId)
                    .child(predictionId)
                    .setValue(prediction)
                    .await()

                Log.d(TAG, "Prediksi berhasil disimpan")
                logToFile("Prediction saved successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Error saat menyimpan prediksi", e)
                logToFile("Error saving prediction: ${e.message}")
            }
        }
    }

    // Helper function untuk memformat timestamp
    private fun formatTimestamp(timestamp: Long): String {
        if (timestamp == 0L) return "belum pernah"
        val date = Date(timestamp)
        val format = SimpleDateFormat("dd MMM yyyy HH:mm:ss", Locale.getDefault())
        return format.format(date)
    }

    // Fungsi untuk logging
    private fun logToFile(message: String) {
        try {
            if (context == null) return

            val logFile = File(context.getExternalFilesDir(null), "banyu_prediction.log")
            if (!logFile.exists()) {
                logFile.createNewFile()
            }
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            val logMessage = "$timestamp: $message\n"
            FileOutputStream(logFile, true).use { it.write(logMessage.toByteArray()) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write to log file: ${e.message}")
        }
    }
}