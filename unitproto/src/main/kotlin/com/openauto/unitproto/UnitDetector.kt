package com.openauto.unitproto

import com.openauto.unitproto.hcn.HcnProtocol

/**
 * What the detector may ask of the unit. Implemented on Android over
 * SystemProperties, PackageManager, ServiceManager and the file system; in
 * tests by [MapProbe].
 */
interface UnitProbe {
    /** The system property's value, or null when unset or blank. */
    fun prop(name: String): String?
    fun hasPackage(pkg: String): Boolean
    /** Whether a system service of that name is registered (ServiceManager.checkService). */
    fun hasService(name: String): Boolean
    /** Whether a framework class of that name loads (a vendor API baked into the ROM). */
    fun hasClass(name: String): Boolean
    fun exists(path: String): Boolean
    /** The real Android version: most of these units lie in Build.VERSION.RELEASE, never in the SDK level. */
    val sdkInt: Int
    val brand: String
    val device: String
    val model: String
    /** Build.DISPLAY, the firmware's own version string. */
    val display: String
}

/** A probe answering from maps, for tests and the fake-firmware app. */
data class MapProbe(
    val props: Map<String, String> = emptyMap(),
    val packages: Set<String> = emptySet(),
    val services: Set<String> = emptySet(),
    val classes: Set<String> = emptySet(),
    val files: Set<String> = emptySet(),
    override val sdkInt: Int = 29,
    override val brand: String = "",
    override val device: String = "",
    override val model: String = "",
    override val display: String = ""
) : UnitProbe {
    override fun prop(name: String): String? = props[name]?.takeIf { it.isNotBlank() }
    override fun hasPackage(pkg: String): Boolean = pkg in packages
    override fun hasService(name: String): Boolean = name in services
    override fun hasClass(name: String): Boolean = name in classes
    override fun exists(path: String): Boolean = path in files
}

/** One thing found on the unit that points at a family: a property, a package, a binder, a class, a file, a build field. */
data class Evidence(val kind: String, val name: String, val value: String, val strong: Boolean) {
    override fun toString(): String = "$kind $name=$value"
}

/** The detector's answer: the family, how sure ([score]), what it saw, and what else came close. */
data class Detection(
    val family: UnitFamily,
    val score: Int,
    val evidence: List<Evidence>,
    val runnersUp: Map<UnitFamily, Int> = emptyMap(),
    /** Set when the answer came from the debug override property, not from the unit. */
    val overridden: Boolean = false
)

/**
 * Names the firmware family a unit runs. Each family has rules: a strong one
 * (worth [STRONG] points) decides alone, weak ones ([WEAK]) only add to it:
 * a family wins on at least one strong rule, never on weak ones alone (a
 * chipset and a property half the market has named plain devices). Where two
 * clues that are weak apart are the firmware's own together, the pair is a
 * strong rule. The highest score wins, ties going to the family listed
 * first; a unit with a strong rule for no family is [UnitFamily.GENERIC].
 *
 * The rules come from the community's reverse engineering of each firmware
 * (docs/unit-platforms.md), so a unit may well match none of them: that is
 * what the Settings override is for.
 */
object UnitDetector {
    /** In debug builds the emulator harness names the family here (persist.*, survives reboots). */
    const val OVERRIDE_PROP = "persist.dashwheel.family"

    const val STRONG = 2
    const val WEAK = 1
    const val NEEDED = 2

    private class Rule(val kind: String, val name: String, val strong: Boolean, val find: (UnitProbe) -> String?)

    private fun prop(name: String, strong: Boolean) = Rule("prop", name, strong) { it.prop(name) }
    private fun propIn(name: String, values: Set<String>, strong: Boolean) =
        Rule("prop", name, strong) { p -> p.prop(name)?.takeIf { v -> values.any { it.equals(v, ignoreCase = true) } } }
    private fun propLike(name: String, pattern: Regex, strong: Boolean) =
        Rule("prop", name, strong) { p -> p.prop(name)?.takeIf { pattern.containsMatchIn(it) } }
    private fun pkg(name: String, strong: Boolean) = Rule("pkg", name, strong) { if (it.hasPackage(name)) "present" else null }
    private fun file(path: String, strong: Boolean) = Rule("file", path, strong) { if (it.exists(path)) "present" else null }

    private val TS_BUILD = Regex("^TS\\d+\\.")
    private val SUN = Regex("^sun(8i|50i|\\d)", RegexOption.IGNORE_CASE)
    private val MTC_BOARDS = setOf("rk3188", "rk3368", "rk3399", "px30", "px3", "px5", "px6")

    /** The families in the order ties are broken, each with its rules. */
    private val RULES: List<Pair<UnitFamily, List<Rule>>> = listOf(
        UnitFamily.CHOICEWAY to listOf(
            pkg("com.szchoiceway.eventcenter", strong = true),
            pkg("com.choiceway.eventcenter", strong = true),
            pkg("com.szchoiceway.canbus2", strong = true),
            pkg("com.szchoiceway.customerui", strong = false)
        ),
        UnitFamily.QF to listOf(
            prop("sys.qf.is.acc.on", strong = true),
            prop("persist.sys.qf.launcher", strong = true),
            pkg("com.qf.framework", strong = true),
            prop("ro.qf.platform", strong = false),
            Rule("binder", "mcu_service+util_service", strong = false) { p ->
                if (p.hasService("mcu_service") && p.hasService("util_service")) "present" else null
            },
            Rule("build", "brand/device", strong = false) { p ->
                if (p.brand.equals("ROCO", true) && p.device.equals("K706", true)) "ROCO K706" else null
            }
        ),
        UnitFamily.FYT to listOf(
            prop("ro.fyt.platform", strong = true),
            prop("ro.fyt.uiid", strong = true),
            prop("ro.build.fytmanufacturer", strong = true),
            prop("ro.build.fytid", strong = true),
            pkg("com.syu.ms", strong = true),
            prop("sys.carlink.type", strong = false),
            pkg("com.syu.canbus", strong = false),
            file("/oem/app", strong = false)
        ),
        UnitFamily.MTC to listOf(
            Rule("class", "android.microntek.CarManager+carservice", strong = true) { p ->
                if (p.hasClass("android.microntek.CarManager") && p.hasService("carservice")) "present" else null
            },
            file("/system/priv-app/MTCManager", strong = true),
            file("/system/priv-app/HCTManagerService", strong = true),
            propIn("ro.board.platform", MTC_BOARDS, strong = false),
            Rule("class", "android.microntek.CarManager", strong = false) { p ->
                if (p.hasClass("android.microntek.CarManager")) "present" else null
            },
            // Microntek's class in the framework of one of its boards: the firmware's own pair.
            Rule("class", "android.microntek.CarManager+board", strong = true) { p ->
                p.prop("ro.board.platform")?.takeIf { b -> p.hasClass("android.microntek.CarManager") && MTC_BOARDS.any { it.equals(b, true) } }
            }
        ),
        UnitFamily.HCN to listOf(
            pkg(HcnProtocol.PACKAGE_CAN, strong = true),
            pkg(HcnProtocol.PACKAGE_RADIO, strong = true),
            pkg(HcnProtocol.PACKAGE_BT, strong = true),
            prop(HcnProtocol.PROP_PORT, strong = false)
        ),
        UnitFamily.TOPWAY to listOf(
            pkg("com.tw.car", strong = true),
            pkg("com.tw.carchoose", strong = true),
            pkg("com.tw.carapps", strong = true),
            pkg("com.tv.carinfoservice", strong = true),
            // The car info service com.tw.car binds (its CarService.Bind).
            pkg("com.tw.carinfoservice", strong = true),
            Rule("build", "model", strong = false) { p -> p.model.takeIf { it.equals("ums512_1h10_Natv", true) } },
            Rule("build", "display", strong = false) { p -> p.display.takeIf { TS_BUILD.containsMatchIn(it) } },
            // The TS build string on Topway's own board name: the pair names it where its packages are hidden.
            Rule("build", "model+display", strong = true) { p ->
                p.display.takeIf { TS_BUILD.containsMatchIn(it) && p.model.equals("ums512_1h10_Natv", true) }
            },
            pkg("com.zjinnova.zlink", strong = false)
        ),
        UnitFamily.REGLINK to listOf(
            pkg("com.reglink.services", strong = true),
            pkg("com.reglink.launcher4", strong = true),
            file("/system/etc/reglink_autorun_whitelist.txt", strong = true),
            propIn("ro.board.platform", setOf("mt6580", "mt8127", "mt6765", "mt6761"), strong = false),
            prop("persist.duraspeed.support", strong = false)
        ),
        UnitFamily.NWD to listOf(
            prop("persist.nwd.launcher.default", strong = true),
            prop("ro.nwd.start.launcher.by.fw", strong = true)
        ),
        UnitFamily.ALLWINNER to listOf(
            // The family is the chipset: its board name is its strong rule.
            propLike("ro.board.platform", SUN, strong = true),
            propLike("ro.hardware", SUN, strong = false),
            propLike("ro.product.board", Regex("allwinner", RegexOption.IGNORE_CASE), strong = false)
        )
    )

    /**
     * The family [p] runs. [debugOverride] is the value of [OVERRIDE_PROP], passed
     * only by debug builds: a family named there is the answer, whatever the unit.
     */
    fun detect(p: UnitProbe, debugOverride: String? = null): Detection {
        UnitFamily.parse(debugOverride)?.takeIf { it != UnitFamily.UNKNOWN }?.let {
            return Detection(it, STRONG, listOf(Evidence("override", OVERRIDE_PROP, it.name, strong = true)), overridden = true)
        }
        val found = RULES.map { (family, rules) -> family to evidence(rules, p) }
        val scores = found.associate { (family, ev) -> family to score(ev) }
        // Only a family holding a strong rule can win: two weak clues of one family no longer outvote, or tie, another's strong one.
        val able = found.filter { (family, ev) -> scores.getValue(family) >= NEEDED && ev.any { it.strong } }
        val top = able.maxOfOrNull { scores.getValue(it.first) } ?: 0
        val best = able.firstOrNull { scores.getValue(it.first) == top }
        val others = scores.filter { it.value > 0 && it.key != best?.first }
        return if (best == null) Detection(UnitFamily.GENERIC, 0, found.flatMap { it.second }, others)
        else Detection(best.first, top, best.second, others)
    }

    /** What on [p] points at [family], strongest first. */
    fun evidenceFor(family: UnitFamily, p: UnitProbe): List<Evidence> =
        RULES.firstOrNull { it.first == family }?.let { evidence(it.second, p) }.orEmpty()

    private fun evidence(rules: List<Rule>, p: UnitProbe): List<Evidence> =
        rules.mapNotNull { r -> runCatching { r.find(p) }.getOrNull()?.let { Evidence(r.kind, r.name, it, r.strong) } }
            .sortedByDescending { it.strong }

    private fun score(ev: List<Evidence>): Int = ev.sumOf { if (it.strong) STRONG else WEAK }
}
