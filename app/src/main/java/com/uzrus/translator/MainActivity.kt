package com.uzrus.translator

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.widget.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var source: EditText
    private lateinit var result: TextView
    private lateinit var status: TextView
    private lateinit var micButton: Button
    private var speech: SpeechRecognizer? = null
    private var listening = false
    private var restarting = false
    private val prefs by lazy { getSharedPreferences("uzrus", MODE_PRIVATE) }
    private val history = mutableListOf<String>()
    private val pickImage = 2101
    private var historyView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(15, 23, 42)
        window.navigationBarColor = Color.rgb(15, 23, 42)
        restoreHistory()
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 22, 20, 20)
            setBackgroundColor(Color.rgb(15, 23, 42))
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(label("UZ  ↔  RU", 28, true))
        content.addView(label("Узбекский → Русский", 15, false))
        status = label("Готов к работе", 13, false)
        status.setTextColor(Color.rgb(155, 174, 205))
        content.addView(status)
        micButton = button("🎙  Начать разговор")
        content.addView(micButton)
        micButton.setOnClickListener { if (listening) stopListening() else startListening() }
        content.addView(label("Узбекская речь / текст", 16, true))
        source = EditText(this).apply {
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            hint = "Говорите или введите текст на узбекском…"
            minLines = 4; gravity = Gravity.TOP
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.rgb(30, 41, 59))
        }
        content.addView(source, LinearLayout.LayoutParams(-1, -2))
        content.addView(button("Перевести на русский").apply { setOnClickListener { translate() } })
        content.addView(button("📷  Распознать текст на фото").apply {
            setOnClickListener { val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }; startActivityForResult(i, pickImage) }
        })
        content.addView(label("Русский перевод", 16, true))
        result = label("Перевод появится здесь.", 18, false)
        result.setPadding(14, 16, 14, 16)
        result.setBackgroundColor(Color.rgb(30, 41, 59))
        content.addView(result)
        content.addView(label("Последние переводы", 16, true))
        content.addView(button("Очистить историю").apply {
            setOnClickListener { history.clear(); prefs.edit().remove("history").apply(); refreshHistory() }
        })
        historyView = label(history.joinToString("\n\n").ifBlank { "История пока пуста." }, 13, false)
        content.addView(historyView)
        setContentView(root)
    }

    private fun label(text: String, size: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text; textSize = size.toFloat()
            setTextColor(Color.WHITE)
            if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 10, 0, 10)
        }

    private fun button(text: String): Button = Button(this).apply {
        this.text = text; isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(59, 91, 170)))
        val p = LinearLayout.LayoutParams(-1, -2); p.topMargin = 10
        layoutParams = p
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { status.text = "Распознавание речи недоступно на этом устройстве."; return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7); return
        }
        listening = true; restarting = false
        micButton.text = "■  Остановить прослушивание"
        startRecognizer()
    }

    private fun startRecognizer() {
        if (!listening) return
        speech?.destroy()
        speech = SpeechRecognizer.createSpeechRecognizer(this)
        speech?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status.text = "Слушаю узбекскую речь…" }
            override fun onBeginningOfSpeech() { status.text = "Речь обнаружена" }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { status.text = "Обрабатываю фразу…" }
            override fun onError(error: Int) { scheduleRestart() }
            override fun onResults(bundle: Bundle?) {
                val words = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (words.isNotBlank()) {
                    val old = source.text.toString().trim()
                    source.setText((old + " " + words).trim())
                    translate()
                }
                scheduleRestart()
            }
            override fun onPartialResults(bundle: Bundle?) {
                val partial = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!partial.isNullOrBlank()) status.text = "Слышу: $partial"
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try { speech?.startListening(intent) } catch (_: Exception) { scheduleRestart() }
    }

    private fun scheduleRestart() {
        if (!listening || restarting) return
        restarting = true
        micButton.postDelayed({ restarting = false; if (listening) startRecognizer() }, 650)
    }

    private fun stopListening() {
        listening = false; restarting = false
        speech?.stopListening(); speech?.destroy(); speech = null
        micButton.text = "🎙  Начать разговор"
        status.text = "Прослушивание остановлено"
    }

    private fun translate() {
        val text = source.text.toString().trim()
        if (text.isEmpty()) { result.text = "Сначала произнесите или введите текст."; return }
        result.text = "Перевожу…"
        worker.execute {
            try {
                val translated = text.chunked(450).map { part ->
                    val q = URLEncoder.encode(part, "UTF-8")
                    val conn = URL("https://api.mymemory.translated.net/get?q=$q&langpair=uz|ru").openConnection() as HttpURLConnection
                    conn.connectTimeout = 12000; conn.readTimeout = 18000
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    val json = JSONObject(body)
                    if (json.optInt("responseStatus") != 200) throw Exception(json.optString("responseDetails", "Ошибка перевода"))
                    json.getJSONObject("responseData").optString("translatedText")
                }.joinToString(" ")
                runOnUiThread {
                    result.text = translated
                    history.add(0, "$text\n→ $translated")
                    while (history.size > 20) history.removeAt(history.lastIndex)
                    prefs.edit().putString("history", history.joinToString("\n---\n")).apply()
                    refreshHistory()
                }
            } catch (e: Exception) { runOnUiThread { result.text = "Не удалось перевести: " + e.message } }
        }
    }

    private fun restoreHistory() {
        val saved = prefs.getString("history", "").orEmpty()
        if (saved.isNotBlank()) history.addAll(saved.split("\n---\n"))
    }

    private fun refreshHistory() {
        historyView?.text = history.joinToString("\n\n").ifBlank { "История пока пуста." }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pickImage && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            status.text = "Распознаю текст на фото…"
            try {
                val image = InputImage.fromFilePath(this, uri)
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image)
                    .addOnSuccessListener { visionText ->
                        source.setText(visionText.text)
                        status.text = if (visionText.text.isBlank()) "Текст на изображении не найден." else "Текст распознан. Нажмите «Перевести»."
                    }
                    .addOnFailureListener { status.text = "Ошибка OCR: " + it.message }
            } catch (e: Exception) { status.text = "Не удалось открыть изображение: " + e.message }
        }
    }

    override fun onDestroy() {
        listening = false
        speech?.destroy()
        worker.shutdown()
        super.onDestroy()
    }
}
