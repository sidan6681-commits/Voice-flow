package com.voiceflow.app

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object GeminiClient {
    const val PREFS_NAME = "voiceflow_prefs"
    const val KEY_API = "api_key"
    const val KEY_MODEL = "model_name"
    const val KEY_PROMPT = "custom_prompt"
    const val KEY_BUBBLE_VISIBLE = "bubble_visible"

    const val DEFAULT_MODEL = "gemini-2.5-flash"

    const val DEFAULT_PROMPT =
        "You are a fast voice-to-text transcription and cleanup engine. " +
        "Listen to the audio and output ONLY the final cleaned text with no quotes, labels, or explanations.\n" +
        "Rules:\n" +
        "1. Remove filler words (um, uh, like, you know, basically) and false starts.\n" +
        "2. If the speaker corrects themselves mid-sentence, output only the corrected version.\n" +
        "3. Fix grammar, capitalization, and punctuation while keeping the speaker's natural tone.\n" +
        "4. If the audio is silent or unintelligible, return an empty string."

    fun transcribeAndClean(
        apiKey: String,
        model: String,
        systemPrompt: String,
        audioFile: File
    ): Result<String> {
        return try {
            if (!audioFile.exists() || audioFile.length() == 0L) {
                return Result.failure(Exception("Audio recording was empty."))
            }

            val base64Audio = Base64.encodeToString(audioFile.readBytes(), Base64.NO_WRAP)
            val cleanModel = model.trim().ifEmpty { DEFAULT_MODEL }
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=${apiKey.trim()}"

            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "audio/mp4")
                            put("data", base64Audio)
                        }))
                        put(JSONObject().put("text", "Transcribe and clean up this voice recording."))
                    })
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.1)
                })
            }

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()

            if (code !in 200..299) {
                val errMsg = try {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                } ?: "HTTP $code"
                return Result.failure(Exception("Gemini API error: $errMsg"))
            }

            val json = JSONObject(body)
            val text = json.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text", "")
                ?.trim()
                .orEmpty()

            Result.success(text)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
