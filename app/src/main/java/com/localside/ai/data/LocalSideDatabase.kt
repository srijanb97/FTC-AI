package com.localside.ai.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ChatSessionEntity(
    val id: Long,
    val title: String,
    val modelId: String?,
    val createdAt: Long,
    val updatedAt: Long
)

data class ChatMessageEntity(
    val id: Long,
    val sessionId: Long,
    val isUser: Boolean,
    val content: String,
    val modelName: String?,
    val backendLabel: String?,
    val tokensPerSec: Double,
    val ttftMs: Long,
    val createdAt: Long,
    val imagePath: String? = null,
    val sourcesJson: String? = null
)

data class UserMemoryEntity(
    val id: Long,
    val content: String,
    val createdAt: Long
)

data class CompareRunEntity(
    val id: Long,
    val prompt: String,
    val modelAName: String,
    val modelBName: String,
    val outputA: String,
    val outputB: String,
    val backendA: String,
    val backendB: String,
    val tpsA: Double,
    val tpsB: Double,
    val ttftA: Long,
    val ttftB: Long,
    val winner: String?,
    val createdAt: Long
)

class LocalSideDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE chat_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                model_id TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE chat_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                is_user INTEGER NOT NULL,
                content TEXT NOT NULL,
                model_name TEXT,
                backend_label TEXT,
                tokens_per_sec REAL NOT NULL DEFAULT 0,
                ttft_ms INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                image_path TEXT,
                sources_json TEXT,
                FOREIGN KEY(session_id) REFERENCES chat_sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_chat_messages_session ON chat_messages(session_id, created_at)")

        db.execSQL(
            """
            CREATE TABLE compare_runs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                prompt TEXT NOT NULL,
                model_a_name TEXT NOT NULL,
                model_b_name TEXT NOT NULL,
                output_a TEXT NOT NULL,
                output_b TEXT NOT NULL,
                backend_a TEXT NOT NULL,
                backend_b TEXT NOT NULL,
                tps_a REAL NOT NULL DEFAULT 0,
                tps_b REAL NOT NULL DEFAULT 0,
                ttft_a INTEGER NOT NULL DEFAULT 0,
                ttft_b INTEGER NOT NULL DEFAULT 0,
                winner TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE custom_models (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                file_name TEXT NOT NULL,
                download_url TEXT NOT NULL,
                expected_bytes INTEGER NOT NULL,
                is_tensor_npu INTEGER NOT NULL DEFAULT 0,
                description TEXT NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE user_memories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                content TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE chat_messages ADD COLUMN image_path TEXT")
            db.execSQL("ALTER TABLE chat_messages ADD COLUMN sources_json TEXT")
        }
        if (oldVersion < 3) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS user_memories (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    content TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
    }

    fun createSession(title: String, modelId: String?): ChatSessionEntity {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("title", title)
            put("model_id", modelId)
            put("created_at", now)
            put("updated_at", now)
        }
        val id = writableDatabase.insert("chat_sessions", null, values)
        return ChatSessionEntity(id, title, modelId, now, now)
    }

    fun updateSessionTitle(sessionId: Long, title: String) {
        val values = ContentValues().apply {
            put("title", title)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("chat_sessions", values, "id = ?", arrayOf(sessionId.toString()))
    }

    fun deleteSession(sessionId: Long) {
        writableDatabase.delete("chat_messages", "session_id = ?", arrayOf(sessionId.toString()))
        writableDatabase.delete("chat_sessions", "id = ?", arrayOf(sessionId.toString()))
    }

    fun listSessions(): List<ChatSessionEntity> {
        val out = mutableListOf<ChatSessionEntity>()
        readableDatabase.rawQuery(
            "SELECT id, title, model_id, created_at, updated_at FROM chat_sessions ORDER BY updated_at DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += ChatSessionEntity(
                    id = cursor.getLong(0),
                    title = cursor.getString(1),
                    modelId = cursor.getString(2),
                    createdAt = cursor.getLong(3),
                    updatedAt = cursor.getLong(4)
                )
            }
        }
        return out
    }

    fun insertMessage(
        sessionId: Long,
        isUser: Boolean,
        content: String,
        modelName: String? = null,
        backendLabel: String? = null,
        tokensPerSec: Double = 0.0,
        ttftMs: Long = 0L,
        imagePath: String? = null,
        sourcesJson: String? = null
    ): ChatMessageEntity {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("is_user", if (isUser) 1 else 0)
            put("content", content)
            put("model_name", modelName)
            put("backend_label", backendLabel)
            put("tokens_per_sec", tokensPerSec)
            put("ttft_ms", ttftMs)
            put("created_at", now)
            put("image_path", imagePath)
            put("sources_json", sourcesJson)
        }
        val id = writableDatabase.insert("chat_messages", null, values)
        val touch = ContentValues().apply { put("updated_at", now) }
        writableDatabase.update("chat_sessions", touch, "id = ?", arrayOf(sessionId.toString()))
        return ChatMessageEntity(
            id, sessionId, isUser, content, modelName, backendLabel,
            tokensPerSec, ttftMs, now, imagePath, sourcesJson
        )
    }

    fun listMessages(sessionId: Long): List<ChatMessageEntity> {
        val out = mutableListOf<ChatMessageEntity>()
        readableDatabase.rawQuery(
            """
            SELECT id, session_id, is_user, content, model_name, backend_label,
                   tokens_per_sec, ttft_ms, created_at, image_path, sources_json
            FROM chat_messages WHERE session_id = ? ORDER BY id ASC
            """.trimIndent(),
            arrayOf(sessionId.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += ChatMessageEntity(
                    id = cursor.getLong(0),
                    sessionId = cursor.getLong(1),
                    isUser = cursor.getInt(2) == 1,
                    content = cursor.getString(3),
                    modelName = cursor.getString(4),
                    backendLabel = cursor.getString(5),
                    tokensPerSec = cursor.getDouble(6),
                    ttftMs = cursor.getLong(7),
                    createdAt = cursor.getLong(8),
                    imagePath = cursor.getString(9),
                    sourcesJson = cursor.getString(10)
                )
            }
        }
        return out
    }

    fun insertCompareRun(run: CompareRunEntity): Long {
        val values = ContentValues().apply {
            put("prompt", run.prompt)
            put("model_a_name", run.modelAName)
            put("model_b_name", run.modelBName)
            put("output_a", run.outputA)
            put("output_b", run.outputB)
            put("backend_a", run.backendA)
            put("backend_b", run.backendB)
            put("tps_a", run.tpsA)
            put("tps_b", run.tpsB)
            put("ttft_a", run.ttftA)
            put("ttft_b", run.ttftB)
            put("winner", run.winner)
            put("created_at", run.createdAt)
        }
        return writableDatabase.insert("compare_runs", null, values)
    }

    fun updateCompareWinner(runId: Long, winner: String) {
        val values = ContentValues().apply { put("winner", winner) }
        writableDatabase.update("compare_runs", values, "id = ?", arrayOf(runId.toString()))
    }

    fun listCompareRuns(limit: Int = 20): List<CompareRunEntity> {
        val out = mutableListOf<CompareRunEntity>()
        readableDatabase.rawQuery(
            """
            SELECT id, prompt, model_a_name, model_b_name, output_a, output_b,
                   backend_a, backend_b, tps_a, tps_b, ttft_a, ttft_b, winner, created_at
            FROM compare_runs ORDER BY created_at DESC LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += CompareRunEntity(
                    id = cursor.getLong(0),
                    prompt = cursor.getString(1),
                    modelAName = cursor.getString(2),
                    modelBName = cursor.getString(3),
                    outputA = cursor.getString(4),
                    outputB = cursor.getString(5),
                    backendA = cursor.getString(6),
                    backendB = cursor.getString(7),
                    tpsA = cursor.getDouble(8),
                    tpsB = cursor.getDouble(9),
                    ttftA = cursor.getLong(10),
                    ttftB = cursor.getLong(11),
                    winner = cursor.getString(12),
                    createdAt = cursor.getLong(13)
                )
            }
        }
        return out
    }

    fun saveCustomModel(spec: CatalogModelSpec) {
        val values = ContentValues().apply {
            put("id", spec.id)
            put("name", spec.name)
            put("file_name", spec.fileName)
            put("download_url", spec.downloadUrl)
            put("expected_bytes", spec.expectedSizeBytes)
            put("is_tensor_npu", if (spec.isTensorNpuVariant) 1 else 0)
            put("description", spec.description)
        }
        writableDatabase.insertWithOnConflict("custom_models", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteCustomModel(modelId: String) {
        writableDatabase.delete("custom_models", "id = ?", arrayOf(modelId))
    }

    fun listCustomModels(): List<CatalogModelSpec> {
        val out = mutableListOf<CatalogModelSpec>()
        readableDatabase.rawQuery(
            "SELECT id, name, file_name, download_url, expected_bytes, is_tensor_npu, description FROM custom_models",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val fileName = cursor.getString(2)
                val supportsVision = ModelCatalog.inferVisionSupport(fileName)
                val supportsAudio = ModelCatalog.inferAudioSupport(fileName)
                out += CatalogModelSpec(
                    id = cursor.getString(0),
                    name = cursor.getString(1),
                    family = ModelFamily.CUSTOM,
                    category = ModelCategory.GENERAL,
                    parameterLabel = "Imported",
                    quantizationLabel = ".litertlm",
                    description = cursor.getString(6),
                    fileName = fileName,
                    downloadUrl = cursor.getString(3),
                    expectedSizeBytes = cursor.getLong(4),
                    minRecommendedRamGb = 6,
                    contextTokens = 4096,
                    isTensorNpuVariant = cursor.getInt(5) == 1,
                    supportsVision = supportsVision,
                    supportsAudio = supportsAudio,
                    badgeText = when {
                        supportsVision && supportsAudio -> "Custom · Vision · Audio"
                        supportsVision -> "Custom · Vision"
                        else -> "Local / Custom"
                    },
                    isCustom = true
                )
            }
        }
        return out
    }

    fun listMemories(): List<UserMemoryEntity> {
        val out = mutableListOf<UserMemoryEntity>()
        readableDatabase.rawQuery(
            "SELECT id, content, created_at FROM user_memories ORDER BY created_at DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += UserMemoryEntity(
                    id = cursor.getLong(0),
                    content = cursor.getString(1),
                    createdAt = cursor.getLong(2)
                )
            }
        }
        return out
    }

    fun addMemory(content: String): UserMemoryEntity? {
        val cleaned = content.trim().replace(Regex("\\s+"), " ").take(200)
        if (cleaned.isBlank()) return null
        val existing = listMemories().firstOrNull { it.content.equals(cleaned, ignoreCase = true) }
        if (existing != null) return existing

        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("content", cleaned)
            put("created_at", now)
        }
        val id = writableDatabase.insert("user_memories", null, values)
        return UserMemoryEntity(id = id, content = cleaned, createdAt = now)
    }

    fun deleteMemory(id: Long) {
        writableDatabase.delete("user_memories", "id = ?", arrayOf(id.toString()))
    }

    fun clearMemories() {
        writableDatabase.delete("user_memories", null, null)
    }

    companion object {
        private const val DB_NAME = "localside.db"
        private const val DB_VERSION = 3
    }
}
