package com.example.banyuapplication.ml

import android.content.Context
import com.example.banyuapplication.ml.WaterQualityModelLstm
import com.example.banyuapplication.model.Prediction
import com.example.banyuapplication.model.SensorData
import kotlinx.coroutines.*
import org.tensorflow.lite.DataType
import org.tensorflow.lite.support.tensorbuffer.TensorBuffer

class WaterQualityPredictor(
    private val context: Context,
    private val predictorListener: PredictorListener?
) {
    private var model: WaterQualityModelLstm? = null
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val sequenceLength = 8
    private val features = 3

    // Normalisasi data
    private val phMin = 0f
    private val phMax = 14f
    private val tdsMin = 0f
    private val tdsMax = 1000f
    private val tempMin = 10f
    private val tempMax = 40f

    init {
        setupModel()
    }

    private fun setupModel() {
        try {
            model = WaterQualityModelLstm.newInstance(context)
        } catch (e: Exception) {
            predictorListener?.onError("Model setup failed: ${e.message}")
        }
    }

    fun predict(historyData: List<SensorData>) {
        scope.launch {
            try {
                if (model == null) {
                    withContext(Dispatchers.Main) {
                        predictorListener?.onError("Model is not initialized.")
                    }
                    return@launch
                }

                if (historyData.size < sequenceLength) {
                    withContext(Dispatchers.Main) {
                        predictorListener?.onError("Insufficient data for prediction. Need $sequenceLength entries.")
                    }
                    return@launch
                }

                val sortedData = historyData.sortedBy { it.timestamp }.takeLast(sequenceLength)
                val inputTensor = prepareInputTensor(sortedData)

                withContext(Dispatchers.Main) {
                    val startTime = System.currentTimeMillis()
                    val outputs = model!!.process(inputTensor)
                    val inferenceTime = System.currentTimeMillis() - startTime

                    val prediction = mapOutput(outputs.outputFeature0AsTensorBuffer, sortedData)
                    predictorListener?.onResults(prediction, inferenceTime)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    predictorListener?.onError("Prediction failed: ${e.message}")
                }
            }
        }
    }

    private fun prepareInputTensor(data: List<SensorData>): TensorBuffer {
        val inputBuffer = TensorBuffer.createFixedSize(intArrayOf(1, sequenceLength, features), DataType.FLOAT32)
        val flatData = FloatArray(sequenceLength * features)

        for (i in data.indices) {
            val index = i * features

            val normalizedPh = data[i].pH?.let { (it - phMin) / (phMax - phMin) } ?: 0.5f
            val normalizedTds = data[i].tds?.toFloat()?.let { (it - tdsMin) / (tdsMax - tdsMin) } ?: 0.5f
            val normalizedTemp = (data[i].temperature - tempMin) / (tempMax - tempMin)

            flatData[index] = normalizedPh
            flatData[index + 1] = normalizedTds
            flatData[index + 2] = normalizedTemp
        }

        inputBuffer.loadArray(flatData)
        return inputBuffer
    }

    private fun mapOutput(outputTensor: TensorBuffer, historyData: List<SensorData>): Prediction {
        val outputs = outputTensor.floatArray
        val maxIndex = outputs.indices.maxByOrNull { outputs[it] } ?: 0

        val tempValues = historyData.map { it.temperature }
        val predictedTemp = predictNextValue(tempValues)

        val phValues = historyData.mapNotNull { it.pH }
        val predictedPH = phValues.takeIf { it.isNotEmpty() }?.let { predictNextValue(it) }

        val tdsValues = historyData.mapNotNull { it.tds?.toFloat() }
        val predictedTDS = tdsValues.takeIf { it.isNotEmpty() }?.let { predictNextValue(it)?.toInt() }

        return Prediction(
            deviceId = historyData.first().deviceId,
            predictedTemperature = String.format("%.1f", predictedTemp).toFloat(),
            predictedPH = predictedPH?.let { String.format("%.1f", it).toFloat() },
            predictedTDS = predictedTDS,
            timestamp = System.currentTimeMillis() + (3 * 60 * 60 * 1000),
            accuracy = outputs[maxIndex]
        )
    }

    private fun predictNextValue(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        if (values.size == 1) return values[0]

        val trend = values.zipWithNext { a, b -> b - a }.average().toFloat()
        return values.last() + (trend * 3)
    }

    fun close() {
        model?.close()
        scope.cancel()
    }

    interface PredictorListener {
        fun onError(error: String)
        fun onResults(prediction: Prediction, inferenceTime: Long)
    }
}
