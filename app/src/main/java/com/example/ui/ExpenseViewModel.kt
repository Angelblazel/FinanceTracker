package com.example.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.model.Expense
import com.example.data.repository.ExpenseRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

sealed interface DownloadState {
    object Idle : DownloadState
    data class Downloading(val progress: Int, val downloadedMb: Double, val totalMb: Double) : DownloadState
    object Success : DownloadState
    data class Error(val message: String) : DownloadState
}

class ExpenseViewModel(private val repository: ExpenseRepository) : ViewModel() {

    private val _intelligenceMode = MutableStateFlow(repository.getIntelligenceMode())
    val intelligenceMode: StateFlow<String> = _intelligenceMode.asStateFlow()

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    fun resetDownloadState() {
        _downloadState.value = DownloadState.Idle
    }

    fun downloadModelFile() {
        viewModelScope.launch(Dispatchers.IO) {
            _downloadState.value = DownloadState.Downloading(0, 0.0, 1380.0)
            try {
                val urlString = "https://huggingface.co/raun/gemma-2b-it-cpu-int4/resolve/main/gemma-2b-it-cpu-int4.bin"
                val url = URL(urlString)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 20000
                connection.readTimeout = 20000
                connection.instanceFollowRedirects = true
                connection.connect()

                if (connection.responseCode != HttpURLConnection.HTTP_OK && 
                    connection.responseCode != HttpURLConnection.HTTP_MOVED_TEMP &&
                    connection.responseCode != HttpURLConnection.HTTP_MOVED_PERM) {
                    _downloadState.value = DownloadState.Error("Error HTTP: ${connection.responseCode} ${connection.responseMessage}")
                    return@launch
                }

                // Handle redirect if needed (HuggingFace redirects resolve to CDN)
                var activeConnection = connection
                var responseCode = connection.responseCode
                var redirectCount = 0
                while ((responseCode == HttpURLConnection.HTTP_MOVED_TEMP || responseCode == HttpURLConnection.HTTP_MOVED_PERM) && redirectCount < 5) {
                    val newUrl = activeConnection.getHeaderField("Location")
                    activeConnection.disconnect()
                    val redirectedUrl = URL(newUrl)
                    activeConnection = redirectedUrl.openConnection() as HttpURLConnection
                    activeConnection.instanceFollowRedirects = true
                    activeConnection.connect()
                    responseCode = activeConnection.responseCode
                    redirectCount++
                }

                if (responseCode != HttpURLConnection.HTTP_OK) {
                    _downloadState.value = DownloadState.Error("Error HTTP redirección: $responseCode")
                    activeConnection.disconnect()
                    return@launch
                }

                val totalLength = activeConnection.contentLengthLong
                val file = File(getModelPath())
                file.parentFile?.mkdirs()

                if (file.exists()) {
                    file.delete()
                }

                val input = BufferedInputStream(activeConnection.inputStream)
                val output = FileOutputStream(file)
                val data = ByteArray(1024 * 32) // 32KB buffer for speed
                var total: Long = 0
                var count: Int
                var lastProgressUpdate = 0L

                while (input.read(data).also { count = it } != -1) {
                    total += count
                    output.write(data, 0, count)

                    val progress = if (totalLength > 0) ((total * 100) / totalLength).toInt() else 0
                    val currentMb = total.toDouble() / (1024 * 1024)
                    val totalMb = if (totalLength > 0) totalLength.toDouble() / (1024 * 1024) else 1380.0

                    val now = System.currentTimeMillis()
                    if (now - lastProgressUpdate > 250 || progress == 100) {
                        _downloadState.value = DownloadState.Downloading(progress, currentMb, totalMb)
                        lastProgressUpdate = now
                    }
                }

                output.flush()
                output.close()
                input.close()
                activeConnection.disconnect()

                _downloadState.value = DownloadState.Success
            } catch (e: Exception) {
                android.util.Log.e("ExpenseViewModel", "Error downloading model file", e)
                _downloadState.value = DownloadState.Error(e.localizedMessage ?: "Error desconocido durante la descarga")
            }
        }
    }

    fun setIntelligenceMode(mode: String) {
        repository.setIntelligenceMode(mode)
        _intelligenceMode.value = mode
    }

    fun getInstallmentMode(): String {
        return repository.getInstallmentMode()
    }

    fun setInstallmentMode(mode: String) {
        repository.setInstallmentMode(mode)
    }

    fun isModelFilePresent(): Boolean {
        return repository.localLlmManager.isModelFilePresent()
    }

    fun isRealLlmEnabled(): Boolean {
        return repository.localLlmManager.isUseRealLlmEnabled()
    }

    fun setRealLlmEnabled(enabled: Boolean) {
        repository.localLlmManager.setUseRealLlmEnabled(enabled)
    }

    fun getModelPath(): String {
        return repository.localLlmManager.getModelPath()
    }

    fun setModelPath(path: String) {
        repository.localLlmManager.setModelPath(path)
    }

    val expenses: StateFlow<List<Expense>> = repository.allExpenses
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    fun deleteExpense(expense: Expense) {
        viewModelScope.launch {
            repository.delete(expense)
        }
    }

    fun deleteAllExpenses() {
        viewModelScope.launch {
            repository.deleteAll()
        }
    }

    fun addManualExpense(amount: Double, merchant: String, category: String, currency: String) {
        viewModelScope.launch {
            val expense = Expense(
                amount = amount,
                merchant = merchant,
                category = category,
                currency = currency,
                originalText = "Registrado manualmente",
                originalApp = "manual",
                timestamp = System.currentTimeMillis(),
                isPending = false
            )
            repository.insert(expense)
        }
    }

    fun simulateNotification(title: String, body: String, appName: String) {
        viewModelScope.launch {
            repository.processNotification(
                title = title,
                body = body,
                appName = appName,
                timestamp = System.currentTimeMillis()
            )
        }
    }

    fun triggerRealSystemNotification(context: Context, title: String, body: String) {
        val channelId = "expense_test_channel"
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Prueba de Notificaciones",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Canal para probar NotiGastos"
            }
            notificationManager.createNotificationChannel(channel)
        }

        // Add [Test] to the title so that the NotificationListenerService knows to capture it
        val testTitle = if (title.startsWith("[Test]")) title else "[Test] $title"

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(testTitle)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)

        notificationManager.notify(System.currentTimeMillis().toInt(), builder.build())
    }

    fun isNotificationAccessGranted(context: Context): Boolean {
        val pkgName = context.packageName
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        if (!flat.isNullOrEmpty()) {
            val names = flat.split(":")
            for (name in names) {
                val cn = ComponentName.unflattenFromString(name)
                if (cn != null && pkgName == cn.packageName) {
                    return true
                }
            }
        }
        return false
    }

    fun openNotificationSettings(context: Context) {
        try {
            val intent = Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            // Fallback to general settings
            val intent = Intent(Settings.ACTION_SETTINGS)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}

class ExpenseViewModelFactory(private val repository: ExpenseRepository) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ExpenseViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ExpenseViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
