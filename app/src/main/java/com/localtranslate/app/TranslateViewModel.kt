package com.localtranslate.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SetupStep {
    SELECT_SOURCE,
    SELECT_TARGET,
    DONE
}

data class TranslateLanguageOption(
    val code: String,
    val displayName: String
)

data class TranslateUiState(
    val sourceText: String = "",
    val translatedText: String = "",
    val sourceLanguage: TranslateLanguageOption = TranslateLanguageOption("en", "English"),
    val targetLanguage: TranslateLanguageOption = TranslateLanguageOption("fr", "French"),
    val isTranslating: Boolean = false,
    val isModelDownloading: Boolean = false,
    val downloadProgress: String = "",
    val downloadProgressValue: Float = 0f,
    val downloadLanguage: String = "",
    val error: String? = null,
    val isIdle: Boolean = true
)

@OptIn(ExperimentalCoroutinesApi::class)
class TranslateViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(TranslateUiState())
    val uiState: StateFlow<TranslateUiState> = _uiState.asStateFlow()

    private val _downloadedLanguages = MutableStateFlow<Set<String>>(emptySet())
    val downloadedLanguages: StateFlow<Set<String>> = _downloadedLanguages.asStateFlow()

    private val _setupStep = MutableStateFlow(SetupStep.SELECT_SOURCE)
    val setupStep: StateFlow<SetupStep> = _setupStep.asStateFlow()

    private val modelManager = RemoteModelManager.getInstance()

    private var translator: Translator? = null
    private var translationJob: Job? = null

    init {
        refreshDownloadedModels()
    }

    fun refreshDownloadedModels() {
        modelManager.getDownloadedModels(TranslateRemoteModel::class.java)
            .addOnSuccessListener { models ->
                _downloadedLanguages.value = models.mapNotNull { it.language }.toSet()
            }
    }

    val languages = listOf(
        TranslateLanguageOption("ar", "Arabic"),
        TranslateLanguageOption("zh", "Chinese (Simplified)"),
        TranslateLanguageOption("zh-TW", "Chinese (Traditional)"),
        TranslateLanguageOption("cs", "Czech"),
        TranslateLanguageOption("da", "Danish"),
        TranslateLanguageOption("nl", "Dutch"),
        TranslateLanguageOption("en", "English"),
        TranslateLanguageOption("fi", "Finnish"),
        TranslateLanguageOption("fr", "French"),
        TranslateLanguageOption("de", "German"),
        TranslateLanguageOption("el", "Greek"),
        TranslateLanguageOption("he", "Hebrew"),
        TranslateLanguageOption("hi", "Hindi"),
        TranslateLanguageOption("hu", "Hungarian"),
        TranslateLanguageOption("id", "Indonesian"),
        TranslateLanguageOption("it", "Italian"),
        TranslateLanguageOption("ja", "Japanese"),
        TranslateLanguageOption("ko", "Korean"),
        TranslateLanguageOption("ms", "Malay"),
        TranslateLanguageOption("nb", "Norwegian"),
        TranslateLanguageOption("pl", "Polish"),
        TranslateLanguageOption("pt", "Portuguese"),
        TranslateLanguageOption("ro", "Romanian"),
        TranslateLanguageOption("ru", "Russian"),
        TranslateLanguageOption("es", "Spanish"),
        TranslateLanguageOption("sv", "Swedish"),
        TranslateLanguageOption("th", "Thai"),
        TranslateLanguageOption("tr", "Turkish"),
        TranslateLanguageOption("uk", "Ukrainian"),
        TranslateLanguageOption("vi", "Vietnamese")
    )

    fun setSourceLanguage(language: TranslateLanguageOption) {
        _uiState.update { it.copy(sourceLanguage = language, translatedText = "", error = null) }
        closeTranslator()
        if (_setupStep.value == SetupStep.SELECT_SOURCE) {
            _setupStep.value = SetupStep.SELECT_TARGET
        }
    }

    fun setTargetLanguage(language: TranslateLanguageOption) {
        _uiState.update { it.copy(targetLanguage = language, translatedText = "", error = null) }
        closeTranslator()
        if (_setupStep.value == SetupStep.SELECT_TARGET) {
            _setupStep.value = SetupStep.DONE
        }
    }

    fun completeSetup() {
        _setupStep.value = SetupStep.DONE
    }

    fun swapLanguages() {
        val state = _uiState.value
        _uiState.update {
            it.copy(
                sourceLanguage = it.targetLanguage,
                targetLanguage = it.sourceLanguage,
                sourceText = it.translatedText.ifBlank { it.sourceText },
                translatedText = "",
                error = null,
                isIdle = true
            )
        }
        closeTranslator()
    }

    fun setSourceText(text: String) {
        _uiState.update { it.copy(sourceText = text, error = null) }
    }

    fun clear() {
        _uiState.update {
            TranslateUiState(
                sourceLanguage = it.sourceLanguage,
                targetLanguage = it.targetLanguage
            )
        }
    }

    fun translate() {
        val state = _uiState.value
        if (state.sourceText.isBlank() || state.isTranslating || state.isModelDownloading) return

        translationJob?.cancel()
        translationJob = viewModelScope.launch {
            _uiState.update { it.copy(isTranslating = true, error = null, isIdle = false) }

            try {
                val source = state.sourceLanguage.code
                val target = state.targetLanguage.code

                val downloadedModels = kotlinx.coroutines.suspendCancellableCoroutine<Set<TranslateRemoteModel>> { cont ->
                    modelManager.getDownloadedModels(TranslateRemoteModel::class.java)
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it, null) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(emptySet(), null) }
                }
                val downloadedLangs = downloadedModels.mapNotNull { it.language }.toSet()

                val langsNeeded = listOfNotNull(source, target)
                    .filterNot { it in downloadedLangs }
                    .distinct()

                if (langsNeeded.isNotEmpty()) {
                    _uiState.update {
                        it.copy(isModelDownloading = true)
                    }

                    val conditions = DownloadConditions.Builder().build()

                    for (lang in langsNeeded) {
                        val model = TranslateRemoteModel.Builder(lang).build()
                        _uiState.update {
                            it.copy(
                                downloadProgress = if (langsNeeded.size > 1)
                                    "Downloading $lang model (${langsNeeded.indexOf(lang) + 1}/${langsNeeded.size})..."
                                else
                                    "Downloading $lang model...",
                                downloadProgressValue = 0f,
                                downloadLanguage = lang
                            )
                        }

                        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                            modelManager.download(model, conditions)
                                .addOnSuccessListener {
                                    if (continuation.isActive) continuation.resume(Unit, null)
                                }
                                .addOnFailureListener { e ->
                                    if (continuation.isActive) {
                                        continuation.resumeWith(Result.failure(e))
                                    }
                                }
                        }
                    }
                }

                _uiState.update {
                    it.copy(
                        isModelDownloading = false,
                        downloadProgress = "",
                        downloadProgressValue = 0f,
                        downloadLanguage = ""
                    )
                }

                val translator = getOrCreateTranslator(source, target)
                refreshDownloadedModels()

                kotlinx.coroutines.suspendCancellableCoroutine<String> { continuation ->
                    translator.translate(state.sourceText)
                        .addOnSuccessListener { result ->
                            if (continuation.isActive) continuation.resume(result, null)
                        }
                        .addOnFailureListener { e ->
                            if (continuation.isActive) {
                                continuation.resumeWith(Result.failure(e))
                            }
                        }
                }.let { result ->
                    _uiState.update {
                        it.copy(translatedText = result, isTranslating = false)
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isTranslating = false,
                        isModelDownloading = false,
                        downloadProgressValue = 0f,
                        error = e.localizedMessage ?: "Translation failed"
                    )
                }
            }
        }
    }

    private fun getOrCreateTranslator(source: String, target: String): Translator {
        val existing = translator
        if (existing != null) return existing

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(target)
            .build()

        return Translation.getClient(options).also { translator = it }
    }

    private fun closeTranslator() {
        translator?.close()
        translator = null
    }

    override fun onCleared() {
        super.onCleared()
        translationJob?.cancel()
        closeTranslator()
    }
}
