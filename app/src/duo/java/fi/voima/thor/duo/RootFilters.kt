package fi.voima.thor.duo

import fi.voima.thor.core.ReportScrub

/**
 * Strict allowlist filters applied on-device to read-only root command outputs before anything enters the report.
 * Every filter extracts ONLY known structural/hardware fields and never forwards arbitrary lines that could hold
 * personal app names, accounts, notifications, Bluetooth/USB device names, TV names, serials, or addresses.
 */
object RootFilters {
    /** Exact whole-name allowlist of known built-in input devices (from the real Duo report + standard QTI built-ins). */
    val KNOWN_BUILTIN_INPUTS: Set<String> = setOf(
        "Virtual",
        "gpio-keys",
        "pmic_pwrkey",
        "pmic_resin",
        "hall_switch",
        "aw-haptic-hv",
        "fts_ts",
        "fts_ts_sec",
        "kera-mtp-snd-card Headset Jack",
        "qpnp_pon",
        "uinput-fpc",
    )

    private val KNOWN_BUILTIN_DISPLAY_NAMES: Set<String> = setOf("Built-in Screen", "Overlay #1")

    private val ALLOWED_SERVICES = setOf(
        "PServerBinder", "SettingsController", "SurfaceFlinger", "display", "window", "activity",
        "activity_task", "audio", "media_projection", "deviceidle", "sensor_privacy", "statusbar",
        "input", "input_method", "power", "thermalservice", "hardware_properties",
    )
    private val ALLOWED_SERVICE_HINTS = Regex("(^|[._])(rp|retroid|moorechip|tcc|fan|dual|gamepad|mapping)([._]|$)", RegexOption.IGNORE_CASE)

    private val ALLOWED_WINDOW_PKGS = DuoReport.MAKER_APPS.toSet() + setOf("com.android.systemui", "fi.voima.duo")

    /** Keeps only safe `id` output (`uid=... gid=... context=...`). */
    fun filterId(raw: String): List<String> =
        raw.lines().map { it.trim() }.filter { it.startsWith("uid=") }.take(2).map { ReportScrub.scrub(it).take(200) }

    /** Keeps only `Enforcing` / `Permissive` / `Disabled`. */
    fun filterGetenforce(raw: String): List<String> =
        raw.lines().map { it.trim() }.filter { it in setOf("Enforcing", "Permissive", "Disabled") }.take(1)

    /** Keeps `ls -l` permission/owner/name lines for hardware sysfs folders. */
    fun filterLs(raw: String): List<String> =
        raw.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.take(80).map { ReportScrub.scrub(it).take(200) }

    /**
     * Allowlists `getevent -p` lines: device paths, exact whole-name matches from [KNOWN_BUILTIN_INPUTS]
     * (every other name becomes `"(other device, left out)"`), and KEY/ABS/SW capability hex blocks.
     */
    fun filterGetevent(raw: String): List<String> {
        val out = mutableListOf<String>()
        var inCapabilityBlock = false
        for (line in raw.lines()) {
            val t = line.trim()
            when {
                Regex("^add device \\d+: /dev/input/event\\d+$").matches(t) -> {
                    inCapabilityBlock = false
                    out += t
                }
                t.startsWith("name:") -> {
                    inCapabilityBlock = false
                    val quoted = t.removePrefix("name:").trim().trim('"')
                    if (quoted in KNOWN_BUILTIN_INPUTS) {
                        out += "  name: \"$quoted\""
                    } else {
                        out += "  name: \"(other device, left out)\""
                    }
                }
                t.startsWith("KEY (0001):") || t.startsWith("ABS (0003):") || t.startsWith("SW  (0005):") -> {
                    inCapabilityBlock = true
                    out += "  $t".take(160)
                }
                t.startsWith("events:") || t.startsWith("input props:") -> {
                    inCapabilityBlock = false
                }
                inCapabilityBlock && Regex("^[0-9a-fA-F]{4}\\s*:.*|^[0-9a-fA-F]{4}\\*?(\\s+[0-9a-fA-F]{4}\\*?)*$").matches(t) -> {
                    out += "    $t".take(160)
                }
                else -> inCapabilityBlock = false
            }
            if (out.size >= 250) break
        }
        return out
    }

    /** Allowlists `dumpsys SurfaceFlinger --display-id` lines, keeping only numeric display/port/dimension tokens. */
    fun filterSurfaceFlingerDisplayIds(raw: String): List<String> =
        raw.lines().map { it.trim() }.mapNotNull { line ->
            val m = Regex("^Display (\\d+) \\(([^)]+)\\): port=(\\d+)").find(line) ?: return@mapNotNull null
            val base = "Display ${m.groupValues[1]} (${m.groupValues[2]}): port=${m.groupValues[3]}"
            val dims = Regex("\\b\\d+x\\d+\\b").find(line)?.value
            if (dims != null) "$base $dims" else base
        }.take(12)

    /** Allowlists `service call SurfaceFlinger 1013` parcel result. */
    fun filterServiceCall(raw: String): List<String> =
        raw.lines().map { it.trim() }.filter { it.startsWith("Result: Parcel(") || it.startsWith("0x") }.take(4).map { it.take(160) }

    /**
     * Extracts ONLY safe structural fields from `dumpsys display` (display id, size, refresh rates, type, density,
     * rotation, state, flags, brightness bounds). Never keeps raw `DisplayDeviceInfo`/`mBaseDisplayInfo` lines,
     * external display names (such as a TV), or `uniqueId` values (which can contain serials or MACs).
     */
    fun filterDumpsysDisplay(raw: String): List<String> {
        val out = mutableListOf<String>()
        for (line in raw.lines()) {
            val t = line.trim()
            if (t.startsWith("Logical Display ")) {
                Regex("^Logical Display \\d+").find(t)?.value?.let { out += it }
                continue
            }
            val extracted = buildList {
                if (t.startsWith("DisplayDeviceInfo{")) {
                    val quoted = Regex("^DisplayDeviceInfo\\{\"([^\"]+)\"").find(t)?.groupValues?.get(1)
                    add("display=${if (quoted in KNOWN_BUILTIN_DISPLAY_NAMES) quoted else "(external/other)"}")
                }
                Regex("\\bm?DisplayId[= ]\\s*(\\d+)").find(t)?.let { add("displayId=${it.groupValues[1]}") }
                Regex("\\b(\\d+ x \\d+)\\b").find(t)?.let { add("size=${it.groupValues[1]}") }
                Regex("\\bdensity\\s+(\\d+)\\b").find(t)?.let { add("density=${it.groupValues[1]}") }
                Regex("\\brenderFrameRate\\s+([0-9.]+)").find(t)?.let { add("rate=${it.groupValues[1]}") }
                Regex("\\bsupportedRefreshRates\\s+(\\[[0-9.,\\s]+\\])").find(t)?.let { add("rates=${it.groupValues[1]}") }
                Regex("\\btype\\s+(INTERNAL|EXTERNAL|VIRTUAL|OVERLAY|WIFI)\\b").find(t)?.let { add("type=${it.groupValues[1]}") }
                Regex("\\bstate\\s+(ON|OFF|DOZE|DOZE_SUSPEND|UNKNOWN)\\b").find(t)?.let { add("state=${it.groupValues[1]}") }
                Regex("\\brotation\\s+(\\d+)\\b").find(t)?.let { add("rotation=${it.groupValues[1]}") }
                Regex("\\bbrightnessMinimum\\s+([0-9.]+)").find(t)?.let { add("brightMin=${it.groupValues[1]}") }
                Regex("\\bbrightnessMaximum\\s+([0-9.]+)").find(t)?.let { add("brightMax=${it.groupValues[1]}") }
                Regex("\\bbrightnessDefault\\s+([0-9.]+)").find(t)?.let { add("brightDef=${it.groupValues[1]}") }
                val flags = Regex("\\bFLAG_[A-Z0-9_]+\\b").findAll(t).map { it.value }.distinct().toList()
                if (flags.isNotEmpty()) add("flags=${flags.joinToString("|")}")
            }
            if (extracted.isNotEmpty()) {
                val joined = extracted.joinToString(", ")
                if (out.lastOrNull() != joined) out += joined
            }
            if (out.size >= 60) break
        }
        return out
    }

    /**
     * Allowlists ONLY windows belonging to `MAKER_APPS`, `com.android.systemui`, or `fi.voima.duo` from
     * `dumpsys window windows`. Strips any window title text and extracts only package/component, display id,
     * layer, type, flags, visibility, and frame rectangles.
     */
    fun filterDumpsysWindows(raw: String): List<String> {
        val out = mutableListOf<String>()
        var includeBlock = false
        for (line in raw.lines()) {
            val t = line.trim()
            if (t.startsWith("Window #")) {
                val pkg = ALLOWED_WINDOW_PKGS.firstOrNull { p ->
                    Regex("\\b${Regex.escape(p)}(/|[}:\\s])").containsMatchIn(t)
                }
                includeBlock = pkg != null
                if (includeBlock) {
                    val num = Regex("^Window #(\\d+)").find(t)?.groupValues?.get(1) ?: "?"
                    val comp = Regex("(${Regex.escape(pkg!!)}(?:/[A-Za-z0-9._$]+)?)").find(t)?.groupValues?.get(1) ?: pkg
                    out += "Window #$num $comp"
                }
                continue
            }
            if (!includeBlock) continue
            val fields = buildList {
                Regex("\\bmDisplayId=(\\d+)").find(t)?.let { add(it.value) }
                Regex("\\bmBaseLayer=(\\d+)").find(t)?.let { add(it.value) }
                Regex("\\bty=([A-Z0-9_]+)").find(t)?.let { add(it.value) }
                Regex("\\bfl=(0x[0-9a-fA-F]+|[A-Z0-9_]+(?:\\s+[A-Z0-9_]+)*)").find(t)?.let { add(it.value.take(90)) }
                Regex("\\bmViewVisibility=(0x[0-9a-fA-F]+)").find(t)?.let { add(it.value) }
                Regex("\\bisOnScreen=(true|false)").find(t)?.let { add(it.value) }
                Regex("\\bisVisible=(true|false)").find(t)?.let { add(it.value) }
                if (t.startsWith("Frames:")) {
                    Regex("frame=\\[\\d+,\\d+\\]\\[\\d+,\\d+\\]").find(t)?.let { add(it.value) }
                }
            }
            if (fields.isNotEmpty()) out += "  ${fields.joinToString(" ")}"
            if (out.size >= 100) break
        }
        return out
    }

    /** Allowlists Deep Doze state booleans/enums from `dumpsys deviceidle` (never app whitelists). */
    fun filterDumpsysDeviceIdle(raw: String): List<String> {
        val allow = Regex("^(mDeepEnabled|mLightEnabled|mState|mLightState|mForceIdle|mScreenOn|mCharging|mDeepIdleDisabled)=[A-Za-z0-9_]+$")
        return raw.lines().map { it.trim() }.filter { allow.matches(it) }.take(16)
    }

    /** Allowlists mic/camera privacy toggle state lines from `dumpsys sensor_privacy`. */
    fun filterSensorPrivacy(raw: String): List<String> {
        val allow = Regex("^(sensor|is_enabled|state_type|toggle_type|supports_profiles)=[A-Za-z0-9_]+$")
        return raw.lines().map { it.trim() }.filter { allow.matches(it) }.take(24)
    }

    /** Allowlists only Voimathor's target services and maker services from `service list`. */
    fun filterServiceList(raw: String): List<String> {
        val out = mutableListOf<String>()
        for (line in raw.lines()) {
            val t = line.trim()
            val tab = t.indexOf('\t')
            if (tab < 0) continue
            val rest = t.substring(tab + 1).trim()
            val name = rest.substringBefore(':').trim()
            val iface = rest.substringAfter(':', "").trim()
            if (name in ALLOWED_SERVICES || ALLOWED_SERVICE_HINTS.containsMatchIn(name)) {
                val safeIface = if (Regex("^\\[[A-Za-z0-9._$]*\\]$").matches(iface)) iface else "[]"
                out += "$name: $safeIface"
            }
        }
        return out.sorted().take(40)
    }

    /**
     * Extracts ONLY safe audio state/effect tokens from `dumpsys audio` (mute/safe-volume flags, known effect
     * engine names, and UUIDs). Never forwards raw lines that could hold a device, TV, or app name.
     */
    fun filterDumpsysAudio(raw: String): List<String> {
        val knownEffects = listOf("DynamicsProcessing", "Equalizer", "NXP", "Dirac", "Dolby", "LoudnessEnhancer", "BassBoost", "Virtualizer")
        val uuidRe = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        val out = linkedSetOf<String>()
        for (line in raw.lines()) {
            val t = line.trim()
            Regex("\\bmMasterMute=(true|false)").find(t)?.let { out += it.value }
            Regex("\\bSafeMediaVolume[A-Za-z0-9_]*[=:]\\s*([A-Za-z0-9_.-]+)").find(t)?.let { out += it.value }
            val matched = knownEffects.filter { t.contains(it, ignoreCase = true) }
            val uuids = uuidRe.findAll(t).map { it.value.lowercase() }.toList()
            if (matched.isNotEmpty() || uuids.isNotEmpty()) {
                val parts = buildList {
                    if (matched.isNotEmpty()) add("effects=${matched.joinToString("+")}")
                    if (uuids.isNotEmpty()) add("uuids=${uuids.joinToString(",")}")
                    Regex("\\benabled=(true|false)").find(t)?.let { add(it.value) }
                }
                out += parts.joinToString(" ")
            }
            if (out.size >= 30) break
        }
        return out.toList()
    }

    /**
     * Allowlists ONLY focus/display/pointer state lines from `dumpsys input`. Any window/app name outside
     * [ALLOWED_WINDOW_PKGS] is replaced with `"another app"`. Never echoes raw `name='...'` text.
     */
    fun filterDumpsysInput(raw: String): List<String> {
        val out = mutableListOf<String>()
        var section = "Focus"
        for (line in raw.lines()) {
            val t = line.trim()
            when {
                Regex("^FocusedDisplayId:\\s*\\d+$").matches(t) -> out += t
                Regex("^TouchMode:\\s*\\d+$").matches(t) -> out += t
                t.startsWith("FocusedApplications:") -> section = "FocusedApplication"
                t.startsWith("FocusedWindows:") -> section = "FocusedWindow"
                t.startsWith("FocusRequests:") -> section = "FocusRequest"
                t.startsWith("displayId=") || t.startsWith("FocusedWindow:") || t.startsWith("FocusedApplication:") -> {
                    val disp = Regex("displayId=(\\d+)").find(t)?.value ?: continue
                    val pkg = ALLOWED_WINDOW_PKGS.firstOrNull { p ->
                        Regex("\\b${Regex.escape(p)}(/|\\s|'|[}])").containsMatchIn(t)
                    } ?: "another app"
                    val label = when {
                        t.startsWith("FocusedWindow:") -> "FocusedWindow"
                        t.startsWith("FocusedApplication:") -> "FocusedApplication"
                        else -> section
                    }
                    out += "$label $disp target=$pkg"
                }
            }
            if (out.size >= 24) break
        }
        return out
    }

    /**
     * Allowlists ONLY display/saturation/color/audio/soc/hardware properties from `getprop`.
     * Never allows serial numbers, device names, MACs, accounts, or arbitrary vendor user strings.
     */
    fun filterGetprop(raw: String): List<String> {
        val allowedKey = Regex(
            "^(persist\\.sys\\.sf\\.(color_saturation|native_mode)|ro\\.surface_flinger\\.[a-z0-9_.]+|vendor\\.display\\.[a-z0-9_.]+|ro\\.vendor\\.display\\.[a-z0-9_.]+|persist\\.vendor\\.audio\\.[a-z0-9_.]+|ro\\.config\\.media_vol_steps|ro\\.hardware\\.egl|ro\\.hardware\\.vulkan|ro\\.soc\\.[a-z0-9_.]+|debug\\.sf\\.enable_hwc_vds)$",
        )
        val safeVal = Regex("^[A-Za-z0-9._:/ -]{0,64}$")
        val out = mutableListOf<String>()
        for (line in raw.lines()) {
            val m = Regex("^\\[([^\\]]+)\\]:\\s*\\[([^\\]]*)\\]$").matchEntire(line.trim()) ?: continue
            val key = m.groupValues[1]
            val value = m.groupValues[2]
            if (allowedKey.matches(key) && safeVal.matches(value)) {
                out += "$key = ${ReportScrub.scrub(value)}"
            }
            if (out.size >= 40) break
        }
        return out.sorted()
    }

    /**
     * Allowlists ONLY declared actions, services, receivers and exported flags from `dumpsys package <makerPkg>`.
     * Never emits user IDs, data dirs, signatures, permissions grants, or any non-maker package.
     */
    fun filterMakerPackage(raw: String): List<String> {
        val out = mutableListOf<String>()
        val actionRe = Regex("Action:\\s*\"([A-Za-z0-9._$-]+)\"")
        val compRe = Regex("(com\\.(?:retroidpocket|rp|ro)\\.[A-Za-z0-9._$]+/[A-Za-z0-9._$]+)")
        for (line in raw.lines()) {
            val t = line.trim()
            actionRe.find(t)?.let { out += "action=${it.groupValues[1]}" }
            if (!t.startsWith("Provider{") && !t.startsWith("Permission [")) {
                compRe.find(t)?.let {
                    val exp = Regex("exported=(true|false)").find(t)?.value
                    out += listOfNotNull("component=${it.groupValues[1]}", exp).joinToString(" ")
                }
            }
            if (out.size >= 50) break
        }
        return out.distinct()
    }
}
