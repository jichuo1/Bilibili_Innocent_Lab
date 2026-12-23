// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import io.github.jichuo1.meguviz.android.extensions.toast
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Let a guest favorite a video from the favorite star on the video page, into the local library.
 *
 * Tapping the star runs the host's shared login gate, which opens the login screen through the legacy router:
 * `Router.global().with(context).with("key_prompt_scene", ...).with("extend", json).open("activity://main/login/")`. The scene
 * of the star is `player.ugc-video-detail.user-action.fav.click` and `extend` is `{"oid":"<aid>","sid":"<id>"}`. The gate
 * itself (`bt1.o.a`) is inlined by R8 into its callers, so it cannot be hooked; `RouterProxy.open` can, and it is a public,
 * unobfuscated class whose `open(String)`, `open(Uri)`, `getMExtras` and `getMContext` exist with one shape on all 38 builds.
 *
 * For a guest the login request that comes from the favorite star is withheld and the video is toggled in the local
 * favorites instead. Anything else, and any star tap whose video metadata the local library does not know yet, keeps the
 * host's own behavior (the login screen), so a tap is never swallowed without an effect.
 *
 * The host star reads "is this video favorited" from a per-aid cache that the host's own success path writes with
 * `static void c(long aid, boolean favorited)` on an obfuscated class. That class is derived from the name-preserving
 * coroutine class `FavorRepository$favor$1` (its constructor takes the cache class first) and the writer is the single public
 * static `void(long, boolean)` on it, so a tap repaints the star from the toggle result: added turns it on, a second tap
 * turns it off. When the writer cannot be located the guest gets a "saved" toast instead, since nothing else shows the tap
 * worked. For a recognised video-page click, the default folder is toggled and the host's snackbar opens the folder picker;
 * a recognised long-press opens that picker without first changing the library. An unknown event keeps the earlier picker
 * behavior. The host's own picker ([HostDialog], [GuestHostFavoriteDialog]) writes through the local favorite protocol;
 * the module's [FolderPicker] is the fallback when it cannot be shown. The favorite count moves too when the
 * host's page repository for the video can be reached ([PageFavoriteSource]): its own favorite method then changes the count,
 * writes the star cache and sends the bus message, so the cache writer above is only the fallback.
 * Status keys, kept apart because the channel keeps only the first value per key: `guest_video_favorite` is the install
 * report, `_state` says whether the star writer was located, `_page` says whether the page repository was recognised,
 * `_applied` says a tap was taken over, `_host_dialog` says the host picker was found, `_host_picker` says it was shown,
 * `_picker` says the module's folder picker was shown, `_saved` says the local write committed,
 * `_counted` says the page repository took the new state, `_repainted` says the star writer ran, and `_failed` says the
 * write did not commit.
 *
 * Verified on 9.16.1 (module picker: the star turns pink on the first tap and grey on the second) and 9.0.0 (host picker:
 * ticking, unticking, a new folder and its watch-later row).
 */
internal class GuestVideoFavoriteHooks(
    private val store: FavoriteStore,
    private val isGuest: () -> Boolean,
    private val proxyClass: String = PROXY,
    /** Reads (scene, extend) from the proxy's extras bundle; replaceable because the Android Bundle is a stub in JVM tests. */
    private val readExtras: (Bundle?) -> Pair<String?, String?> = { it?.getString(SCENE_KEY) to it?.getString(EXTEND_KEY) },
    /** Locates the host's favorite-state writer; replaceable because the test fixtures have no such class. */
    private val locateState: (ClassLoader) -> StateWriter? = ::locateStateWriter,
    private val notify: (Context?, Boolean) -> Unit = { context, saved ->
        if (context != null) {
            val strings = GuestLibraryStrings.resolve(context)
            context.toast(if (saved) strings.saved else strings.failure)
        }
    },
    /** Asks which folders to save into; null (or a picker that cannot show) means the video goes to the default folder. */
    private val picker: FolderPicker? = null,
    /** The BLRouter classes the Story player's login request goes through; replaceable because the fixtures have other names. */
    private val routerNames: RouterNames = RouterNames(),
    /** Where the Story player's star gets its video from; null means the Story star is not handled. */
    private val storyStar: StoryStarSource? = null,
    /** The host's page repository, which moves the favorite count with the star; null means only the star cache is written. */
    private val pageFavorite: PageFavoriteSource? = null,
    /** The host's own folder picker, preferred over [picker] where this build has it; null means the module's picker only. */
    private val hostDialog: HostDialog? = null,
    /** Identifies the host's separate click and long-press events, without changing their login gate. */
    private val interactionSource: InteractionSource? = null,
    /** Reuses the host's own success snackbar and cancel toast for one-click favorites. */
    private val hostSnackbar: HostSnackbar? = null,
    private val notifyRemoved: (Context?) -> Unit = { context ->
        if (context != null) context.toast(GuestLibraryStrings.resolve(context).favoriteRemoved)
    },
    /** Whether a call stack belongs to the Story player's favorite star; replaceable for the same reason. */
    private val isStoryStar: (Array<StackTraceElement>) -> Boolean = ::fromStoryFavoriteWidget
) {
    /** Class names of the router pieces the Story player's star login request is built from. */
    internal data class RouterNames(
        val router: String = "com.bilibili.lib.blrouter.BLRouter",
        val request: String = "com.bilibili.lib.blrouter.RouteRequest",
        val response: String = "com.bilibili.lib.blrouter.RouteResponse",
        val code: String = "com.bilibili.lib.blrouter.RouteResponse\$Code",
        val fragment: String = "androidx.fragment.app.Fragment"
    )

    /** The video behind the Story star that was just tapped, plus a callback that keeps the Story item's own star state in step. */
    internal class StoryTap(val context: Context?, val video: LocalVirtualLibrary.Video, val markFavorite: (Boolean) -> Unit)

    internal interface StoryStarSource {
        /** Installs whatever the source needs from the host; false when this build does not have it. */
        fun install(env: HookEnvironment, loader: ClassLoader): Boolean
        /** The tap that is happening now, or null when the video behind it cannot be told. */
        fun tapped(): StoryTap?
        /** True only while the host is synchronously handling a long press on its Story favorite widget. */
        fun isLongPress(): Boolean = false
    }
    /** The host's page repository for the video on screen: it changes the favorite count and the star state together. */
    internal interface PageFavoriteSource {
        /** Finds what this build needs from the host; false when it does not have the expected shape. */
        fun install(env: HookEnvironment, loader: ClassLoader): Boolean
        /**
         * Gives the new favorite state of [aid] to the repository of that video. False when no such repository is known, so the
         * caller writes the star cache itself. [onFailed] runs when the scheduled call threw, for the same fallback.
         */
        fun apply(aid: Long, favorited: Boolean, onFailed: () -> Unit): Boolean
    }

    internal enum class Interaction { CLICK, LONG_PRESS, UNKNOWN }

    internal interface InteractionSource {
        fun install(env: HookEnvironment, loader: ClassLoader): Boolean
        fun current(): Interaction
    }

    internal interface HostSnackbar {
        fun install(env: HookEnvironment, loader: ClassLoader): Boolean
        fun showAdded(context: Context?, video: LocalVirtualLibrary.Video, story: Boolean, onModify: () -> Unit): Boolean
        fun showRemoved(context: Context?): Boolean
    }

    /** One local favorite folder and whether the video is already in it. */
    internal data class Folder(val name: String, val checked: Boolean)

    /** How the video page star state is written: a static method (9.x), or an instance method bound to the host's singleton (8.9x). */
    internal class StateWriter(private val method: Method, private val receiver: Any?) {
        fun write(aid: Long, favorited: Boolean) {
            method.invoke(receiver, aid, favorited)
        }
    }

    /**
     * The host's folder picker. It reads and writes the local library itself, through the local favorite protocol, so the
     * caller only learns when it closed and then reads the result back.
     */
    internal interface HostDialog {
        /** Finds what this build needs from the host; false when it does not have the expected shape. */
        fun install(env: HookEnvironment, loader: ClassLoader): Boolean
        /** False when it cannot be shown here (no host Activity, or the build lacks it), so the caller uses its own picker. */
        fun show(context: Context?, video: LocalVirtualLibrary.Video, favorited: Boolean, story: Boolean, onClosed: () -> Unit): Boolean
    }

    /** Shows the folder choice. Returns false when it cannot be shown, so the caller falls back to the default folder. */
    internal interface FolderPicker {
        fun show(
            context: Context?,
            folders: List<Folder>,
            onConfirm: (selected: Set<String>) -> Unit,
            onCreate: (name: String, selected: Set<String>) -> Unit
        ): Boolean
    }

    /** What this hook needs from the local library. */
    internal interface FavoriteStore {
        /** Captures the current local session so a later snackbar callback cannot act on a new session. */
        fun sessionGuard(): (() -> Boolean)? = { true }
        fun metadata(aid: Long): LocalVirtualLibrary.Video?
        fun toggle(video: LocalVirtualLibrary.Video, onSaved: (added: Boolean) -> Unit, onFailed: () -> Unit)
        /** Every local folder, with [Folder.checked] set for the ones that already hold the video. Calls back on the main thread. */
        fun folders(aid: Long, callback: (List<Folder>) -> Unit)
        /** Makes [selected] the exact set of folders holding the video; an empty set removes it everywhere. */
        fun save(video: LocalVirtualLibrary.Video, selected: Set<String>, onSaved: () -> Unit, onFailed: () -> Unit)
        fun createFolder(name: String, onCreated: () -> Unit, onFailed: () -> Unit)
    }

    fun install(env: HookEnvironment): Int = runCatching {
        val loader = requireNotNull(env.classLoader)
        val proxy = PrivacyStructuralResolver.type(loader, proxyClass)
        if (proxy == null) {
            env.reportStatus("guest_video_favorite", "absent")
            return@runCatching 0
        }
        val getExtras = PrivacyStructuralResolver.method(proxy, "getMExtras")?.takeIf { it.returnType == Bundle::class.java }
        val openString = PrivacyStructuralResolver.method(proxy, "open", String::class.java)?.takeIf { it.returnType == Void.TYPE }
        val openUri = PrivacyStructuralResolver.method(proxy, "open", Uri::class.java)?.takeIf { it.returnType == Void.TYPE }
        val getContext = PrivacyStructuralResolver.method(proxy, "getMContext")?.takeIf { Context::class.java.isAssignableFrom(it.returnType) }
        if (getExtras == null || getContext == null || (openString == null && openUri == null)) {
            env.reportStatus("guest_video_favorite", "absent")
            return@runCatching 0
        }
        val applied = AtomicBoolean(false)
        val saved = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val painted = AtomicBoolean(false)
        // The star reads "is favorited" from a per-aid cache the host writes on success; writing it is what repaints the star.
        val stateWriter = locateState(loader)
        env.reportStatus("guest_video_favorite_state", if (stateWriter != null) "installed" else "absent")
        val picked = AtomicBoolean(false)
        val counted = AtomicBoolean(false)
        // The page repository changes the count, the star cache and sends the bus message in one call, so it is preferred.
        val pageReady = pageFavorite?.let { runCatching { it.install(env, loader) }.getOrDefault(false) } == true
        if (pageFavorite != null) env.reportStatus("guest_video_favorite_page", if (pageReady) "installed" else "absent")
        val hostReady = hostDialog?.let { runCatching { it.install(env, loader) }.getOrDefault(false) } == true
        if (hostDialog != null) env.reportStatus("guest_video_favorite_host_dialog", if (hostReady) "installed" else "absent")
        val hosted = AtomicBoolean(false)
        val interactionReady = interactionSource?.let { runCatching { it.install(env, loader) }.getOrDefault(false) } == true
        if (interactionSource != null) env.reportStatus("guest_video_favorite_interaction", if (interactionReady) "installed" else "absent")
        val snackbarReady = hostSnackbar?.let { runCatching { it.install(env, loader) }.getOrDefault(false) } == true
        if (hostSnackbar != null) env.reportStatus("guest_video_favorite_snackbar", if (snackbarReady) "installed" else "absent")

        /** Repaints the star from the result, or says "saved" when there is no star writer. */
        fun paintStar(context: Context?, aid: Long, favorited: Boolean, announceFallback: Boolean = true) {
            if (stateWriter == null) { if (announceFallback) notify(context, true) }
            else runCatching { stateWriter.write(aid, favorited) }
                .onSuccess { if (painted.compareAndSet(false, true)) env.reportStatus("guest_video_favorite_repainted", "seen") }
                .onFailure { env.logError("guest_video_favorite_state", "[BIL] Favorite star state not updated: ${it.javaClass.simpleName}") }
        }

        /** The local write committed: let the page repository move the count and the star, or repaint the star alone. */
        fun onCommitted(context: Context?, aid: Long, favorited: Boolean, after: (Boolean) -> Unit = {},
                        announceFallback: Boolean = true) {
            if (saved.compareAndSet(false, true)) env.reportStatus("guest_video_favorite_saved", "seen")
            after(favorited)
            val handed = pageReady && runCatching {
                pageFavorite!!.apply(aid, favorited) { paintStar(context, aid, favorited, announceFallback) }
            }.getOrDefault(false)
            if (handed) {
                if (counted.compareAndSet(false, true)) env.reportStatus("guest_video_favorite_counted", "seen")
            } else paintStar(context, aid, favorited, announceFallback)
        }

        fun onFailure(context: Context?) {
            env.logError("guest_video_favorite_write", "[BIL] Local favorite write failed")
            if (failed.compareAndSet(false, true)) env.reportStatus("guest_video_favorite_failed", "seen")
            notify(context, false)
        }

        fun toggleDefault(context: Context?, video: LocalVirtualLibrary.Video, after: (Boolean) -> Unit,
                          feedback: ((Boolean) -> Unit)? = null) =
            store.toggle(video, { added ->
                onCommitted(context, video.aid, added, after, announceFallback = feedback == null)
                feedback?.invoke(added)
            }, { onFailure(context) })

        /** Opens the folder choice, optionally retaining the old toggle fallback for unrecognised events. */
        fun pick(context: Context?, video: LocalVirtualLibrary.Video, folders: List<Folder>, after: (Boolean) -> Unit,
                 valid: () -> Boolean, toggleOnFailure: Boolean) {
            val shown = picker?.show(context, folders,
                confirm@ { selected ->
                    if (!valid()) return@confirm
                    store.save(video, selected, { onCommitted(context, video.aid, selected.isNotEmpty(), after) }, { onFailure(context) })
                },
                create@ { name, selected ->
                    if (!valid()) return@create
                    store.createFolder(name, {
                        store.folders(video.aid) { fresh ->
                            if (valid()) pick(context, video, fresh.map { it.copy(checked = it.name in selected || it.name == name) },
                                after, valid, toggleOnFailure)
                        }
                    }, { onFailure(context) })
                }) == true
            if (shown) {
                if (picked.compareAndSet(false, true)) env.reportStatus("guest_video_favorite_picker", "seen")
            } else if (toggleOnFailure) toggleDefault(context, video, after) else onFailure(context)
        }

        /** The host's picker writes the library itself; once it closes, the star and count follow a changed state. */
        fun hostPick(context: Context?, video: LocalVirtualLibrary.Video, folders: List<Folder>, after: (Boolean) -> Unit,
                     valid: () -> Boolean, story: Boolean): Boolean {
            val before = folders.any { it.checked }
            val shown = hostDialog!!.show(context, video, before, story) {
                if (valid()) store.folders(video.aid) { now ->
                    val favorited = now.any { it.checked }
                    if (valid() && favorited != before) onCommitted(context, video.aid, favorited, after)
                }
            }
            if (shown && hosted.compareAndSet(false, true)) env.reportStatus("guest_video_favorite_host_picker", "seen")
            return shown
        }

        fun openPicker(context: Context?, video: LocalVirtualLibrary.Video, after: (Boolean) -> Unit,
                       valid: () -> Boolean, toggleOnFailure: Boolean, story: Boolean) {
            if (!valid()) return
            if (picker == null && !hostReady) {
                if (toggleOnFailure) toggleDefault(context, video, after) else onFailure(context)
            } else store.folders(video.aid) { folders ->
                if (!valid()) return@folders
                if (!(hostReady && hostPick(context, video, folders, after, valid, story))) {
                    if (picker == null) {
                        if (toggleOnFailure) toggleDefault(context, video, after) else onFailure(context)
                    } else pick(context, video, folders, after, valid, toggleOnFailure)
                }
            }
        }

        /** A recognised click toggles the default folder; long-press and the snackbar open the folder choice. */
        fun startTap(context: Context?, video: LocalVirtualLibrary.Video, after: (Boolean) -> Unit = {},
                     interaction: Interaction = Interaction.UNKNOWN, story: Boolean = false) {
            val session = store.sessionGuard() ?: return
            val valid = { session() && runCatching { isGuest() }.getOrDefault(false) }
            if (!valid()) return
            if (applied.compareAndSet(false, true)) env.reportStatus("guest_video_favorite_applied", "seen")
            if (interaction != Interaction.CLICK) {
                openPicker(context, video, after, valid, toggleOnFailure = interaction == Interaction.UNKNOWN, story = story)
                return
            }
            val contextRef = context?.let(::WeakReference)
            toggleDefault(context, video, after) { added ->
                if (valid()) {
                    if (added) {
                        val shown = snackbarReady && runCatching {
                            hostSnackbar!!.showAdded(context, video, story) {
                                val live = contextRef?.get()
                                if (live != null && valid()) openPicker(live, video, after, valid, toggleOnFailure = false, story = story)
                            }
                        }.getOrDefault(false)
                        if (shown) env.reportStatus("guest_video_favorite_snackbar_shown", "seen") else notify(context, true)
                    } else if (!(snackbarReady && runCatching { hostSnackbar!!.showRemoved(context) }.getOrDefault(false))) {
                        notifyRemoved(context)
                    }
                }
            }
        }

        var hooks = 0
        for ((method, isUri) in listOfNotNull(openString?.let { it to false }, openUri?.let { it to true })) {
            env.registrar.exact("guest.video.favorite.${if (isUri) "uri" else "string"}", proxy, method.name, *method.parameterTypes) {
                before {
                    if (!runCatching { isGuest() }.getOrDefault(false)) return@before
                    val target = instance ?: return@before
                    val route = argOrNull(0)?.toString()
                    val extras = runCatching { getExtras.invoke(target) as? Bundle }.getOrNull()
                    val context = runCatching { getContext.invoke(target) as? Context }.getOrNull()
                    val (scene, extend) = readExtras(extras)
                    val aid = favoriteAid(route, scene, extend) ?: return@before
                    val video = store.metadata(aid) ?: return@before
                    result = null
                    val interaction = if (interactionReady) runCatching { interactionSource.current() }.getOrDefault(Interaction.UNKNOWN)
                        else Interaction.UNKNOWN
                    startTap(context, video, interaction = interaction)
                }
            }
            hooks++
        }
        hooks += installStoryStar(env, loader) { tap, longPress ->
            startTap(tap.context, tap.video, tap.markFavorite, if (longPress) Interaction.LONG_PRESS else Interaction.CLICK, story = true)
        }
        env.reportStatus("guest_video_favorite", "installed")
        hooks
    }.getOrElse {
        env.logError("guest_video_favorite", "[BIL] Guest video favorite unavailable: ${it.javaClass.simpleName}")
        env.reportStatus("guest_video_favorite", "failed")
        0
    }

    /**
     * The vertical Story player has its own star, `StoryFavoriteWidget`. Its login gate goes through `BLRouter.routeTo` with a
     * bare `bilibili://login` that carries no scene and no video, so the request alone cannot say which action it was. What
     * identifies it is the call stack (the widget's click handler is on it, and the class name is kept on all 38 builds), and
     * the video comes from the widget that was tapped ([StoryStarSource]). The router call must still return a response, so the
     * hook answers `RouteResponse(OK, request)` and the login screen is never started. When the video cannot be told, the login
     * screen stays, so a tap is never swallowed without an effect.
     */
    private fun installStoryStar(env: HookEnvironment, loader: ClassLoader, tap: (StoryTap, Boolean) -> Unit): Int = runCatching {
        val source = storyStar ?: return@runCatching 0
        val router = PrivacyStructuralResolver.type(loader, routerNames.router) ?: return@runCatching 0
        val request = PrivacyStructuralResolver.type(loader, routerNames.request) ?: return@runCatching 0
        val response = PrivacyStructuralResolver.type(loader, routerNames.response) ?: return@runCatching 0
        val code = PrivacyStructuralResolver.type(loader, routerNames.code) ?: return@runCatching 0
        val routeTo = PrivacyStructuralResolver.method(router, "routeTo", request, Context::class.java) ?: return@runCatching 0
        val getTargetUri = PrivacyStructuralResolver.method(request, "getTargetUri") ?: return@runCatching 0
        val ok = code.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == "OK" } ?: return@runCatching 0
        val newResponse = Lookup.constructorOrNull(response, code, request) ?: return@runCatching 0
        if (!source.install(env, loader)) return@runCatching 0
        env.registrar.exact("guest.video.favorite.story", router, routeTo.name, *routeTo.parameterTypes) {
            before {
                if (!runCatching { isGuest() }.getOrDefault(false)) return@before
                val routeRequest = argOrNull(0) ?: return@before
                val uri = runCatching { getTargetUri.invoke(routeRequest)?.toString() }.getOrNull() ?: return@before
                if (uri.substringBefore('?').trimEnd('/') !in LOGIN_ROUTES) return@before
                val longPress = runCatching { source.isLongPress() }.getOrDefault(false)
                if (!longPress && !isStoryStar(Throwable().stackTrace)) return@before
                val tapped = runCatching { source.tapped() }.getOrNull()
                if (tapped == null) {
                    env.reportStatus("guest_video_favorite_story_unknown", "seen")
                    return@before
                }
                result = runCatching { newResponse.newInstance(ok, routeRequest) }.getOrNull() ?: return@before
                env.reportStatus("guest_video_favorite_story", "seen")
                tap(tapped, longPress)
            }
        }
        1
    }.getOrElse {
        env.logError("guest_video_favorite_story", "[BIL] Story star hook unavailable: ${it.javaClass.simpleName}")
        0
    }

    internal companion object {
        /** The Story player's favorite star widget; its name is kept (not obfuscated) on all 38 builds. */
        const val STORY_FAVORITE = "com.bilibili.video.story.action.widget.StoryFavoriteWidget"

        fun fromStoryFavoriteWidget(stack: Array<StackTraceElement>): Boolean =
            stack.any { it.className == STORY_FAVORITE || it.className.startsWith("$STORY_FAVORITE\$") }
        const val PROXY = "com.bilibili.lib.router.Router\$RouterProxy"
        /** The legacy router opens the login screen as `activity://main/login/` (seen on 9.16.1); BLRouter uses `bilibili://login`. */
        val LOGIN_ROUTES = setOf("activity://main/login", "bilibili://login")
        const val FAVORITE_SCENE_SUFFIX = ".user-action.fav.click"
        const val SCENE_KEY = "key_prompt_scene"
        const val EXTEND_KEY = "extend"

        /**
         * The aid of the video behind a favorite-star login request, or null when this request is anything else: another route,
         * another scene, or an extend payload without a positive `oid`.
         */
        fun favoriteAid(route: String?, scene: String?, extend: String?): Long? {
            if (route?.substringBefore('?')?.trimEnd('/') !in LOGIN_ROUTES) return null
            if (scene?.endsWith(FAVORITE_SCENE_SUFFIX) != true) return null
            val payload = extend?.takeIf { it.isNotBlank() } ?: return null
            return runCatching { JSONObject(payload).optString("oid").toLongOrNull() }.getOrNull()?.takeIf { it > 0 }
        }

        /** The production store: the guest library's cached view metadata and its serialized write path. */
        fun storeFor(library: GuestLibraryRuntime): FavoriteStore = object : FavoriteStore {
            override fun sessionGuard(): (() -> Boolean)? = library.currentToken()?.let { token -> { library.accepts(token) } }
            override fun metadata(aid: Long) = library.videoMetadata(aid, 0)
            override fun toggle(video: LocalVirtualLibrary.Video, onSaved: (Boolean) -> Unit, onFailed: () -> Unit) {
                // The mutation runs on the library's IO thread and the callback on another, so the result crosses threads.
                val added = AtomicBoolean(false)
                library.editCollections({ added.set(it.toggleFavorite(video)) }, { onSaved(added.get()) }, { onFailed() })
            }

            override fun folders(aid: Long, callback: (List<Folder>) -> Unit) {
                library.readCollections { collections ->
                    callback(collections.favorites.map { (name, videos) -> Folder(name, videos.any { it.aid == aid }) })
                }
            }

            override fun save(video: LocalVirtualLibrary.Video, selected: Set<String>, onSaved: () -> Unit, onFailed: () -> Unit) {
                library.editCollections({ it.setFavoriteFolders(video, selected) }, { onSaved() }, { onFailed() })
            }

            override fun createFolder(name: String, onCreated: () -> Unit, onFailed: () -> Unit) {
                library.editCollections({ it.createFavoriteFolder(name) }, { onCreated() }, { onFailed() })
            }
        }

        /**
         * The host keeps "is this video favorited" in one per-aid cache that the video page star reads; its success path ends in
         * `static void c(long aid, boolean favorited)`. The cache class is obfuscated, but the coroutine class of its `favor`
         * method keeps its name and takes the cache class as its first constructor parameter, so the owner is derived from
         * that and the writer is the single public static `void(long, boolean)` on it. Anything else returns null.
         */
        fun locateFavoriteState(loader: ClassLoader): Method? {
            val marker = PrivacyStructuralResolver.type(loader, FAVOR_COROUTINE) ?: return null
            val owner = Lookup.declaredConstructors(marker).singleOrNull()?.parameterTypes?.firstOrNull() ?: return null
            if (owner.isPrimitive || owner.isInterface || owner.isArray) return null
            return PrivacyStructuralResolver.uniqueMethod(owner) { method ->
                Modifier.isStatic(method.modifiers) && Modifier.isPublic(method.modifiers) && method.returnType == Void.TYPE &&
                    method.parameterTypes.contentEquals(arrayOf<Class<*>>(java.lang.Long.TYPE, java.lang.Boolean.TYPE))
            }
        }

        const val FAVOR_COROUTINE = "com.bilibili.community.favorite.FavorRepository\$favor\$1"

        /** The static writer when the build has one (8.97 and later), otherwise the singleton's instance writer (8.84 to 8.96). */
        fun locateStateWriter(loader: ClassLoader): StateWriter? =
            locateFavoriteState(loader)?.let { StateWriter(it, null) } ?: locateSingletonWriter(loader)

        /**
         * 8.84 to 8.96: the cache is `FavorRepository` itself, a Kotlin `object` (hostlab q49, q50). Its constructor is private, it
         * has exactly one static field of its own type (the instance, obfuscated name) and exactly one public instance
         * `void(long, boolean)` (`e` on 8.84, `l` on 8.86 to 8.96), which updates the state and the count caches together.
         * Anything else returns null.
         */
        fun locateSingletonWriter(loader: ClassLoader, coroutineName: String = FAVOR_COROUTINE): StateWriter? {
            val marker = PrivacyStructuralResolver.type(loader, coroutineName) ?: return null
            val owner = Lookup.declaredConstructors(marker).singleOrNull()?.parameterTypes?.firstOrNull() ?: return null
            if (owner.isPrimitive || owner.isInterface || owner.isArray) return null
            val field = PrivacyStructuralResolver.uniqueField(owner) { Modifier.isStatic(it.modifiers) && it.type == owner } ?: return null
            val method = PrivacyStructuralResolver.uniqueMethod(owner) { candidate ->
                !Modifier.isStatic(candidate.modifiers) && Modifier.isPublic(candidate.modifiers) && candidate.returnType == Void.TYPE &&
                    candidate.parameterTypes.contentEquals(arrayOf<Class<*>>(java.lang.Long.TYPE, java.lang.Boolean.TYPE))
            } ?: return null
            val instance = runCatching { field.get(null) }.getOrNull() ?: return null
            return StateWriter(method, instance)
        }
    }
}
