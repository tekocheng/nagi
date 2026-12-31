package com.dev.nagi.data.hyperos

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.content.pm.PackageInfoCompat
import com.dev.nagi.data.hyperos.JoyoseBoosterSummary
import com.dev.nagi.data.hyperos.JoyoseConfigRow
import com.dev.nagi.data.hyperos.JoyoseCustomPatch
import com.dev.nagi.data.hyperos.JoyoseDetectedMode
import com.dev.nagi.data.hyperos.JoyoseEngineAdvice
import com.dev.nagi.data.hyperos.JoyosePreset
import com.dev.nagi.data.hyperos.JoyoseStatusSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.dev.nagi.data.json.NagiJson
import com.dev.nagi.data.shell.ShellRunner
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Live In-Place HyperOS / Joyose (`com.xiaomi.joyose`) Cloud Config Optimizer.
 *
 * - Never overwrites `teg_config.db` with stale hardcoded JSON templates: always reads and
 *   surgically patches the device's live cloud-synced `cloud_config` table in place, preserving
 *   all newly synced game lists (`gameIdentify_whitelist`, `migt`, `migl_settings`, HyperOS 3 fields).
 * - Uses Android's built-in `SQLiteDatabase` over an atomic root copy-edit-verify-restore flow
 *   so it works on every HyperOS ROM regardless of whether `/system/bin/sqlite3` exists.
 * - Creates a permanent one-time stock backup (`teg_config.db.nagi.bak`) before the first write.
 */
object JoyoseOptimizerEngine {
    const val JOYOSE_PKG = "com.xiaomi.joyose"
    const val BOOSTER_CONFIG_NAME = "booster_config"
    const val VERSION_OVERRIDE = 2099123199L
    const val CLOUD_SERVER_RECEIVER = "com.xiaomi.joyose/com.xiaomi.joyose.cloud.CloudServerReceiver"
    const val JOB_SCHEDULE_SERVICE = "com.xiaomi.joyose/com.xiaomi.joyose.JoyoseJobScheduleService"
    internal const val BACKUP_DIR = "/data/adb/nagi/joyose"

    const val SMOOTH_DYNAMIC_FPS = "10:120,44:90,47:60"
    const val SMOOTH_DYNAMIC_FPS_M = "10:120,43:90,46.5:60"
    const val UNLOCK_DYNAMIC_FPS = "10:120"

    private const val PRIMARY_DB_PATH = "/data/user/0/$JOYOSE_PKG/databases/teg_config.db"
    private const val FALLBACK_DB_PATH = "/data/data/$JOYOSE_PKG/databases/teg_config.db"
    private const val MIRROR_DB_PATH = "/data_mirror/data_ce/null/0/$JOYOSE_PKG/databases/teg_config.db"
    private const val SMARTP_PRIMARY_DB_PATH = "/data/user/0/$JOYOSE_PKG/databases/SmartP.db"
    private const val SMARTP_FALLBACK_DB_PATH = "/data/data/$JOYOSE_PKG/databases/SmartP.db"
    private const val SMARTP_MIRROR_DB_PATH = "/data_mirror/data_ce/null/0/$JOYOSE_PKG/databases/SmartP.db"
    private const val CLOUD_ALL_DATA_DB_PATH = "/data/user_de/0/com.android.htmlviewer/databases/cloud_all_data.db"
    private const val CLOUD_ALL_DATA_MIRROR_DB_PATH = "/data_mirror/data_de/null/0/com.android.htmlviewer/databases/cloud_all_data.db"

    internal data class ParsedCloudConfigEntry(
        val id: Long = 0L,
        val configName: String,
        val groupName: String,
        val enabled: Boolean,
        val version: Long,
        val withModel: Boolean = false,
        val model: String = "",
        val paramsJson: String,
        val fromSmartPOverride: Boolean = false,
    )

    private val ioMutex = Mutex()
    @Volatile
    private var cachedAppContext: Context? = null

    private val SAFE_CONFIG_NAME_RE = Regex("""^[A-Za-z0-9_.-]{1,96}$""")
    private val DYNAMIC_FPS_SPEC_RE = Regex("""^\d+(?:\.\d+)?:\d+(?:,\d+(?:\.\d+)?:\d+)*$""")

    private val compactJson = NagiJson.Lenient

    private val prettyJson = NagiJson.Pretty

    // Pure, Unit-Testable JSON Inspection, Patching, Validation & Advice

    fun isValidConfigName(name: String): Boolean = SAFE_CONFIG_NAME_RE.matches(name.trim())

    internal fun hasCloudConfigTable(tableNames: Collection<String>): Boolean =
        tableNames.any { it.equals("cloud_config", ignoreCase = true) }

    internal fun parseHyperOsCloudAllDataWrapper(
        moduleName: String,
        rawProductData: String,
        rowId: Long = 0L,
    ): ParsedCloudConfigEntry? {
        val trimmed = rawProductData.trim()
        if (trimmed.isEmpty()) return null
        val root = runCatching { compactJson.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject ?: return null
        val cfgName = (root["config_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            .ifBlank { moduleName.trim() }
        if (cfgName.isEmpty() || !isValidConfigName(cfgName)) return null
        val groupName = (root["group_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            .ifBlank { cfgName }
        val enabled = (root["enable"] as? JsonPrimitive)?.let { p ->
            p.booleanOrNull ?: p.longOrNull?.let { it != 0L }
        } ?: true
        val version = (root["version"] as? JsonPrimitive)?.let { p ->
            p.longOrNull ?: p.contentOrNull?.trim()?.toLongOrNull()
        } ?: 0L
        val withModel = (root["with_model"] as? JsonPrimitive)?.let { p ->
            p.booleanOrNull ?: p.longOrNull?.let { it != 0L }
        } ?: false
        val model = (root["model"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val paramsEl = root["params"] ?: return null
        val paramsJson = if (paramsEl is JsonPrimitive && paramsEl.isString) {
            paramsEl.contentOrNull.orEmpty()
        } else {
            compactJson.encodeToString(JsonElement.serializer(), paramsEl)
        }
        return ParsedCloudConfigEntry(
            id = rowId,
            configName = cfgName,
            groupName = groupName,
            enabled = enabled,
            version = version,
            withModel = withModel,
            model = model,
            paramsJson = paramsJson,
            fromSmartPOverride = false,
        )
    }

    internal fun mergeHyperOsCloudEntries(
        smartPEntries: List<ParsedCloudConfigEntry>,
        cloudAllEntries: List<ParsedCloudConfigEntry>,
    ): List<ParsedCloudConfigEntry> {
        val merged = linkedMapOf<String, ParsedCloudConfigEntry>()
        for (entry in cloudAllEntries) {
            val prev = merged[entry.configName]
            if (prev == null || entry.version > prev.version) {
                merged[entry.configName] = entry
            }
        }
        for (entry in smartPEntries) {
            val prev = merged[entry.configName]
            if (prev == null || entry.version >= prev.version) {
                merged[entry.configName] = entry.copy(fromSmartPOverride = true)
            }
        }
        return merged.values.sortedBy { it.configName }
    }

    private fun readCloudConfigColumns(db: SQLiteDatabase): Set<String> {
        val cols = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(cloud_config)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) cols += c.getString(nameIdx).orEmpty().lowercase(Locale.US)
            }
        }
        return cols
    }

    private fun readCloudConfigEntries(db: SQLiteDatabase, fromSmartP: Boolean): List<ParsedCloudConfigEntry> {
        val out = mutableListOf<ParsedCloudConfigEntry>()
        val cols = readCloudConfigColumns(db)
        val hasWithModel = "with_model" in cols
        val hasModel = "model" in cols
        val sql = buildString {
            append("SELECT _id, config_name, group_name, enable, version, params")
            if (hasWithModel) append(", with_model")
            if (hasModel) append(", model")
            append(" FROM cloud_config ORDER BY config_name ASC")
        }
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1).orEmpty().trim()
                if (name.isEmpty()) continue
                val group = cursor.getString(2).orEmpty().ifBlank { name }
                val enabled = cursor.getInt(3) != 0
                val version = cursor.getLong(4)
                val params = cursor.getString(5).orEmpty()
                var nextIdx = 6
                val withModel = if (hasWithModel) cursor.getInt(nextIdx++) != 0 else false
                val model = if (hasModel) cursor.getString(nextIdx).orEmpty() else ""
                out += ParsedCloudConfigEntry(
                    id = id,
                    configName = name,
                    groupName = group,
                    enabled = enabled,
                    version = version,
                    withModel = withModel,
                    model = model,
                    paramsJson = params,
                    fromSmartPOverride = fromSmartP,
                )
            }
        }
        return out
    }

    internal fun isEffectivelyEmptyBoosterParams(rawParams: String?): Boolean {
        val trimmed = rawParams?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "{}") return true
        val root = runCatching { compactJson.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject ?: return true
        if (root.isEmpty()) return true
        val gb = root["game_booster"]
        return gb !is JsonObject || gb.isEmpty()
    }

    private fun readCloudAllDataEntriesFromFile(stagedCloudDb: File): List<ParsedCloudConfigEntry> {
        if (!stagedCloudDb.isFile || stagedCloudDb.length() <= 0L) return emptyList()
        return runCatching {
            SQLiteDatabase.openDatabase(
                stagedCloudDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { db ->
                val tables = readSqliteTableNames(db)
                if (!tables.any { it.equals("cloud_all_data", ignoreCase = true) }) {
                    return@use emptyList()
                }
                val bestByName = linkedMapOf<String, ParsedCloudConfigEntry>()
                db.rawQuery(
                    "SELECT _id, moduleName, productData FROM cloud_all_data WHERE packageName = ? AND (isRollback IS NULL OR isRollback != '1')",
                    arrayOf(JOYOSE_PKG),
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val mod = c.getString(1).orEmpty()
                        val data = c.getString(2).orEmpty()
                        val parsed = parseHyperOsCloudAllDataWrapper(mod, data, rowId = id) ?: continue
                        val prev = bestByName[parsed.configName]
                        if (prev == null || parsed.version > prev.version) {
                            bestByName[parsed.configName] = parsed
                        }
                    }
                }
                bestByName.values.toList()
            }
        }.getOrDefault(emptyList())
    }

    private fun entriesToRowsAndBooster(entries: List<ParsedCloudConfigEntry>): Pair<List<JoyoseConfigRow>, JoyoseBoosterSummary> {
        val rows = mutableListOf<JoyoseConfigRow>()
        var booster = JoyoseBoosterSummary()
        for (entry in entries) {
            rows += JoyoseConfigRow(
                id = entry.id,
                configName = entry.configName,
                groupName = entry.groupName,
                enabled = entry.enabled,
                version = entry.version,
                paramsSizeBytes = entry.paramsJson.toByteArray(Charsets.UTF_8).size,
                hasDynamicFps = entry.paramsJson.contains("dynamic_fps", ignoreCase = true),
            )
            if (entry.configName == BOOSTER_CONFIG_NAME) {
                booster = inspectBoosterParamsJson(entry.paramsJson, entry.enabled, entry.version)
            }
        }
        return rows to booster
    }

    private fun readSqliteTableNames(db: SQLiteDatabase): Set<String> {
        val names = linkedSetOf<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            while (c.moveToNext()) {
                c.getString(0)?.trim()?.takeIf { it.isNotEmpty() }?.let { names += it }
            }
        }
        return names
    }

    fun isValidDynamicFpsSpec(raw: String): Boolean {
        val clean = raw.trim()
        if (!DYNAMIC_FPS_SPEC_RE.matches(clean)) return false
        for (pair in clean.split(',')) {
            val parts = pair.split(':')
            if (parts.size != 2) return false
            val temp = parts[0].toFloatOrNull() ?: return false
            val fps = parts[1].toIntOrNull() ?: return false
            if (temp < 0f || temp > 90f || fps < 24 || fps > 240) return false
        }
        return true
    }

    /**
     * Extracts the lowest temperature threshold (in C) at which a dynamic_fps curve caps FPS below 120.
     * E.g. `"10:120,38:90,42.5:60"` -> `38.0f`, `"10:120"` -> `null` (no cap).
     */
    fun parseLowestThrottleThresholdC(spec: String): Float? {
        val clean = spec.trim()
        if (!DYNAMIC_FPS_SPEC_RE.matches(clean)) return null
        var lowest: Float? = null
        for (pair in clean.split(',')) {
            val parts = pair.split(':')
            val temp = parts.getOrNull(0)?.toFloatOrNull() ?: continue
            val fps = parts.getOrNull(1)?.toIntOrNull() ?: continue
            if (fps < 120) {
                if (lowest == null || temp < lowest) lowest = temp
            }
        }
        return lowest
    }

    fun inspectBoosterParamsJson(
        rawParams: String,
        rowEnabled: Boolean,
        version: Long,
    ): JoyoseBoosterSummary {
        val trimmed = rawParams.trim()
        if (trimmed.isEmpty()) {
            return JoyoseBoosterSummary(rowPresent = true, rowEnabled = rowEnabled, version = version)
        }
        val root = runCatching { compactJson.parseToJsonElement(trimmed) }.getOrNull()
            ?: return JoyoseBoosterSummary(rowPresent = true, rowEnabled = rowEnabled, version = version)

        var boosterEnable: Boolean? = null
        var cpusetEnable: Boolean? = null
        var tunerEnable: Boolean? = null
        var scaleAppEnable: Boolean? = null
        var dynamicFps = ""
        var dynamicFpsM = ""
        val dynamicFpsCurves = linkedMapOf<String, String>()
        var trackedGames = 0

        fun walk(el: JsonElement) {
            when (el) {
                is JsonObject -> {
                    for ((key, value) in el) {
                        when {
                            key == "booster_enable" && boosterEnable == null && value is JsonPrimitive ->
                                boosterEnable = value.booleanOrNull
                            key == "cpuset_enable" && cpusetEnable == null && value is JsonPrimitive ->
                                cpusetEnable = value.booleanOrNull
                            key == "tuner_enable" && tunerEnable == null && value is JsonPrimitive ->
                                tunerEnable = value.booleanOrNull
                            key == "scale_app_enable" && scaleAppEnable == null && value is JsonPrimitive ->
                                scaleAppEnable = value.booleanOrNull
                            key == "gameIdentify_whitelist" && value is JsonArray ->
                                trackedGames = maxOf(trackedGames, value.size)
                            key == "migt" && value is JsonArray ->
                                trackedGames = maxOf(trackedGames, value.size)
                            key.contains("dynamic_fps", ignoreCase = true) && value is JsonPrimitive -> {
                                val str = value.contentOrNull?.trim().orEmpty()
                                if (DYNAMIC_FPS_SPEC_RE.matches(str)) {
                                    dynamicFpsCurves[key] = str
                                    if (key == "dynamic_fps" && dynamicFps.isEmpty()) dynamicFps = str
                                    if (key == "dynamic_fps_M" && dynamicFpsM.isEmpty()) dynamicFpsM = str
                                }
                            }
                            else -> walk(value)
                        }
                    }
                }
                is JsonArray -> el.forEach { walk(it) }
                else -> Unit
            }
        }
        walk(root)

        if (dynamicFps.isEmpty()) {
            dynamicFps = dynamicFpsCurves.entries.firstOrNull { !it.key.endsWith("_M") }?.value.orEmpty()
        }
        if (dynamicFpsM.isEmpty()) {
            dynamicFpsM = dynamicFpsCurves.entries.firstOrNull { it.key.endsWith("_M") }?.value.orEmpty()
        }

        return JoyoseBoosterSummary(
            rowPresent = true,
            rowEnabled = rowEnabled,
            version = version,
            boosterEnable = boosterEnable,
            cpusetEnable = cpusetEnable,
            tunerEnable = tunerEnable,
            scaleAppEnable = scaleAppEnable,
            dynamicFps = dynamicFps,
            dynamicFpsM = dynamicFpsM,
            detectedDynamicFpsKeys = dynamicFpsCurves,
            trackedGamesCount = trackedGames,
        )
    }

    fun presetToPatch(
        preset: JoyosePreset,
        asoulActive: Boolean = false,
    ): JoyoseCustomPatch = when (preset) {
        JoyosePreset.SMOOTH_DAILY -> JoyoseCustomPatch(
            rowEnabled = true,
            boosterEnable = true,
            cpusetEnable = if (asoulActive) false else null,
            tunerEnable = if (asoulActive) false else null,
            scaleAppEnable = false,
            dynamicFps = SMOOTH_DYNAMIC_FPS,
            dynamicFpsM = SMOOTH_DYNAMIC_FPS_M,
            patchAllDynamicFpsCurves = true,
            bumpVersion = true,
        )
        JoyosePreset.GAMING_UNLOCK -> JoyoseCustomPatch(
            rowEnabled = true,
            boosterEnable = true,
            cpusetEnable = if (asoulActive) false else null,
            tunerEnable = if (asoulActive) false else null,
            scaleAppEnable = false,
            dynamicFps = UNLOCK_DYNAMIC_FPS,
            dynamicFpsM = UNLOCK_DYNAMIC_FPS,
            patchAllDynamicFpsCurves = true,
            bumpVersion = true,
        )
        JoyosePreset.DISABLE_BOOSTER -> JoyoseCustomPatch(
            rowEnabled = false,
            boosterEnable = false,
            cpusetEnable = false,
            tunerEnable = false,
            scaleAppEnable = false,
            dynamicFps = null,
            dynamicFpsM = null,
            patchAllDynamicFpsCurves = false,
            bumpVersion = true,
        )
        JoyosePreset.WIPE_BOOSTER_ROW -> JoyoseCustomPatch(
            rowEnabled = false,
            bumpVersion = false,
        )
    }

    /**
     * Non-destructively patches ONLY the targeted limiter keys inside the device's live `params` JSON.
     * Every other field (new HyperOS 3 keys, game lists, migt tables, scene_config, ovrride_config)
     * is preserved byte-for-byte in structure and content.
     */
    fun patchBoosterParamsJson(
        rawParams: String,
        patch: JoyoseCustomPatch,
    ): Result<String> {
        val trimmed = rawParams.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("booster_config params JSON is empty."))
        }
        patch.dynamicFps?.let { spec ->
            if (!isValidDynamicFpsSpec(spec)) {
                return Result.failure(IllegalArgumentException("Invalid dynamic_fps curve format: $spec"))
            }
        }
        patch.dynamicFpsM?.let { spec ->
            if (!isValidDynamicFpsSpec(spec)) {
                return Result.failure(IllegalArgumentException("Invalid dynamic_fps_M curve format: $spec"))
            }
        }
        val root = runCatching { compactJson.parseToJsonElement(trimmed) }.getOrElse { exc ->
            return Result.failure(IllegalArgumentException("Failed to parse live Joyose JSON: ${exc.message}"))
        }
        if (root !is JsonObject && root !is JsonArray) {
            return Result.failure(IllegalArgumentException("Unexpected Joyose params root type (expected JSON object or array)."))
        }

        fun transform(el: JsonElement, parentKey: String): JsonElement = when (el) {
            is JsonObject -> {
                val updated = LinkedHashMap<String, JsonElement>(el.size)
                for ((key, value) in el) {
                    val nextVal: JsonElement = when {
                        key == "version" && parentKey == "header" && patch.bumpVersion && value is JsonPrimitive ->
                            if (value.isString) JsonPrimitive(VERSION_OVERRIDE.toString()) else JsonPrimitive(VERSION_OVERRIDE)
                        key == "booster_enable" && patch.boosterEnable != null && value is JsonPrimitive ->
                            JsonPrimitive(patch.boosterEnable)
                        key == "cpuset_enable" && patch.cpusetEnable != null && value is JsonPrimitive ->
                            JsonPrimitive(patch.cpusetEnable)
                        key == "tuner_enable" && patch.tunerEnable != null && value is JsonPrimitive ->
                            JsonPrimitive(patch.tunerEnable)
                        key == "scale_app_enable" && patch.scaleAppEnable != null && value is JsonPrimitive ->
                            JsonPrimitive(patch.scaleAppEnable)
                        key == "dynamic_fps" && patch.dynamicFps != null && value is JsonPrimitive ->
                            JsonPrimitive(patch.dynamicFps.trim())
                        key == "dynamic_fps_M" && patch.dynamicFpsM != null && value is JsonPrimitive ->
                            JsonPrimitive(patch.dynamicFpsM.trim())
                        patch.patchAllDynamicFpsCurves &&
                            key.contains("dynamic_fps", ignoreCase = true) &&
                            value is JsonPrimitive &&
                            DYNAMIC_FPS_SPEC_RE.matches(value.contentOrNull?.trim().orEmpty()) -> {
                            val replacement = if (key.endsWith("_M", ignoreCase = true)) {
                                patch.dynamicFpsM ?: patch.dynamicFps
                            } else {
                                patch.dynamicFps ?: patch.dynamicFpsM
                            }
                            if (replacement != null) JsonPrimitive(replacement.trim()) else value
                        }
                        else -> transform(value, key)
                    }
                    updated[key] = nextVal
                }
                JsonObject(updated)
            }
            is JsonArray -> JsonArray(el.map { transform(it, parentKey) })
            else -> el
        }

        val patchedRoot = transform(root, "")
        return Result.success(compactJson.encodeToString(JsonElement.serializer(), patchedRoot))
    }

    internal fun resetHeaderVersionOverrideInParamsJson(rawParams: String): String? {
        val trimmed = rawParams.trim()
        if (trimmed.isEmpty()) return null
        val root = runCatching { compactJson.parseToJsonElement(trimmed) }.getOrNull() ?: return null
        if (root !is JsonObject && root !is JsonArray) return null
        var changed = false

        fun transform(el: JsonElement, parentKey: String): JsonElement = when (el) {
            is JsonObject -> {
                val updated = LinkedHashMap<String, JsonElement>(el.size)
                for ((key, value) in el) {
                    val nextVal: JsonElement = if (key == "version" && parentKey == "header" && value is JsonPrimitive) {
                        val parsedVer = value.contentOrNull?.trim()?.toLongOrNull()
                        if (parsedVer != null && parsedVer >= VERSION_OVERRIDE) {
                            changed = true
                            if (value.isString) JsonPrimitive("1") else JsonPrimitive(1L)
                        } else {
                            value
                        }
                    } else {
                        transform(value, key)
                    }
                    updated[key] = nextVal
                }
                JsonObject(updated)
            }
            is JsonArray -> JsonArray(el.map { transform(it, parentKey) })
            else -> el
        }

        val patchedRoot = transform(root, "")
        return if (changed) compactJson.encodeToString(JsonElement.serializer(), patchedRoot) else null
    }

    fun classifyJoyoseMode(
        installed: Boolean,
        dbExists: Boolean,
        booster: JoyoseBoosterSummary,
    ): JoyoseDetectedMode {
        if (!installed) return JoyoseDetectedMode.NOT_INSTALLED
        if (!dbExists) return JoyoseDetectedMode.DB_UNINITIALIZED
        if (!booster.rowPresent) return JoyoseDetectedMode.WIPED
        if (!booster.rowEnabled || booster.boosterEnable == false) {
            return JoyoseDetectedMode.BOOSTER_DISABLED
        }
        val allCurves = booster.detectedDynamicFpsKeys.values.ifEmpty {
            listOf(booster.dynamicFps, booster.dynamicFpsM).filter { it.isNotBlank() }
        }
        if (allCurves.isNotEmpty()) {
            val thresholds = allCurves.mapNotNull { parseLowestThrottleThresholdC(it) }
            if (thresholds.isEmpty() && booster.scaleAppEnable == false) {
                return JoyoseDetectedMode.GAMING_UNLOCKED
            }
            val lowest = thresholds.minOrNull()
            if (lowest != null) {
                return when {
                    lowest < 42.0f -> JoyoseDetectedMode.STOCK_THROTTLED
                    lowest in 42.0f..45.5f && booster.scaleAppEnable == false -> JoyoseDetectedMode.SMOOTH_DAILY
                    else -> JoyoseDetectedMode.CUSTOM
                }
            }
        }
        return if (booster.scaleAppEnable == true) {
            JoyoseDetectedMode.STOCK_THROTTLED
        } else {
            JoyoseDetectedMode.CUSTOM
        }
    }

    fun isBoosterActive(status: JoyoseStatusSnapshot): Boolean =
        status.installed &&
            status.dbExists &&
            status.booster.rowPresent &&
            status.booster.rowEnabled &&
            status.booster.boosterEnable != false

    fun buildEngineCompatibilityAdvice(
        status: JoyoseStatusSnapshot,
        fasRunning: Boolean,
        asoulRunning: Boolean,
        smartEngineRunning: Boolean = false,
        externalOverwriteDetected: Boolean = false,
    ): JoyoseEngineAdvice {
        if (!status.installed) {
            return JoyoseEngineAdvice(
                message = "com.xiaomi.joyose is not installed on this ROM (AOSP / non-HyperOS).",
            )
        }
        if (!status.rootProbed && !status.dbExists) {
            if (externalOverwriteDetected) {
                return JoyoseEngineAdvice(
                    recommendedPreset = JoyosePreset.DISABLE_BOOSTER,
                    message = "External frequency overwrite detected while another engine is active. Refresh Joyose and apply 'Disable Booster' for conflict-free control.",
                    isConflictWarning = true,
                )
            }
            return JoyoseEngineAdvice()
        }
        if (!status.dbExists) {
            return JoyoseEngineAdvice(
                message = "Joyose cloud database (SmartP.db / teg_config.db) was not found. Connect to the internet on HyperOS or launch a game briefly so Joyose initializes its cloud config, then tap Refresh.",
            )
        }
        if (status.lastError.isNotBlank() && status.rows.isEmpty()) {
            return JoyoseEngineAdvice()
        }
        val boosterActive = status.booster.rowPresent && status.booster.rowEnabled && status.booster.boosterEnable != false
        val affinityActive = status.booster.rowPresent && status.booster.rowEnabled &&
            (status.booster.cpusetEnable != false || status.booster.tunerEnable != false)

        if (externalOverwriteDetected) {
            return if (boosterActive || affinityActive) {
                JoyoseEngineAdvice(
                    recommendedPreset = JoyosePreset.DISABLE_BOOSTER,
                    message = "Conflict detected: Joyose Booster is overwriting frequency or cpuset limits. Apply 'Disable Booster' for conflict-free control.",
                    isConflictWarning = true,
                )
            } else {
                JoyoseEngineAdvice(
                    recommendedPreset = if (status.booster.rowPresent) JoyosePreset.DISABLE_BOOSTER else null,
                    message = "External frequency overwrite detected. Joyose Booster appears silenced; check HyperOS PowerKeeper or vendor perfd if frame pacing fluctuates.",
                    isConflictWarning = true,
                )
            }
        }
        if (smartEngineRunning && (boosterActive || affinityActive)) {
            return JoyoseEngineAdvice(
                recommendedPreset = JoyosePreset.DISABLE_BOOSTER,
                message = "Conflict detected: Joyose Booster may override external CPU/GPU clocks and core allocation. Apply 'Disable Booster' to prevent overrides.",
                isConflictWarning = true,
            )
        }
        if (fasRunning && asoulRunning && boosterActive) {
            return JoyoseEngineAdvice(
                recommendedPreset = JoyosePreset.DISABLE_BOOSTER,
                message = "Conflict detected: fas-rs + AsoulOpt are running while Joyose Booster is active. Apply 'Disable Booster' so Joyose stops overriding CPU clocks, cpuset affinity, and FPS caps.",
                isConflictWarning = true,
            )
        }
        if (fasRunning && boosterActive) {
            return JoyoseEngineAdvice(
                recommendedPreset = JoyosePreset.DISABLE_BOOSTER,
                message = "Conflict detected: fas-rs is managing frame-aware clocks while Joyose Booster is active. Apply 'Disable Booster' for cooler, conflict-free frame pacing.",
                isConflictWarning = true,
            )
        }
        if (asoulRunning && affinityActive) {
            return JoyoseEngineAdvice(
                recommendedPreset = JoyosePreset.DISABLE_BOOSTER,
                message = "Conflict detected: AsoulOpt is active while Joyose cpuset/tuner is enabled. Apply 'Disable Booster' (or disable cpuset_enable in Custom Editor) to prevent thread-affinity tug-of-war.",
                isConflictWarning = true,
            )
        }
        if (status.detectedMode == JoyoseDetectedMode.STOCK_THROTTLED) {
            val lowest = listOf(status.booster.dynamicFpsM, status.booster.dynamicFps)
                .mapNotNull { parseLowestThrottleThresholdC(it) }
                .minOrNull()
            val threshText = lowest?.let { String.format(Locale.US, "%.1f C", it) } ?: "38-40 C"
            return JoyoseEngineAdvice(
                recommendedPreset = JoyosePreset.SMOOTH_DAILY,
                message = "Stock HyperOS cloud throttling detected (FPS cap starts at $threshText${if (status.booster.scaleAppEnable == true) " + auto resolution downscale ON" else ""}). Apply 'Smooth Daily' for cool smoothness or 'Gaming Unlock' for uncapped FPS.",
                isConflictWarning = false,
            )
        }
        if ((fasRunning || asoulRunning || smartEngineRunning) && !boosterActive) {
            val engineLabel = if (smartEngineRunning) "your external engine" else "your native gaming engine"
            return JoyoseEngineAdvice(
                message = "Optimal setup: Joyose Booster is silenced while $engineLabel runs cleanly with zero conflicts.",
                isConflictWarning = false,
            )
        }
        if (!status.isSyncComponentLocked && status.detectedMode != JoyoseDetectedMode.STOCK_THROTTLED) {
            return JoyoseEngineAdvice(
                message = "Custom live patch active. Enable 'Lock Cloud Auto-Sync' below so Xiaomi cloud does not overwrite your edits.",
                isConflictWarning = false,
            )
        }
        return JoyoseEngineAdvice(
            message = "Live cloud config active (${status.detectedMode.label}). You can unlock sync anytime to pull newer Xiaomi cloud updates, then re-apply your preset in place.",
            isConflictWarning = false,
        )
    }

    internal fun extractUser0PackageSection(dumpsysLines: List<String>): List<String> =
        HyperOsSuiteEngine.extractUser0PackageSection(dumpsysLines)

    fun parseDisabledJoyoseComponents(dumpsysLines: List<String>): Pair<Boolean, Boolean> {
        val scoped = extractUser0PackageSection(dumpsysLines)
        var receiverDisabled = false
        var jobDisabled = false
        var inDisabledBlock = false
        for (raw in scoped) {
            val line = raw.trim()
            if (line.equals("disabledComponents:", ignoreCase = true)) {
                inDisabledBlock = true
                continue
            }
            if (inDisabledBlock && (line.isEmpty() || line.startsWith("enabledComponents", ignoreCase = true) || line.endsWith(":") || line.startsWith("User "))) {
                inDisabledBlock = false
            }
            if (inDisabledBlock) {
                if (line.contains("CloudServerReceiver")) receiverDisabled = true
                if (line.contains("JoyoseJobScheduleService")) jobDisabled = true
            }
        }
        return receiverDisabled to jobDisabled
    }

    fun formatPrettyJson(raw: String): String {
        val parsed = runCatching { compactJson.parseToJsonElement(raw.trim()) }.getOrNull() ?: return raw
        return runCatching { prettyJson.encodeToString(JsonElement.serializer(), parsed) }.getOrDefault(raw)
    }

    // Root Copy -> Android SQLiteDatabase -> Integrity Check -> Atomic Restore

    private fun workDir(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, "joyose-work").apply { mkdirs() }

    private fun allocateOpDir(context: Context): File =
        File(workDir(context), "op-${UUID.randomUUID()}").apply { mkdirs() }

    private fun deleteOpDir(dir: File) {
        runCatching { dir.deleteRecursively() }
    }

    internal fun isHyperOs3SmartPStatus(status: JoyoseStatusSnapshot): Boolean =
        status.dbPath.endsWith("/SmartP.db", ignoreCase = true) ||
            status.dbSourceLabel.contains("SmartP.db", ignoreCase = true)

    internal fun resolveTargetDbMode(useSmartP: Boolean, keepReadOnlyAfterWrite: Boolean): String =
        if (keepReadOnlyAfterWrite && !useSmartP) "0444" else "0660"

    internal fun buildStageCopySnippet(qDir: String, qStaged: String): String =
        buildStageVarSnippet("DB", qDir, qStaged)

    private fun buildStageVarSnippet(srcVar: String, qDir: String, qStaged: String): String = """
STAGE_OWN="${'$'}(stat -c '%u:%g' $qDir 2>/dev/null || echo '')"
STAGE_CTX="${'$'}(stat -c '%C' $qDir 2>/dev/null || echo '')"
[ -n "${'$'}STAGE_OWN" ] || { echo "! Failed to resolve staging directory owner." >&2; exit 1; }
stage_fail() { rm -f $qStaged ${qStaged}-wal ${qStaged}-shm ${qStaged}-journal 2>/dev/null || true; exit 1; }
cp -f "${'$'}$srcVar" $qStaged 2>&1 || stage_fail
for _sfx in -wal -shm -journal; do
  if [ -f "${'$'}$srcVar${'$'}_sfx" ]; then
    cp -f "${'$'}$srcVar${'$'}_sfx" "${qStaged}${'$'}_sfx" 2>&1 || stage_fail
  fi
done
chown "${'$'}STAGE_OWN" $qStaged 2>/dev/null || stage_fail
chmod 0600 $qStaged 2>/dev/null || stage_fail
for _sfx in -wal -shm -journal; do
  if [ -f "${qStaged}${'$'}_sfx" ]; then
    chown "${'$'}STAGE_OWN" "${qStaged}${'$'}_sfx" 2>/dev/null || stage_fail
    chmod 0600 "${qStaged}${'$'}_sfx" 2>/dev/null || stage_fail
  fi
done
if [ -n "${'$'}STAGE_CTX" ] && [ "${'$'}STAGE_CTX" != "?" ]; then
  chcon "${'$'}STAGE_CTX" $qStaged 2>/dev/null || true
  for _sfx in -wal -shm -journal; do
    [ -f "${qStaged}${'$'}_sfx" ] && chcon "${'$'}STAGE_CTX" "${qStaged}${'$'}_sfx" 2>/dev/null || true
  done
fi
""".trimIndent()

    private fun isPermReadOnly(perm: String): Boolean =
        perm == "444" || perm == "0444" || perm == "400" || perm == "0400"

    private fun checkpointAndConvertToDelete(stagedDb: File): String? {
        val walFile = File("${stagedDb.absolutePath}-wal")
        var busy = -1
        var mode = ""
        SQLiteDatabase.openDatabase(
            stagedDb.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        ).use { db ->
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
                if (c.moveToFirst()) {
                    busy = c.getInt(0)
                }
            }
            if (busy != 0) {
                return "WAL checkpoint busy or failed (busy=$busy)."
            }
            db.rawQuery("PRAGMA journal_mode=DELETE", null).use { c ->
                if (c.moveToFirst()) {
                    mode = c.getString(0).orEmpty().trim()
                }
            }
            if (!mode.equals("delete", ignoreCase = true)) {
                return "Failed to switch SQLite journal_mode to DELETE (got '$mode')."
            }
        }
        if (walFile.exists() && walFile.length() > 0L) {
            return "Non-empty SQLite WAL remained after checkpoint (${walFile.length()} bytes)."
        }
        return null
    }

    private suspend fun probeInstalledMeta(context: Context): Triple<Boolean, String, Long> {
        val pm = context.applicationContext.packageManager
        return runCatching {
            val pi = pm.getPackageInfo(JOYOSE_PKG, 0)
            Triple(true, pi.versionName.orEmpty().ifBlank { "?" }, PackageInfoCompat.getLongVersionCode(pi))
        }.getOrDefault(Triple(false, "", 0L))
    }

    private data class StagedJoyoseFiles(
        val tegPath: String,
        val tegSize: Long,
        val tegMtime: String,
        val tegWalSig: String,
        val tegPerm: String,
        val tegHasBak: Boolean,
        val tegFile: File,
        val smartPPath: String,
        val smartPSize: Long,
        val smartPMtime: String,
        val smartPWalSig: String,
        val smartPPerm: String,
        val smartPHasBak: Boolean,
        val smartPFile: File,
        val cloudAllPath: String,
        val cloudAllFile: File,
        val stageErr: Boolean,
        val dumpSlice: List<String>,
    )

    private suspend fun stageAllJoyoseDbs(
        opDir: File,
        stopJoyoseFirst: Boolean,
        includePackageDump: Boolean,
    ): StagedJoyoseFiles = withContext(Dispatchers.IO) {
        val stagedTeg = File(opDir, "teg_config.db")
        val stagedSmartP = File(opDir, "SmartP.db")
        val stagedCloud = File(opDir, "cloud_all_data.db")
        val qDir = ShellRunner.shellQuote(opDir.absolutePath)
        val stageTeg = buildStageVarSnippet("TEG_DB", qDir, ShellRunner.shellQuote(stagedTeg.absolutePath))
        val stageSmartP = buildStageVarSnippet("SMARTP_DB", qDir, ShellRunner.shellQuote(stagedSmartP.absolutePath))
        val stageCloud = buildStageVarSnippet("CLOUD_DB", qDir, ShellRunner.shellQuote(stagedCloud.absolutePath))
        val stopCmd = if (stopJoyoseFirst) {
            """
am force-stop $JOYOSE_PKG 2>/dev/null || true
_wait=0
while [ "${'$'}_wait" -lt 15 ] && pidof $JOYOSE_PKG >/dev/null 2>&1; do
  sleep 0.1
  _wait=${'$'}((_wait + 1))
done
""".trimIndent()
        } else {
            ""
        }
        val dumpCmd = if (includePackageDump) {
            """
echo "KL_DUMP_BEGIN"
dumpsys package $JOYOSE_PKG 2>/dev/null | awk '/^Packages:/{p=1;print;next} p&&/^Hidden system packages:/{exit} p&&/^[A-Za-z]/{exit} p{print}' || true
echo "KL_DUMP_END"
""".trimIndent()
        } else {
            ""
        }
        val script = buildString {
            appendLine("TEG_DB=\"\"")
            appendLine("for p in \"$PRIMARY_DB_PATH\" \"$MIRROR_DB_PATH\" \"$FALLBACK_DB_PATH\"; do")
            appendLine("  if [ -f \"\$p\" ]; then TEG_DB=\"\$p\"; break; fi")
            appendLine("done")
            appendLine("SMARTP_DB=\"\"")
            appendLine("for p in \"$SMARTP_PRIMARY_DB_PATH\" \"$SMARTP_MIRROR_DB_PATH\" \"$SMARTP_FALLBACK_DB_PATH\"; do")
            appendLine("  if [ -f \"\$p\" ]; then SMARTP_DB=\"\$p\"; break; fi")
            appendLine("done")
            appendLine("CLOUD_DB=\"\"")
            appendLine("for p in \"$CLOUD_ALL_DATA_DB_PATH\" \"$CLOUD_ALL_DATA_MIRROR_DB_PATH\"; do")
            appendLine("  if [ -f \"\$p\" ]; then CLOUD_DB=\"\$p\"; break; fi")
            appendLine("done")
            if (stopCmd.isNotEmpty()) appendLine(stopCmd)
            appendLine("if [ -n \"\$TEG_DB\" ]; then")
            appendLine("  if ! (")
            appendLine(stageTeg)
            appendLine("  ) >/dev/null 2>&1; then echo \"STAGE_ERR=1\"; fi")
            appendLine("  echo \"TEG_PATH=\$TEG_DB\"")
            appendLine("  echo \"TEG_SIZE=\$(stat -c '%s' \"\$TEG_DB\" 2>/dev/null || wc -c < \"\$TEG_DB\" 2>/dev/null || echo 0)\"")
            appendLine("  echo \"TEG_MTIME=\$(stat -c '%Y' \"\$TEG_DB\" 2>/dev/null || echo '')\"")
            appendLine("  echo \"TEG_WAL_SIG=\$([ -f \"\$TEG_DB-wal\" ] && stat -c '%s:%Y' \"\$TEG_DB-wal\" 2>/dev/null || echo 'none')\"")
            appendLine("  echo \"TEG_PERM=\$(stat -c '%a' \"\$TEG_DB\" 2>/dev/null || echo 660)\"")
            appendLine("  if [ -f \"$BACKUP_DIR/teg_config.db.bak\" ] || [ -f \"\$TEG_DB.nagi.bak\" ]; then echo \"TEG_BAK=1\"; else echo \"TEG_BAK=0\"; fi")
            appendLine("fi")
            appendLine("if [ -n \"\$SMARTP_DB\" ]; then")
            appendLine("  if ! (")
            appendLine(stageSmartP)
            appendLine("  ) >/dev/null 2>&1; then echo \"STAGE_ERR=1\"; fi")
            appendLine("  echo \"SMARTP_PATH=\$SMARTP_DB\"")
            appendLine("  echo \"SMARTP_SIZE=\$(stat -c '%s' \"\$SMARTP_DB\" 2>/dev/null || wc -c < \"\$SMARTP_DB\" 2>/dev/null || echo 0)\"")
            appendLine("  echo \"SMARTP_MTIME=\$(stat -c '%Y' \"\$SMARTP_DB\" 2>/dev/null || echo '')\"")
            appendLine("  echo \"SMARTP_WAL_SIG=\$([ -f \"\$SMARTP_DB-wal\" ] && stat -c '%s:%Y' \"\$SMARTP_DB-wal\" 2>/dev/null || echo 'none')\"")
            appendLine("  echo \"SMARTP_PERM=\$(stat -c '%a' \"\$SMARTP_DB\" 2>/dev/null || echo 660)\"")
            appendLine("  if [ -f \"$BACKUP_DIR/SmartP.db.bak\" ] || [ -f \"\$SMARTP_DB.nagi.bak\" ]; then echo \"SMARTP_BAK=1\"; else echo \"SMARTP_BAK=0\"; fi")
            appendLine("fi")
            appendLine("if [ -n \"\$CLOUD_DB\" ]; then")
            appendLine("  (")
            appendLine(stageCloud)
            appendLine("  ) >/dev/null 2>&1 || true")
            appendLine("  echo \"CLOUD_PATH=\$CLOUD_DB\"")
            appendLine("fi")
            if (dumpCmd.isNotEmpty()) appendLine(dumpCmd)
        }
        val rawLines = ShellRunner.runRootCapture(script, timeoutSeconds = 12L)
        val kv = ShellRunner.parseRootTelemetryBatch(rawLines)
        val dumpStart = rawLines.indexOf("KL_DUMP_BEGIN")
        val dumpEnd = rawLines.indexOf("KL_DUMP_END")
        val dumpSlice = if (dumpStart >= 0 && dumpEnd > dumpStart) {
            rawLines.subList(dumpStart + 1, dumpEnd)
        } else {
            emptyList()
        }
        StagedJoyoseFiles(
            tegPath = kv["TEG_PATH"].orEmpty(),
            tegSize = kv["TEG_SIZE"]?.toLongOrNull() ?: 0L,
            tegMtime = kv["TEG_MTIME"].orEmpty(),
            tegWalSig = kv["TEG_WAL_SIG"].orEmpty(),
            tegPerm = kv["TEG_PERM"].orEmpty(),
            tegHasBak = kv["TEG_BAK"] == "1",
            tegFile = stagedTeg,
            smartPPath = kv["SMARTP_PATH"].orEmpty(),
            smartPSize = kv["SMARTP_SIZE"]?.toLongOrNull() ?: 0L,
            smartPMtime = kv["SMARTP_MTIME"].orEmpty(),
            smartPWalSig = kv["SMARTP_WAL_SIG"].orEmpty(),
            smartPPerm = kv["SMARTP_PERM"].orEmpty(),
            smartPHasBak = kv["SMARTP_BAK"] == "1",
            smartPFile = stagedSmartP,
            cloudAllPath = kv["CLOUD_PATH"].orEmpty(),
            cloudAllFile = stagedCloud,
            stageErr = kv["STAGE_ERR"] == "1",
            dumpSlice = dumpSlice,
        )
    }

    private fun inspectDbCloudTable(file: File): Pair<Boolean, List<ParsedCloudConfigEntry>> {
        if (!file.isFile || file.length() <= 0L) return false to emptyList()
        return runCatching {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            ).use { db ->
                val tables = readSqliteTableNames(db)
                if (!hasCloudConfigTable(tables)) {
                    false to emptyList()
                } else {
                    true to readCloudConfigEntries(db, fromSmartP = file.name.equals("SmartP.db", ignoreCase = true))
                }
            }
        }.getOrDefault(false to emptyList())
    }

    suspend fun probeJoyoseStatus(
        context: Context,
        hasRoot: Boolean,
    ): JoyoseStatusSnapshot = withContext(Dispatchers.IO) {
        cachedAppContext = context.applicationContext
        val (installed, verName, verCode) = probeInstalledMeta(context)
        if (!installed) {
            return@withContext JoyoseStatusSnapshot(
                installed = false,
                detectedMode = JoyoseDetectedMode.NOT_INSTALLED,
                loaded = true,
                rootProbed = hasRoot,
            )
        }
        if (!hasRoot) {
            return@withContext JoyoseStatusSnapshot(
                installed = true,
                versionName = verName,
                versionCode = verCode,
                detectedMode = JoyoseDetectedMode.DB_UNINITIALIZED,
                lastError = "Root access is required to inspect and edit Joyose cloud config.",
                loaded = true,
                rootProbed = false,
            )
        }

        ioMutex.withLock {
            val opDir = allocateOpDir(context)
            try {
                val staged = stageAllJoyoseDbs(
                    opDir = opDir,
                    stopJoyoseFirst = false,
                    includePackageDump = true,
                )
                val (receiverDisabled, jobDisabled) = parseDisabledJoyoseComponents(staged.dumpSlice)
                val hasTeg = staged.tegPath.isNotBlank() && staged.tegFile.isFile && staged.tegFile.length() > 0L
                val hasSmartP = staged.smartPPath.isNotBlank() && staged.smartPFile.isFile && staged.smartPFile.length() > 0L
                val hasCloudAll = staged.cloudAllPath.isNotBlank() && staged.cloudAllFile.isFile && staged.cloudAllFile.length() > 0L

                if (staged.stageErr) {
                    val existingPath = staged.smartPPath.ifBlank { staged.tegPath }
                    return@withLock JoyoseStatusSnapshot(
                        installed = true,
                        versionName = verName,
                        versionCode = verCode,
                        dbExists = existingPath.isNotBlank(),
                        dbPath = existingPath,
                        dbSizeBytes = maxOf(staged.smartPSize, staged.tegSize),
                        dbReadOnlyLocked = isPermReadOnly(staged.smartPPerm) || isPermReadOnly(staged.tegPerm),
                        backupExists = staged.smartPHasBak || staged.tegHasBak,
                        cloudReceiverDisabled = receiverDisabled,
                        jobServiceDisabled = jobDisabled,
                        detectedMode = JoyoseDetectedMode.CUSTOM,
                        lastError = "Failed to stage Joyose database (or WAL/journal/shm) for inspection.",
                        loaded = true,
                        rootProbed = true,
                    )
                }

                if (!hasTeg && !hasSmartP && !hasCloudAll) {
                    return@withLock JoyoseStatusSnapshot(
                        installed = true,
                        versionName = verName,
                        versionCode = verCode,
                        dbExists = false,
                        dbReadOnlyLocked = isPermReadOnly(staged.smartPPerm) || isPermReadOnly(staged.tegPerm),
                        backupExists = staged.smartPHasBak || staged.tegHasBak,
                        cloudReceiverDisabled = receiverDisabled,
                        jobServiceDisabled = jobDisabled,
                        detectedMode = JoyoseDetectedMode.DB_UNINITIALIZED,
                        loaded = true,
                        rootProbed = true,
                    )
                }

                val (tegHasCloud, tegEntries) = if (hasTeg) inspectDbCloudTable(staged.tegFile) else (false to emptyList())
                val (smartPHasCloud, smartPEntries) = if (hasSmartP) inspectDbCloudTable(staged.smartPFile) else (false to emptyList())

                // 1) Legacy MIUI / HyperOS 1-2 path: teg_config.db has cloud_config rows (or SmartP has no cloud_config)
                if (tegHasCloud && (tegEntries.isNotEmpty() || !smartPHasCloud)) {
                    val (rows, booster) = entriesToRowsAndBooster(tegEntries)
                    val mode = classifyJoyoseMode(installed = true, dbExists = true, booster = booster)
                    return@withLock JoyoseStatusSnapshot(
                        installed = true,
                        versionName = verName,
                        versionCode = verCode,
                        dbExists = true,
                        dbPath = staged.tegPath,
                        dbSizeBytes = staged.tegSize,
                        dbReadOnlyLocked = isPermReadOnly(staged.tegPerm),
                        backupExists = staged.tegHasBak,
                        cloudReceiverDisabled = receiverDisabled,
                        jobServiceDisabled = jobDisabled,
                        rows = rows,
                        booster = booster,
                        detectedMode = mode,
                        lastError = "",
                        loaded = true,
                        rootProbed = true,
                        dbSourceLabel = "teg_config.db",
                    )
                }

                // 2) HyperOS 3 path: SmartP.db (cloud_config override) merged with live cloud_all_data.db
                if (smartPHasCloud) {
                    val cloudAllEntries = if (hasCloudAll) readCloudAllDataEntriesFromFile(staged.cloudAllFile) else emptyList()
                    val merged = mergeHyperOsCloudEntries(smartPEntries = smartPEntries, cloudAllEntries = cloudAllEntries)
                    val (rows, booster) = entriesToRowsAndBooster(merged)
                    val hasSmartPOverride = smartPEntries.any { it.configName == BOOSTER_CONFIG_NAME }
                    val sourceLabel = when {
                        hasSmartPOverride -> "SmartP.db (HyperOS 3 override)"
                        cloudAllEntries.isNotEmpty() -> "cloud_all_data.db -> SmartP.db (HyperOS 3)"
                        else -> "SmartP.db (HyperOS 3)"
                    }
                    val mode = classifyJoyoseMode(installed = true, dbExists = true, booster = booster)
                    return@withLock JoyoseStatusSnapshot(
                        installed = true,
                        versionName = verName,
                        versionCode = verCode,
                        dbExists = true,
                        dbPath = staged.smartPPath,
                        dbSizeBytes = staged.smartPSize,
                        dbReadOnlyLocked = isPermReadOnly(staged.smartPPerm),
                        backupExists = staged.smartPHasBak || staged.tegHasBak,
                        cloudReceiverDisabled = receiverDisabled,
                        jobServiceDisabled = jobDisabled,
                        rows = rows,
                        booster = booster,
                        detectedMode = mode,
                        lastError = "",
                        loaded = true,
                        rootProbed = true,
                        dbSourceLabel = sourceLabel,
                    )
                }

                // 3) Fallback: teg_config.db exists without cloud_config table and SmartP.db has no cloud_config
                val errMsg = if (hasTeg) {
                    runCatching {
                        SQLiteDatabase.openDatabase(staged.tegFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                            val tables = readSqliteTableNames(db)
                            if (tables.any { it.equals("rules", ignoreCase = true) }) {
                                val ruleCount = runCatching {
                                    db.rawQuery("SELECT COUNT(*) FROM rules", null).use { c ->
                                        if (c.moveToFirst()) c.getInt(0) else 0
                                    }
                                }.getOrDefault(0)
                                "HyperOS 3 rules schema detected ($ruleCount rules) in teg_config.db, and SmartP.db cloud_config was not found yet. Launch a game once, then tap Refresh."
                            } else {
                                "teg_config.db has no cloud_config table yet. Wait for Joyose cloud sync, then tap Refresh."
                            }
                        }
                    }.getOrElse { exc -> "SQLite read failed: ${exc.message ?: exc.javaClass.simpleName}" }
                } else {
                    "Joyose database has no cloud_config table yet. Launch a game online, then tap Refresh."
                }
                JoyoseStatusSnapshot(
                    installed = true,
                    versionName = verName,
                    versionCode = verCode,
                    dbExists = hasTeg || hasSmartP,
                    dbPath = staged.smartPPath.ifBlank { staged.tegPath },
                    dbSizeBytes = maxOf(staged.smartPSize, staged.tegSize),
                    dbReadOnlyLocked = isPermReadOnly(staged.smartPPerm) || isPermReadOnly(staged.tegPerm),
                    backupExists = staged.smartPHasBak || staged.tegHasBak,
                    cloudReceiverDisabled = receiverDisabled,
                    jobServiceDisabled = jobDisabled,
                    detectedMode = JoyoseDetectedMode.DB_UNINITIALIZED,
                    lastError = errMsg,
                    loaded = true,
                    rootProbed = true,
                )
            } finally {
                deleteOpDir(opDir)
            }
        }
    }

    private data class MutationTargetContext(
        val db: SQLiteDatabase,
        val isHyperOs3SmartP: Boolean,
        val targetFileName: String,
        val cloudSeedEntries: Map<String, ParsedCloudConfigEntry>,
    )

    private suspend fun mutateLiveDbAtomically(
        context: Context,
        keepReadOnlyAfterWrite: Boolean,
        mutator: (MutationTargetContext) -> Result<String>,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        cachedAppContext = context.applicationContext
        ioMutex.withLock {
            mutateLiveDbAtomicallyLocked(context, keepReadOnlyAfterWrite, mutator)
        }
    }

    private suspend fun mutateLiveDbAtomicallyLocked(
        context: Context,
        keepReadOnlyAfterWrite: Boolean,
        mutator: (MutationTargetContext) -> Result<String>,
    ): Pair<Boolean, String> {
        val opDir = allocateOpDir(context)
        try {
            val staged = stageAllJoyoseDbs(
                opDir = opDir,
                stopJoyoseFirst = true,
                includePackageDump = false,
            )
            if (staged.stageErr) {
                return false to "Failed to stage Joyose database cleanly (partial DB/WAL copy aborted)."
            }
            val hasTeg = staged.tegPath.isNotBlank() && staged.tegFile.isFile && staged.tegFile.length() > 0L
            val hasSmartP = staged.smartPPath.isNotBlank() && staged.smartPFile.isFile && staged.smartPFile.length() > 0L
            val (tegHasCloud, tegEntries) = if (hasTeg) inspectDbCloudTable(staged.tegFile) else (false to emptyList())
            val (smartPHasCloud, _) = if (hasSmartP) inspectDbCloudTable(staged.smartPFile) else (false to emptyList())

            val useSmartP = !(tegHasCloud && (tegEntries.isNotEmpty() || !smartPHasCloud)) && smartPHasCloud
            val targetDbPath = if (useSmartP) staged.smartPPath else staged.tegPath
            val targetStagedFile = if (useSmartP) staged.smartPFile else staged.tegFile
            val targetFileName = if (useSmartP) "SmartP.db" else "teg_config.db"
            val targetStagedSize = if (useSmartP) staged.smartPSize else staged.tegSize
            val targetStagedMtime = if (useSmartP) staged.smartPMtime else staged.tegMtime
            val targetStagedWalSig = if (useSmartP) staged.smartPWalSig else staged.tegWalSig
            val alreadyHasBackup = if (useSmartP) staged.smartPHasBak else staged.tegHasBak

            if (targetDbPath.isBlank() || !targetStagedFile.isFile || targetStagedFile.length() <= 0L) {
                return false to "Joyose database (teg_config.db / SmartP.db) not found. Wait for initial sync first."
            }

            val cloudSeedMap = if (useSmartP && staged.cloudAllFile.isFile && staged.cloudAllFile.length() > 0L) {
                readCloudAllDataEntriesFromFile(staged.cloudAllFile).associateBy { it.configName }
            } else {
                emptyMap()
            }

            // 2) Verify WAL checkpoint + journal_mode=DELETE before capturing one-time stock backup,
            //    then mutate via Android built-in SQLiteDatabase + verify checkpoint & SQLite integrity.
            val preMutationBackup = File(opDir, "$targetFileName.pre.bak")
            val summaryMsg = try {
                checkpointAndConvertToDelete(targetStagedFile)?.let { err ->
                    return false to "Aborted before backup: $err"
                }
                if (!alreadyHasBackup) {
                    targetStagedFile.copyTo(preMutationBackup, overwrite = true)
                }

                val result = SQLiteDatabase.openDatabase(
                    targetStagedFile.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { db ->
                    db.beginTransaction()
                    try {
                        val res = mutator(
                            MutationTargetContext(
                                db = db,
                                isHyperOs3SmartP = useSmartP,
                                targetFileName = targetFileName,
                                cloudSeedEntries = cloudSeedMap,
                            ),
                        )
                        if (res.isFailure) {
                            return@use res
                        }
                        db.setTransactionSuccessful()
                        res
                    } finally {
                        db.endTransaction()
                    }
                }
                if (result.isFailure) {
                    return false to (result.exceptionOrNull()?.message ?: "SQLite mutation failed.")
                }

                // Verify WAL checkpoint + DELETE mode + SQLite integrity before atomic write-back
                checkpointAndConvertToDelete(targetStagedFile)?.let { err ->
                    return false to "Aborted write: $err"
                }
                val integrityOk = SQLiteDatabase.openDatabase(
                    targetStagedFile.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                ).use { db ->
                    db.rawQuery("PRAGMA integrity_check", null).use { c ->
                        c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
                    }
                }
                if (!integrityOk) {
                    return false to "Aborted write: SQLite integrity check failed."
                }
                result.getOrThrow()
            } catch (exc: Exception) {
                return false to "SQLite error: ${exc.message ?: exc.javaClass.simpleName}"
            }

            // 3) Atomic root write-back with exact original UID:GID owner, mode, one-time backup, and SELinux context
            val qDb = ShellRunner.shellQuote(targetDbPath)
            val qStaged = ShellRunner.shellQuote(targetStagedFile.absolutePath)
            val qPreBak = ShellRunner.shellQuote(preMutationBackup.absolutePath)
            // HyperOS 3 SmartP.db must stay 0660 because Joyose SmartOpService opens it RW and crashes on 0444.
            val targetMode = resolveTargetDbMode(useSmartP = useSmartP, keepReadOnlyAfterWrite = keepReadOnlyAfterWrite)
            val backupPath = "$BACKUP_DIR/$targetFileName.bak"
            val qBackupPath = ShellRunner.shellQuote(backupPath)
            val backupSaveCmd = if (!alreadyHasBackup && preMutationBackup.isFile) {
                """
mkdir -p "$BACKUP_DIR" 2>/dev/null || true
chmod 0700 "$BACKUP_DIR" 2>/dev/null || true
if [ ! -f $qBackupPath ] && [ ! -f "${'$'}DB.nagi.bak" ]; then
  cp -f $qPreBak $qBackupPath && [ -s $qBackupPath ] || exit 1
  chmod 0600 $qBackupPath 2>/dev/null || true
fi
""".trimIndent()
            } else {
                ""
            }
            val qExpectedMtime = ShellRunner.shellQuote(targetStagedMtime)
            val restoreScript = buildString {
                appendLine("DB=$qDb")
                appendLine("[ ! -L \"\$DB\" ] || { echo \"! Refused symlink target DB.\"; exit 1; }")
                appendLine("[ ! -L \"\$DB.nagi.tmp\" ] || { echo \"! Refused symlink temp DB.\"; exit 1; }")
                appendLine("DB_DIR=\"\$(dirname \"\$DB\")\"")
                appendLine("OWNER=\"\$(stat -c '%u:%g' \"\$DB_DIR\" 2>/dev/null || stat -c '%u:%g' \"\$DB\" 2>/dev/null || echo '')\"")
                appendLine("ORIG_CTX=\"\$(stat -c '%C' \"\$DB\" 2>/dev/null || stat -c '%C' \"\$DB_DIR\" 2>/dev/null || echo '')\"")
                appendLine("am force-stop $JOYOSE_PKG 2>/dev/null || true")
                appendLine("_wait=0; while [ \"\$_wait\" -lt 15 ] && pidof $JOYOSE_PKG >/dev/null 2>&1; do sleep 0.1; _wait=\$((_wait + 1)); done")
                if (targetStagedSize > 0L) {
                    appendLine("CUR_SZ=\"\$(stat -c '%s' \"\$DB\" 2>/dev/null || echo '')\"")
                    appendLine("[ -z \"\$CUR_SZ\" ] || [ \"\$CUR_SZ\" = \"$targetStagedSize\" ] || { echo \"! Joyose DB changed concurrently (size mismatch); retry.\"; exit 1; }")
                }
                if (targetStagedMtime.isNotBlank()) {
                    appendLine("CUR_MT=\"\$(stat -c '%Y' \"\$DB\" 2>/dev/null || echo '')\"")
                    appendLine("[ -z \"\$CUR_MT\" ] || [ \"\$CUR_MT\" = $qExpectedMtime ] || { echo \"! Joyose DB changed concurrently (mtime mismatch); retry.\"; exit 1; }")
                }
                if (targetStagedWalSig.isNotBlank()) {
                    val qExpectedWal = ShellRunner.shellQuote(targetStagedWalSig)
                    appendLine("CUR_WAL=\"\$([ -f \"\$DB-wal\" ] && stat -c '%s:%Y' \"\$DB-wal\" 2>/dev/null || echo 'none')\"")
                    appendLine("[ \"\$CUR_WAL\" = $qExpectedWal ] || { echo \"! Joyose WAL changed concurrently; retry.\"; exit 1; }")
                }
                appendLine("chattr -i \"\$DB\" 2>/dev/null || true")
                appendLine("chmod 0660 \"\$DB\" 2>/dev/null || true")
                if (backupSaveCmd.isNotEmpty()) appendLine(backupSaveCmd)
                appendLine("rm -f \"\$DB.nagi.tmp\" 2>/dev/null || true")
                appendLine("cp -f $qStaged \"\$DB.nagi.tmp\" 2>&1 || exit 1")
                appendLine("if [ -n \"\$OWNER\" ]; then chown \"\$OWNER\" \"\$DB.nagi.tmp\" 2>/dev/null || { rm -f \"\$DB.nagi.tmp\"; echo \"! chown failed\"; exit 1; }; fi")
                appendLine("if [ -n \"\$ORIG_CTX\" ] && [ \"\$ORIG_CTX\" != \"?\" ]; then chcon \"\$ORIG_CTX\" \"\$DB.nagi.tmp\" 2>/dev/null || true; fi")
                appendLine("chmod $targetMode \"\$DB.nagi.tmp\" 2>/dev/null || { rm -f \"\$DB.nagi.tmp\"; echo \"! chmod failed\"; exit 1; }")
                appendLine("mv -f \"\$DB.nagi.tmp\" \"\$DB\" 2>&1 || exit 1")
                appendLine("rm -f \"\$DB-wal\" \"\$DB-shm\" \"\$DB-journal\" 2>/dev/null || true")
                appendLine("if [ -z \"\$ORIG_CTX\" ] || [ \"\$ORIG_CTX\" = \"?\" ]; then restorecon \"\$DB\" 2>/dev/null || true; fi")
                appendLine("sync")
                appendLine("echo \"RESTORE_OK=1\"")
            }

            val msgs = mutableListOf<String>()
            val rc = ShellRunner.runRootStreaming(restoreScript, { msgs += it }, timeoutSeconds = 12L)
            return if (rc == 0) {
                true to summaryMsg
            } else {
                false to (msgs.lastOrNull() ?: "Failed to restore $targetFileName (exit $rc).")
            }
        } finally {
            deleteOpDir(opDir)
        }
    }

    suspend fun applyPreset(
        context: Context,
        preset: JoyosePreset,
        asoulActive: Boolean,
        keepReadOnlyLock: Boolean,
    ): Pair<Boolean, String> {
        if (preset == JoyosePreset.WIPE_BOOSTER_ROW) {
            return mutateLiveDbAtomically(context, keepReadOnlyAfterWrite = keepReadOnlyLock) { ctx ->
                val db = ctx.db
                if (!hasCloudConfigTable(readSqliteTableNames(db))) {
                    return@mutateLiveDbAtomically Result.success("cloud_config table is absent in ${ctx.targetFileName} (nothing to wipe).")
                }
                if (ctx.isHyperOs3SmartP) {
                    val cols = readCloudConfigColumns(db)
                    val cv = ContentValues().apply {
                        put("config_name", BOOSTER_CONFIG_NAME)
                        put("group_name", BOOSTER_CONFIG_NAME)
                        put("enable", 0)
                        put("version", VERSION_OVERRIDE)
                        if ("with_model" in cols) put("with_model", 0)
                        if ("model" in cols) put("model", "")
                        put("params", "{}")
                    }
                    val rowId = db.insertWithOnConflict("cloud_config", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    if (rowId == -1L) {
                        Result.failure(IllegalStateException("Failed to write empty booster_config override in SmartP.db."))
                    } else {
                        Result.success("Cleared booster_config via disabled HyperOS 3 SmartP.db override (backup preserved).")
                    }
                } else {
                    val deleted = db.delete("cloud_config", "config_name = ?", arrayOf(BOOSTER_CONFIG_NAME))
                    if (deleted > 0) {
                        Result.success("Removed booster_config row from live teg_config.db (backup preserved).")
                    } else {
                        Result.success("booster_config row was already absent in teg_config.db.")
                    }
                }
            }
        }
        val patch = presetToPatch(preset, asoulActive = asoulActive)
        val note = if (asoulActive && (preset == JoyosePreset.SMOOTH_DAILY || preset == JoyosePreset.GAMING_UNLOCK)) {
            " (auto-disabled cpuset/tuner for AsoulOpt compatibility)"
        } else {
            ""
        }
        return applyCustomPatch(
            context = context,
            patch = patch,
            keepReadOnlyLock = keepReadOnlyLock,
            successLabel = "Applied '${preset.label}' in-place on live cloud DB$note.",
        )
    }

    suspend fun applyCustomPatch(
        context: Context,
        patch: JoyoseCustomPatch,
        keepReadOnlyLock: Boolean,
        successLabel: String = "Updated live booster_config in Joyose DB.",
    ): Pair<Boolean, String> = mutateLiveDbAtomically(context, keepReadOnlyAfterWrite = keepReadOnlyLock) { ctx ->
        val db = ctx.db
        if (!hasCloudConfigTable(readSqliteTableNames(db))) {
            return@mutateLiveDbAtomically Result.failure(
                IllegalStateException("cloud_config table is not present in ${ctx.targetFileName}."),
            )
        }
        var rawParams: String? = null
        var curVersion = 0L
        var existsInTarget = false
        db.rawQuery(
            "SELECT params, version FROM cloud_config WHERE config_name = ? LIMIT 1",
            arrayOf(BOOSTER_CONFIG_NAME),
        ).use { c ->
            if (c.moveToFirst()) {
                rawParams = c.getString(0)
                curVersion = c.getLong(1)
                existsInTarget = true
            }
        }
        val targetParamsEmpty = isEffectivelyEmptyBoosterParams(rawParams)
        val seedEntry = if (targetParamsEmpty && ctx.isHyperOs3SmartP) {
            ctx.cloudSeedEntries[BOOSTER_CONFIG_NAME]
        } else {
            null
        }
        val existingParams = rawParams?.takeIf { !isEffectivelyEmptyBoosterParams(it) } ?: seedEntry?.paramsJson
            ?: return@mutateLiveDbAtomically Result.failure(
                IllegalStateException("booster_config not found in ${ctx.targetFileName} or cloud_all_data.db. Restore backup or allow cloud sync first."),
            )
        val effectivePrevVersion = maxOf(curVersion, seedEntry?.version ?: 0L)
        val effectivePatch = if (ctx.isHyperOs3SmartP) patch.copy(bumpVersion = true) else patch
        val patchedParams = patchBoosterParamsJson(existingParams, effectivePatch).getOrElse { exc ->
            return@mutateLiveDbAtomically Result.failure(exc)
        }
        val targetVersion = if (effectivePatch.bumpVersion) {
            maxOf(VERSION_OVERRIDE, effectivePrevVersion + 1L)
        } else {
            effectivePrevVersion
        }
        if (existsInTarget) {
            val cv = ContentValues().apply {
                put("enable", if (patch.rowEnabled) 1 else 0)
                put("params", patchedParams)
                if (patch.bumpVersion || ctx.isHyperOs3SmartP) {
                    put("version", targetVersion)
                }
            }
            val rowsUpdated = db.update("cloud_config", cv, "config_name = ?", arrayOf(BOOSTER_CONFIG_NAME))
            if (rowsUpdated <= 0) {
                Result.failure(IllegalStateException("No rows updated in cloud_config."))
            } else {
                Result.success(successLabel)
            }
        } else {
            val cols = readCloudConfigColumns(db)
            val cv = ContentValues().apply {
                put("config_name", BOOSTER_CONFIG_NAME)
                put("group_name", seedEntry?.groupName?.ifBlank { BOOSTER_CONFIG_NAME } ?: BOOSTER_CONFIG_NAME)
                put("enable", if (patch.rowEnabled) 1 else 0)
                put("version", targetVersion)
                if ("with_model" in cols) put("with_model", if (seedEntry?.withModel == true) 1 else 0)
                if ("model" in cols) put("model", seedEntry?.model.orEmpty())
                put("params", patchedParams)
            }
            val rowId = db.insertWithOnConflict("cloud_config", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            if (rowId == -1L) {
                Result.failure(IllegalStateException("Failed to insert booster_config override in ${ctx.targetFileName}."))
            } else {
                Result.success(successLabel)
            }
        }
    }

    suspend fun setCloudConfigRowEnabled(
        context: Context,
        configName: String,
        enabled: Boolean,
        keepReadOnlyLock: Boolean,
    ): Pair<Boolean, String> {
        val clean = configName.trim()
        if (!isValidConfigName(clean)) return false to "Invalid config_name: $configName"
        return mutateLiveDbAtomically(context, keepReadOnlyAfterWrite = keepReadOnlyLock) { ctx ->
            val db = ctx.db
            if (!hasCloudConfigTable(readSqliteTableNames(db))) {
                return@mutateLiveDbAtomically Result.failure(
                    IllegalStateException("cloud_config table is not present in ${ctx.targetFileName}."),
                )
            }
            val cv = ContentValues().apply {
                put("enable", if (enabled) 1 else 0)
            }
            val n = db.update("cloud_config", cv, "config_name = ?", arrayOf(clean))
            if (n > 0) {
                Result.success("Set '$clean' enable=${if (enabled) 1 else 0} in live ${ctx.targetFileName}.")
            } else if (ctx.isHyperOs3SmartP) {
                val seed = ctx.cloudSeedEntries[clean]
                    ?: return@mutateLiveDbAtomically Result.failure(IllegalStateException("Row '$clean' not found in cloud_config or cloud_all_data.db."))
                val cols = readCloudConfigColumns(db)
                val insertCv = ContentValues().apply {
                    put("config_name", seed.configName)
                    put("group_name", seed.groupName)
                    put("enable", if (enabled) 1 else 0)
                    put("version", maxOf(VERSION_OVERRIDE, seed.version + 1L))
                    if ("with_model" in cols) put("with_model", if (seed.withModel) 1 else 0)
                    if ("model" in cols) put("model", seed.model)
                    put("params", seed.paramsJson)
                }
                val id = db.insertWithOnConflict("cloud_config", null, insertCv, SQLiteDatabase.CONFLICT_REPLACE)
                if (id != -1L) {
                    Result.success("Set '$clean' enable=${if (enabled) 1 else 0} via SmartP.db override.")
                } else {
                    Result.failure(IllegalStateException("Failed to write '$clean' override in SmartP.db."))
                }
            } else {
                Result.failure(IllegalStateException("Row '$clean' not found in cloud_config."))
            }
        }
    }

    suspend fun readRowPrettyJson(
        context: Context,
        configName: String,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        cachedAppContext = context.applicationContext
        val clean = configName.trim()
        if (!isValidConfigName(clean)) return@withContext false to "Invalid config_name."
        ioMutex.withLock {
            val opDir = allocateOpDir(context)
            try {
                val staged = stageAllJoyoseDbs(opDir, stopJoyoseFirst = false, includePackageDump = false)
                val (tegHasCloud, tegEntries) = if (staged.tegFile.isFile && staged.tegFile.length() > 0L) {
                    inspectDbCloudTable(staged.tegFile)
                } else {
                    false to emptyList()
                }
                val (smartPHasCloud, smartPEntries) = if (staged.smartPFile.isFile && staged.smartPFile.length() > 0L) {
                    inspectDbCloudTable(staged.smartPFile)
                } else {
                    false to emptyList()
                }
                val entry = if (tegHasCloud && (tegEntries.isNotEmpty() || !smartPHasCloud)) {
                    tegEntries.firstOrNull { it.configName == clean }
                } else {
                    val cloudAllEntries = if (staged.cloudAllFile.isFile && staged.cloudAllFile.length() > 0L) {
                        readCloudAllDataEntriesFromFile(staged.cloudAllFile)
                    } else {
                        emptyList()
                    }
                    mergeHyperOsCloudEntries(smartPEntries, cloudAllEntries).firstOrNull { it.configName == clean }
                }
                val raw = entry?.paramsJson.orEmpty()
                if (raw.isBlank()) {
                    false to "Row '$clean' not found or has empty params."
                } else {
                    true to formatPrettyJson(raw)
                }
            } catch (exc: Exception) {
                false to "Failed to read '$clean': ${exc.message}"
            } finally {
                deleteOpDir(opDir)
            }
        }
    }

    internal fun buildCloudSyncComponentsScript(lock: Boolean): String {
        val verb = if (lock) "disable" else "enable"
        return """
            OK=0; FAIL=0
            if pm $verb $CLOUD_SERVER_RECEIVER 2>&1; then OK=${'$'}((OK + 1)); else FAIL=${'$'}((FAIL + 1)); fi
            if pm $verb $JOB_SCHEDULE_SERVICE 2>&1; then OK=${'$'}((OK + 1)); else FAIL=${'$'}((FAIL + 1)); fi
            am force-stop $JOYOSE_PKG 2>/dev/null || true
            if [ "${'$'}OK" -eq 0 ]; then
              echo "! Failed to update Joyose cloud sync components (fail=${'$'}FAIL)."
              exit 1
            fi
            echo "Joyose cloud sync components ${if (lock) "locked (disabled)" else "unlocked (enabled)"} (ok=${'$'}OK, fail=${'$'}FAIL)."
        """.trimIndent()
    }

    suspend fun setCloudSyncComponentsLocked(lock: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val script = buildCloudSyncComponentsScript(lock)
            val msgs = mutableListOf<String>()
            val rc = ShellRunner.runRootStreaming(script, { msgs += it }, timeoutSeconds = 10L)
            (rc == 0) to (msgs.lastOrNull() ?: "Updated Joyose cloud sync components.")
        }
    }

    suspend fun setDbReadOnlyLocked(
        lock: Boolean,
        context: Context? = null,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val resolvedContext = context?.applicationContext ?: cachedAppContext
            if (lock && resolvedContext != null) {
                return@withLock mutateLiveDbAtomicallyLocked(
                    context = resolvedContext,
                    keepReadOnlyAfterWrite = true,
                ) { ctx ->
                    if (ctx.isHyperOs3SmartP) {
                        Result.success("SmartP.db kept writable (0660) on HyperOS 3: chmod 0444 crashes Joyose SmartOpService. Version 2099123199 + Cloud Auto-Sync Lock already protects your patch.")
                    } else {
                        Result.success("${ctx.targetFileName} checkpointed and set to 0444 (Read-Only Lock ON).")
                    }
                }
            }
            val mode = if (lock) "0444" else "0660"
            val walHandling = if (lock) {
                """
if [ -f "${'$'}DB-wal" ] || [ -f "${'$'}DB-shm" ]; then
  if command -v sqlite3 >/dev/null 2>&1; then
    chmod 0660 "${'$'}DB" 2>/dev/null || true
    sqlite3 "${'$'}DB" "PRAGMA wal_checkpoint(TRUNCATE); PRAGMA journal_mode=DELETE;" >/dev/null 2>&1 || { echo "! WAL checkpoint failed before read-only lock."; exit 1; }
    if [ -s "${'$'}DB-wal" ]; then
      echo "! Non-empty WAL remained after checkpoint; refused read-only lock."
      exit 1
    fi
    rm -f "${'$'}DB-wal" "${'$'}DB-shm" 2>/dev/null || true
  elif [ -s "${'$'}DB-wal" ]; then
    echo "! Active WAL file present; refresh Joyose or apply a preset before enabling read-only lock."
    exit 1
  else
    rm -f "${'$'}DB-wal" "${'$'}DB-shm" 2>/dev/null || true
  fi
fi
""".trimIndent()
            } else {
                ""
            }
            val script = """
                SMARTP_DB=""
                for p in "$SMARTP_PRIMARY_DB_PATH" "$SMARTP_MIRROR_DB_PATH" "$SMARTP_FALLBACK_DB_PATH"; do
                  if [ -f "${'$'}p" ]; then SMARTP_DB="${'$'}p"; break; fi
                done
                TEG_DB=""
                for p in "$PRIMARY_DB_PATH" "$MIRROR_DB_PATH" "$FALLBACK_DB_PATH"; do
                  if [ -f "${'$'}p" ]; then TEG_DB="${'$'}p"; break; fi
                done
                UPDATED=0
                am force-stop $JOYOSE_PKG 2>/dev/null || true
                for DB in "${'$'}SMARTP_DB" "${'$'}TEG_DB"; do
                  if [ -n "${'$'}DB" ] && [ -f "${'$'}DB" ]; then
                    chattr -i "${'$'}DB" 2>/dev/null || true
                    if [ "${'$'}DB" = "${'$'}SMARTP_DB" ] && [ "$mode" = "0444" ]; then
                      chmod 0660 "${'$'}DB" 2>&1 || exit 1
                    else
                      $walHandling
                      chmod $mode "${'$'}DB" 2>&1 || exit 1
                    fi
                    UPDATED=${'$'}((UPDATED + 1))
                  fi
                done
                if [ "${'$'}UPDATED" -eq 0 ]; then
                  echo "! Joyose DB not found."
                  exit 2
                fi
                echo "Joyose DB permission set to $mode (${if (lock) "Read-Only Lock ON" else "Writable"})."
            """.trimIndent()
            val msgs = mutableListOf<String>()
            val rc = ShellRunner.runRootStreaming(script, { msgs += it }, timeoutSeconds = 8L)
            (rc == 0) to (msgs.lastOrNull() ?: "Updated DB permissions.")
        }
    }

    internal fun buildRestoreStockBackupScript(): String = """
                am force-stop $JOYOSE_PKG 2>/dev/null || true
                _wait=0; while [ "${'$'}_wait" -lt 15 ] && pidof $JOYOSE_PKG >/dev/null 2>&1; do sleep 0.1; _wait=${'$'}((_wait + 1)); done
                SMARTP_DB=""
                for p in "$SMARTP_PRIMARY_DB_PATH" "$SMARTP_MIRROR_DB_PATH" "$SMARTP_FALLBACK_DB_PATH"; do
                  if [ -f "${'$'}p.nagi.bak" ] || [ -f "${'$'}p" ]; then SMARTP_DB="${'$'}p"; break; fi
                done
                TEG_DB=""
                for p in "$PRIMARY_DB_PATH" "$MIRROR_DB_PATH" "$FALLBACK_DB_PATH"; do
                  if [ -f "${'$'}p.nagi.bak" ] || [ -f "${'$'}p" ]; then TEG_DB="${'$'}p"; break; fi
                done
                RESTORED=0
                for DB in "${'$'}SMARTP_DB" "${'$'}TEG_DB"; do
                  if [ -z "${'$'}DB" ]; then continue; fi
                  DB_BASE="${'$'}(basename "${'$'}DB")"
                  BAK_SRC=""
                  if [ -f "$BACKUP_DIR/${'$'}DB_BASE.bak" ]; then
                    BAK_SRC="$BACKUP_DIR/${'$'}DB_BASE.bak"
                  elif [ -f "${'$'}DB.nagi.bak" ]; then
                    BAK_SRC="${'$'}DB.nagi.bak"
                  fi
                  if [ -n "${'$'}BAK_SRC" ]; then
                    DB_DIR="${'$'}(dirname "${'$'}DB")"
                    OWNER="${'$'}(stat -c '%u:%g' "${'$'}DB_DIR" 2>/dev/null || stat -c '%u:%g' "${'$'}DB" 2>/dev/null || echo '')"
                    ORIG_CTX="${'$'}(stat -c '%C' "${'$'}DB" 2>/dev/null || stat -c '%C' "${'$'}DB_DIR" 2>/dev/null || echo '')"
                    chattr -i "${'$'}DB" 2>/dev/null || true
                    chmod 0660 "${'$'}DB" 2>/dev/null || true
                    cp -f "${'$'}BAK_SRC" "${'$'}DB.nagi.tmp" 2>&1 || exit 1
                    if [ -n "${'$'}OWNER" ]; then chown "${'$'}OWNER" "${'$'}DB.nagi.tmp" 2>/dev/null || { rm -f "${'$'}DB.nagi.tmp"; echo "! chown failed"; exit 1; }; fi
                    if [ -n "${'$'}ORIG_CTX" ] && [ "${'$'}ORIG_CTX" != "?" ]; then chcon "${'$'}ORIG_CTX" "${'$'}DB.nagi.tmp" 2>/dev/null || true; fi
                    chmod 0660 "${'$'}DB.nagi.tmp" 2>/dev/null || { rm -f "${'$'}DB.nagi.tmp"; echo "! chmod failed"; exit 1; }
                    mv -f "${'$'}DB.nagi.tmp" "${'$'}DB" 2>&1 || exit 1
                    rm -f "${'$'}DB-wal" "${'$'}DB-shm" "${'$'}DB-journal" 2>/dev/null || true
                    if [ -z "${'$'}ORIG_CTX" ] || [ "${'$'}ORIG_CTX" = "?" ]; then restorecon "${'$'}DB" 2>/dev/null || true; fi
                    RESTORED=${'$'}((RESTORED + 1))
                  elif [ -f "${'$'}DB" ]; then
                    chattr -i "${'$'}DB" 2>/dev/null || true
                    chmod 0660 "${'$'}DB" 2>/dev/null || true
                  fi
                done
                pm enable $CLOUD_SERVER_RECEIVER 2>/dev/null || true
                pm enable $JOB_SCHEDULE_SERVICE 2>/dev/null || true
                sync
                if [ "${'$'}RESTORED" -gt 0 ]; then
                  echo "Restored original stock Joyose DB backup and unlocked Cloud Sync."
                else
                  echo "Unlocked Joyose DB & cloud sync (no backup snapshot to restore)."
                fi
            """.trimIndent()

    suspend fun restoreStockBackupAndUnlock(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val script = buildRestoreStockBackupScript()
            val msgs = mutableListOf<String>()
            val rc = ShellRunner.runRootStreaming(script, { msgs += it }, timeoutSeconds = 12L)
            (rc == 0) to (msgs.lastOrNull() ?: "Restore failed (exit $rc).")
        }
    }

    /**
     * Unlocks cloud sync components, makes DB writable, and clears any Nagi version override
     * (`>= VERSION_OVERRIDE`): on HyperOS 3 (`SmartP.db`), removes override rows so Joyose pulls
     * stock `cloud_all_data.db` immediately; on legacy `teg_config.db`, resets `version` to `1`.
     */
    suspend fun unlockAndPrepareCloudResync(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        cachedAppContext = context.applicationContext
        ioMutex.withLock {
            val (mutOk, mutMsg) = mutateLiveDbAtomicallyLocked(context, keepReadOnlyAfterWrite = false) { ctx ->
                val db = ctx.db
                if (!hasCloudConfigTable(readSqliteTableNames(db))) {
                    return@mutateLiveDbAtomicallyLocked Result.success("No cloud_config table to reset; proceeding to unlock cloud sync.")
                }
                if (ctx.isHyperOs3SmartP) {
                    db.delete("cloud_config", "version >= ?", arrayOf(VERSION_OVERRIDE.toString()))
                    return@mutateLiveDbAtomicallyLocked Result.success("Cleared HyperOS 3 SmartP.db overrides for fresh cloud sync.")
                }
                val updates = mutableListOf<Triple<Long, Boolean, String?>>()
                db.rawQuery("SELECT _id, version, params FROM cloud_config", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val ver = c.getLong(1)
                        val params = c.getString(2).orEmpty()
                        val resetCol = ver >= VERSION_OVERRIDE
                        val resetParams = resetHeaderVersionOverrideInParamsJson(params)
                        if (resetCol || resetParams != null) {
                            updates += Triple(id, resetCol, resetParams)
                        }
                    }
                }
                for ((id, resetCol, resetParams) in updates) {
                    val cv = ContentValues().apply {
                        if (resetCol) put("version", 1L)
                        if (resetParams != null) put("params", resetParams)
                    }
                    if (cv.size() > 0) {
                        db.update("cloud_config", cv, "_id = ?", arrayOf(id.toString()))
                    }
                }
                Result.success("Reset version override for fresh cloud sync.")
            }
            if (!mutOk) {
                return@withLock false to mutMsg
            }
            val script = """
                SMARTP_DB=""
                for p in "$SMARTP_PRIMARY_DB_PATH" "$SMARTP_MIRROR_DB_PATH" "$SMARTP_FALLBACK_DB_PATH"; do
                  if [ -f "${'$'}p" ]; then SMARTP_DB="${'$'}p"; break; fi
                done
                TEG_DB=""
                for p in "$PRIMARY_DB_PATH" "$MIRROR_DB_PATH" "$FALLBACK_DB_PATH"; do
                  if [ -f "${'$'}p" ]; then TEG_DB="${'$'}p"; break; fi
                done
                for DB in "${'$'}SMARTP_DB" "${'$'}TEG_DB"; do
                  if [ -n "${'$'}DB" ] && [ -f "${'$'}DB" ]; then
                    chattr -i "${'$'}DB" 2>/dev/null || true
                    chmod 0660 "${'$'}DB" 2>/dev/null || true
                  fi
                done
                pm enable $CLOUD_SERVER_RECEIVER 2>/dev/null || true
                pm enable $JOB_SCHEDULE_SERVICE 2>/dev/null || true
                am force-stop $JOYOSE_PKG 2>/dev/null || true
                echo "Cloud sync unlocked, DB writable, and override cleared. Stay online or launch a game briefly, then tap Refresh to inspect the newest cloud config."
            """.trimIndent()
            val msgs = mutableListOf<String>()
            val rc = ShellRunner.runRootStreaming(script, { msgs += it }, timeoutSeconds = 10L)
            (rc == 0) to (msgs.lastOrNull() ?: "Unlocked cloud sync.")
        }
    }
}
