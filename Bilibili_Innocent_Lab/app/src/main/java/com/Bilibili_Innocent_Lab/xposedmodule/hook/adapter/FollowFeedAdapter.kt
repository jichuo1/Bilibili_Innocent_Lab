package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.graphics.Canvas
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.follow.FollowFeedHostAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 只保存成员描述；读取时仍须用当前宿主 ClassLoader 验证全部必需契约。 */
data class FollowFeedPoints(
    val painterOwnerClass: String,
    val painterMethod: String,
    val moduleClass: String,
    val itemClass: String,
    val homeDecorationClass: String,
    val modelFamily: String,
    val personalDecorationClass: String? = null,
    val personalSeparatorClass: String? = null,
    val headerMethod: String? = null
) {
    fun toJson() = JSONObject().apply {
        put("painter_owner", painterOwnerClass); put("painter_method", painterMethod)
        put("module", moduleClass); put("item", itemClass)
        put("home_decoration", homeDecorationClass); put("model_family", modelFamily)
        personalDecorationClass?.let { put("personal_decoration", it) }
        personalSeparatorClass?.let { put("personal_separator", it) }
        headerMethod?.let { put("header", it) }
    }

    companion object {
        fun fromJson(value: JSONObject): FollowFeedPoints? = runCatching {
            FollowFeedPoints(value.getString("painter_owner"), value.getString("painter_method"),
                value.getString("module"), value.getString("item"), value.getString("home_decoration"),
                value.getString("model_family"), value.optString("personal_decoration").takeIf(String::isNotEmpty),
                value.optString("personal_separator").takeIf(String::isNotEmpty),
                value.optString("header").takeIf(String::isNotEmpty)).takeIf {
                listOf(it.painterOwnerClass, it.painterMethod, it.moduleClass, it.itemClass,
                    it.homeDecorationClass).all(String::isNotEmpty) && it.modelFamily in setOf("legacy", "current")
            }
        }.getOrNull()
    }
}

/** 常规定位只读取已核对家族，DEX 后备只接收由方法体语义查询得到的唯一 owner。 */
internal object FollowFeedAdapter {
    val queries = setOf(DexAssistQuery.FOLLOW_FEED_STYLE, DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS)

    fun needsQuery(loader: ClassLoader, cached: FollowFeedPoints?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && !ready(loader, direct(loader)) && !ready(loader, resolve(loader, cached)?.points)

    private fun ready(loader: ClassLoader, points: FollowFeedPoints?): Boolean = points != null &&
        (points.personalDecorationClass != null && points.personalSeparatorClass != null ||
            Lookup.classOrNull(loader, PERSONAL_PAGE) == null)

    fun locate(loader: ClassLoader, session: com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession?,
               enabled: Boolean, cached: FollowFeedPoints?, planned: Boolean): FollowFeedPoints? {
        if (!enabled) return cached
        val direct = direct(loader)
        if (ready(loader, direct)) return direct
        val restored = resolve(loader, cached)?.points
        if (ready(loader, restored)) return restored
        val fallback = direct ?: restored
        if (!planned) return fallback
        val style = session?.result(DexAssistQuery.FOLLOW_FEED_STYLE)
            as? com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult.Candidates
        val constructors = session?.result(DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS)
            as? com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult.Candidates
        return assisted(loader, style?.methods.orEmpty(), discovered(constructors)) ?: fallback
    }

    /** DEX 构造边发现的装饰类，按构造来源 Fragment 分组；角色最终由 fromOwner 的形状验真决定。 */
    internal data class DiscoveredDecorations(val home: Set<Class<*>> = emptySet(), val personalPage: Set<Class<*>> = emptySet())

    internal fun discovered(constructors: com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult.Candidates?): DiscoveredDecorations {
        if (constructors == null || constructors.methods.size > 32) return DiscoveredDecorations()
        val home = linkedSetOf<Class<*>>()
        val personalPage = linkedSetOf<Class<*>>()
        for ((caller, constructed) in constructors.relatedClasses) {
            when (caller.declaringClass.name) {
                FRAGMENT, HOME_PAGE -> home += constructed
                PERSONAL_PAGE -> personalPage += constructed
            }
        }
        return DiscoveredDecorations(home, personalPage)
    }

    const val DIAGNOSTIC = "dex.assist.follow_feed_style"
    const val DECORATION_SOURCE = "DynamicVideoCardDecoration.kt"
    const val OFFSETS_MARK = " getItemOffsets: "
    const val FRAGMENT = "com.bilibili.bplus.followinglist.home.mediator.MediatorFragment"
    private const val RECYCLER = "androidx.recyclerview.widget.RecyclerView"
    private const val DECORATION = "$RECYCLER\$ItemDecoration"
    private const val STATE = "$RECYCLER\$State"
    private const val HOME = "com.bilibili.bplus.followinglist.home."
    internal const val HOME_PAGE = HOME + "DynamicHomeTabFragment"
    private const val PERSONAL = "com.bilibili.bplus.followinglist.quick.consume."
    private const val OPUS = "com.bilibili.bplus.followinglist.opus."
    private const val OPUS_PAGE = "com.bilibili.bplus.followinglist.page.opus.OpusDetailFragment"
    internal const val PERSONAL_PAGE = PERSONAL + "VideoQuickConsumeFragment"
    private const val CURRENT_PAINTER = "rU.d"
    private data class DecorationProfile(val home: String, val personal: String, val separator: String, val opus: String)
    // 9.18 同一个 sU.d 下叶子逐构建重排。9180300 的 opus.t 也继承 painter，但不是此处的图文装饰器。
    // 9.19 扁平化叶子包名；首页和个人页 Fragment 的真实构造调用及完整绘制 ABI 仍可复核。
    private val decorationProfiles = mapOf(
        "sU.d" to listOf(
            DecorationProfile(HOME + "U", PERSONAL + "E", PERSONAL + "U", OPUS + "p"),
            DecorationProfile(HOME + "Y", PERSONAL + "G", PERSONAL + "U", OPUS + "o"),
            DecorationProfile(HOME + "b0", PERSONAL + "H", PERSONAL + "W", OPUS + "r")
        ),
        "ey80" to listOf(DecorationProfile("w1o0", "sov1", "nuh2", "nnl1"))
    )
    private val painterOwners = decorationProfiles.keys + listOf(CURRENT_PAINTER, "mU.d", "gv1.c", "iU.d")
    // 9.17.0(9170300)：rU.d 与 CS.I / CS.J 的成员和 9170100 逐项一致，只有子类被重新排名：
    //   home.a0 → X，quick.F → D，quick.T → P；本地归属字段在 CS.I 上由 b 前移为 a。
    // 9.17.0(9170100)：rU.d + home.a0 / quick.F / quick.T，CS.I.b / CS.J.j,n 的归属语义已核。
    // 9.16.0：mU.d + home.U / quick.I / quick.W；模型和父类仍须完整复核。
    // z0 是旧家族，T/Q 是双 9.15.0 的 home 装饰器，不跨页面拼接。
    // 同一个 rU.d 下新旧名称并存时，仍要求直接继承 rU.d；父类不符的同名类不会进入结果。
    private val homeDecorations = listOf(HOME + "U", HOME + "z0", HOME + "T", HOME + "Q")
    private val personalDecorations = listOf(PERSONAL + "D", PERSONAL + "I", PERSONAL + "F", PERSONAL + "E")
    private val personalSeparators = listOf(PERSONAL + "W", PERSONAL + "y0", PERSONAL + "U", PERSONAL + "S")
    private val currentHomeDecorations = listOf(HOME + "X", HOME + "a0")
    private val currentSeparators = listOf(PERSONAL + "P", PERSONAL + "T")

    private fun profile(painter: String, home: String): DecorationProfile? =
        decorationProfiles[painter]?.singleOrNull { it.home == home }

    private fun homeCandidates(painter: String): List<String> =
        decorationProfiles[painter]?.map { it.home }
            ?: if (painter == CURRENT_PAINTER) currentHomeDecorations + homeDecorations else homeDecorations

    private fun personalCandidates(profile: DecorationProfile?): List<String> =
        profile?.let { listOf(it.personal) } ?: personalDecorations

    private fun separatorCandidates(painter: String, profile: DecorationProfile?): List<String> =
        profile?.let { listOf(it.separator) }
            ?: if (painter == CURRENT_PAINTER) currentSeparators + personalSeparators else personalSeparators

    internal fun opusDecorationCandidates(points: FollowFeedPoints): List<String> =
        profile(points.painterOwnerClass, points.homeDecorationClass)?.let { listOf(it.opus) }
            ?: listOf(OPUS + "p", OPUS + "t", OPUS + "k")

    // 9.19–9.23 图文页装饰器为 painter 的二级子类（经中间基类间接继承）并由 OpusDetailFragment 持为实例字段。
    internal fun heldOpusDecorations(loader: ClassLoader, painter: Class<*>): List<Class<*>> {
        val page = Lookup.classOrNull(loader, OPUS_PAGE) ?: return emptyList()
        return Lookup.declaredFields(page) {
            !it.isSynthetic && !Modifier.isStatic(it.modifiers) &&
                it.type != painter && painter.isAssignableFrom(it.type)
        }.map { it.type }.distinct()
    }

    data class Resolved(val points: FollowFeedPoints, val host: FollowFeedHostAccess, val paint: Method,
        val homeDecoration: Class<*>, val personalDecoration: Class<*>?, val separator: Method?, val header: Method?)

    fun direct(loader: ClassLoader): FollowFeedPoints? = painterOwners.mapNotNull {
        Lookup.classOrNull(loader, it)?.let { owner -> fromOwner(loader, owner) }
    }.distinct().singleOrNull()

    fun assisted(loader: ClassLoader, candidates: Collection<Method>): FollowFeedPoints? =
        assisted(loader, candidates, DiscoveredDecorations())

    internal fun assisted(loader: ClassLoader, candidates: Collection<Method>, discovered: DiscoveredDecorations): FollowFeedPoints? {
        if (candidates.size > 32) return null
        val recycler = Lookup.classOrNull(loader, RECYCLER) ?: return null
        val state = Lookup.classOrNull(loader, STATE) ?: return null
        val owners = candidates.filter {
            !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) && it.returnType == Void.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(android.graphics.Rect::class.java, View::class.java, recycler, state))
        }.map(Method::getDeclaringClass).distinct()
        val owner = owners.singleOrNull() ?: return null
        return fromOwner(loader, owner, discovered)
    }

    fun resolve(loader: ClassLoader, points: FollowFeedPoints?): Resolved? = points?.let { cached -> runCatching {
        val recycler = Lookup.classOrNull(loader, RECYCLER) ?: return@runCatching null
        val owner = Lookup.classOrNull(loader, cached.painterOwnerClass) ?: return@runCatching null
        val module = Lookup.classOrNull(loader, cached.moduleClass) ?: return@runCatching null
        val item = Lookup.classOrNull(loader, cached.itemClass) ?: return@runCatching null
        if (owner.superclass?.name != DECORATION) return@runCatching null
        val host = FollowFeedHostAccess.resolve(module, item, cached.modelFamily) ?: return@runCatching null
        val paint = Lookup.declaredMethods(owner, true) {
            it.name == cached.painterMethod && paintAbi(it, recycler, module)
        }.singleOrNull() ?: return@runCatching null
        // 缓存恢复只认形状：home/personal 必须是已验 painter 的直接子类，separator 必须过 onDrawOver 形状；
        // 类名列表只用于首次发现，逐构建改名的根包类不能靠名单复验。
        val home = Lookup.classOrNull(loader, cached.homeDecorationClass)?.takeIf {
            it.superclass == owner
        } ?: return@runCatching null
        val profile = profile(owner.name, home.name)
        val personalNames = personalCandidates(profile)
        val personal = cached.personalDecorationClass?.let { Lookup.classOrNull(loader, it) }
            ?.takeIf { it.superclass == owner ||
                it == owner && legacyPersonal(loader, owner) != null }
            ?: personal(loader, owner, personalNames)
            ?: heldPainterTypes(Lookup.classOrNull(loader, PERSONAL_PAGE), owner).singleOrNull()
        val separatorNames = separatorCandidates(owner.name, profile)
        val separator = cached.personalSeparatorClass?.let { separator(loader, it) }
            ?: separatorNames.mapNotNull { separator(loader, it) }.singleOrNull()
        val header = cached.headerMethod?.let { name -> header(loader)?.takeIf { it.name == name } }
        // 旧缓存的首页入口有效，不代表当时缺失的 UP 主页描述可以永久跳过。
        val refreshed = cached.copy(personalDecorationClass = personal?.name,
            personalSeparatorClass = separator?.declaringClass?.name)
        Resolved(refreshed, host, paint, home, personal, separator, header)
    }.getOrNull() }

    private fun fromOwner(loader: ClassLoader, owner: Class<*>): FollowFeedPoints? =
        fromOwner(loader, owner, DiscoveredDecorations())

    internal fun fromOwner(loader: ClassLoader, owner: Class<*>, discovered: DiscoveredDecorations): FollowFeedPoints? = runCatching {
        if (owner.superclass?.name != DECORATION) return@runCatching null
        val recycler = Lookup.classOrNull(loader, RECYCLER) ?: return@runCatching null
        val paints = Lookup.declaredMethods(owner, true) { method ->
            val p = method.parameterTypes
            p.size == 4 && p[0] == Canvas::class.java && p[1] == recycler && p[2] == View::class.java &&
                !p[3].isPrimitive && paintAbi(method, recycler, p[3])
        }.mapNotNull { method ->
            val module = method.parameterTypes[3]
            val itemCandidates = Lookup.declaredMethods(module, true) {
                !Modifier.isStatic(it.modifiers) && !it.isBridge && !it.isSynthetic &&
                    it.parameterCount == 0 && !it.returnType.isPrimitive
            }
            val namedItem = itemCandidates.singleOrNull { it.name == "M" }?.returnType
            val resolved = if (namedItem != null) {
                listOf("legacy", "current").singleOrNull { FollowFeedHostAccess.resolve(module, namedItem, it) != null }
                    ?.let { family -> namedItem to family }
            } else {
                itemCandidates.map { it.returnType }.distinct().mapNotNull { candidate ->
                    listOf("legacy", "current").singleOrNull { FollowFeedHostAccess.resolve(module, candidate, it) != null }
                        ?.let { family -> candidate to family }
                }.singleOrNull()
            }
            resolved?.let { (item, family) -> Triple(method, item, family) }
        }
        val (paint, item, family) = paints.singleOrNull() ?: return@runCatching null
        val homeNames = homeCandidates(owner.name)
        val home = (homeNames.mapNotNull { Lookup.classOrNull(loader, it) } + discovered.home)
            .distinct().filter { it.superclass == owner }
            .ifEmpty { heldPainterTypes(Lookup.classOrNull(loader, HOME_PAGE), owner) }
            .singleOrNull() ?: return@runCatching null
        val profile = profile(owner.name, home.name)
        // DEX 构造边发现的个人页装饰与名表候选合并后仍须全局唯一，不跨来源拼接。
        val discoveredPersonal = discovered.personalPage.filter { it.superclass == owner }
        val personal = (listOfNotNull(personal(loader, owner, personalCandidates(profile))) + discoveredPersonal)
            .distinct().ifEmpty { heldPainterTypes(Lookup.classOrNull(loader, PERSONAL_PAGE), owner) }.singleOrNull()
        // T also names an older decoration. Admit the new role only for
        // the exact painter generation verified with its actual personal-page consumer.
        val separatorNames = separatorCandidates(owner.name, profile)
        val discoveredSeparators = discovered.personalPage.mapNotNull { separator(loader, it.name) }
        val separator = (separatorNames.mapNotNull { separator(loader, it) } + discoveredSeparators)
            .distinct().singleOrNull()
        FollowFeedPoints(owner.name, paint.name, paint.parameterTypes[3].name, item.name, home.name, family,
            personal?.name, separator?.declaringClass?.name, header(loader)?.name)
    }.getOrNull()

    // Newer pages create the decoration in their constructor and keep it until onViewCreated.
    // Limit discovery to fields declared on that page and children of the verified painter.
    internal fun heldPainterTypes(page: Class<*>?, painter: Class<*>): List<Class<*>> {
        if (page == null) return emptyList()
        return Lookup.declaredFields(page) {
            !it.isSynthetic && !Modifier.isStatic(it.modifiers) && it.type.superclass == painter
        }.map { it.type }.distinct()
    }

    private fun personal(loader: ClassLoader, owner: Class<*>, candidates: List<String>): Class<*>? =
        (candidates.mapNotNull { Lookup.classOrNull(loader, it) }.filter { it.superclass == owner } +
            listOfNotNull(legacyPersonal(loader, owner))).distinct().singleOrNull()

    private fun legacyPersonal(loader: ClassLoader, owner: Class<*>): Class<*>? {
        // 已读 9.14 的 Fragment 构造和 addItemDecoration：直接持有 gv1.c，不存在 F/E 子类。
        // 仅接受这对已核名称、唯一同类型字段和专用回调，不放宽其它页面的装饰器匹配。
        if (owner.name != "gv1.c" || Lookup.classOrNull(loader, PERSONAL_PAGE + "\$cardBgPainter\$1") == null) return null
        val page = Lookup.classOrNull(loader, PERSONAL_PAGE) ?: return null
        return owner.takeIf { Lookup.declaredFields(page) {
            !Modifier.isStatic(it.modifiers) && it.type == owner
        }.size == 1 }
    }

    private fun paintAbi(method: Method, recycler: Class<*>, module: Class<*>) =
        !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) && !method.isBridge &&
            !method.isSynthetic && method.returnType == Void.TYPE &&
            method.parameterTypes.contentEquals(arrayOf(Canvas::class.java, recycler, View::class.java, module))

    private fun header(loader: ClassLoader): Method? = Lookup.classOrNull(loader, FRAGMENT)?.let { owner ->
        Lookup.declaredMethods(owner, true) { !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
            it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType!!)) &&
            it.returnType == Boolean::class.javaPrimitiveType }.singleOrNull()
    }

    private fun separator(loader: ClassLoader, name: String): Method? {
        val owner = Lookup.classOrNull(loader, name) ?: return null
        if (owner.superclass?.name != DECORATION) return null
        val recycler = Lookup.classOrNull(loader, RECYCLER) ?: return null
        val state = Lookup.classOrNull(loader, STATE) ?: return null
        return Lookup.declaredMethods(owner, true) { it.name == "onDrawOver" && !Modifier.isStatic(it.modifiers) &&
            !Modifier.isAbstract(it.modifiers) && it.returnType == Void.TYPE &&
            it.parameterTypes.contentEquals(arrayOf(Canvas::class.java, recycler, state)) }.singleOrNull()
    }
}
