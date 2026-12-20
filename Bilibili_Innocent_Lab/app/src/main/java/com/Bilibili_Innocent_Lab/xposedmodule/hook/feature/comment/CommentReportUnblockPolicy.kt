package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import java.net.URI
import java.util.Locale

/**
 * Pure JVM policy for Issue #54: uncheck "block this user" by default on Bilibili's H5 comment
 * report page (`https://www.bilibili.com/h5/comment/report`) while preserving manual re-checking
 * and avoiding any touch to the separate "delete comment" option.
 */
internal object CommentReportUnblockPolicy {
    private val ALLOWED_SCHEMES = setOf("http", "https")
    private val ALLOWED_HOSTS = setOf("www.bilibili.com", "m.bilibili.com", "bilibili.com")
    private const val REPORT_PATH = "/h5/comment/report"

    /** Exact scheme + host + normalized path match; rejects spoofs, userinfo, and other paths. */
    fun isCommentReportUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme !in ALLOWED_SCHEMES) return false
        if (uri.rawUserInfo != null) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host !in ALLOWED_HOSTS) return false
        val rawPath = uri.rawPath ?: return false
        if (rawPath.contains("..")) return false
        val normalized = if (rawPath.length > 1 && rawPath.endsWith('/')) {
            rawPath.substring(0, rawPath.length - 1)
        } else {
            rawPath
        }
        return normalized == REPORT_PATH
    }

    /**
     * Self-terminating ES5 script for WebView API 27+:
     * - Matches only `.pull-black-option` labeled for block/blacklist and explicitly excludes delete-comment.
     * - Attaches capture-phase listeners for trusted user gestures so manual re-checking is never overridden.
     * - Uses a 60ms debounce + 150ms cooldown (max 2 auto-unchecks within 3500ms) so Vue 2 async nextTick
     *   cannot double-toggle `true -> false -> true`, while still catching async `storage.getItem("reportConfig")`.
     * - Returns a bounded status token for truthful runtime evidence.
     */
    const val UNCHECK_SCRIPT: String =
        "(function(){" +
        "try{" +
        "var host=String(location.hostname||'').toLowerCase();" +
        "var path=String(location.pathname||'');" +
        "if((host!=='www.bilibili.com'&&host!=='m.bilibili.com'&&host!=='bilibili.com')||!/^\\/h5\\/comment\\/report\\/?$/.test(path)){return 'not_report_page';}" +
        "var href=String(location.href||'');" +
        "var prev=window.__bilReportUnblock;" +
        "if(prev&&prev.href===href&&(prev.userTouched||prev.sawOpt||prev.count>=2||prev.obs)){return 'already_armed';}" +
        "if(prev&&prev.stop){prev.stop();}" +
        "var s={href:href,userTouched:false,sawOpt:false,count:0,lastAt:0,pending:false,obs:null,timer:null,defer:null,stop:null};" +
        "function isBlockOpt(el){" +
        "if(!el||!el.classList||!el.classList.contains('pull-black-option')){return false;}" +
        "var t=String(el.textContent||'');" +
        "if(/删除|刪除|delete/i.test(t)){return false;}" +
        "return /拉黑|黑名单|黑名單|blacklist|block/i.test(t);" +
        "}" +
        "function findOpt(){" +
        "var list=document.querySelectorAll('.pull-black-option');" +
        "for(var i=0;i<list.length;i++){if(isBlockOpt(list[i])){return list[i];}}" +
        "return null;" +
        "}" +
        "function isChecked(opt){" +
        "return !!(opt&&opt.querySelector&&opt.querySelector('.pull-black-checkbox.checked'));" +
        "}" +
        "function closestOpt(t){" +
        "while(t&&t!==document){if(t.classList&&t.classList.contains('pull-black-option')){return t;}t=t.parentNode;}" +
        "return null;" +
        "}" +
        "function onUser(ev){" +
        "if(!ev||ev.isTrusted!==true){return;}" +
        "var opt=closestOpt(ev.target);" +
        "if(opt&&isBlockOpt(opt)){s.userTouched=true;if(s.stop){s.stop();}}" +
        "}" +
        "var evs=['touchstart','pointerdown','mousedown','click'];" +
        "s.stop=function(){" +
        "if(s.obs){try{s.obs.disconnect();}catch(e){}s.obs=null;}" +
        "if(s.timer){clearTimeout(s.timer);s.timer=null;}" +
        "if(s.defer){clearTimeout(s.defer);s.defer=null;}" +
        "for(var i=0;i<evs.length;i++){try{document.removeEventListener(evs[i],onUser,true);}catch(e){}}" +
        "};" +
        "for(var i=0;i<evs.length;i++){document.addEventListener(evs[i],onUser,true);}" +
        "window.__bilReportUnblock=s;" +
        "function check(){" +
        "if(s.userTouched||s.pending||s.count>=2){return 'stopped';}" +
        "var opt=findOpt();" +
        "if(!opt){return 'armed_waiting';}" +
        "s.sawOpt=true;" +
        "if(!isChecked(opt)){return 'present_unchecked';}" +
        "var elapsed=Date.now()-s.lastAt;" +
        "var delay=elapsed<150?Math.max(60,150-elapsed):60;" +
        "s.pending=true;" +
        "s.defer=setTimeout(function(){" +
        "s.pending=false;s.defer=null;" +
        "if(s.userTouched||s.count>=2){return;}" +
        "var cur=findOpt();" +
        "if(!cur||!isChecked(cur)){return;}" +
        "s.lastAt=Date.now();s.count++;" +
        "cur.click();" +
        "if(s.count>=2&&s.stop){s.stop();}" +
        "},delay);" +
        "return 'checked_scheduled';" +
        "}" +
        "var init=check();" +
        "if(typeof MutationObserver==='function'&&document.documentElement){" +
        "s.obs=new MutationObserver(function(){check();});" +
        "s.obs.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['class']});" +
        "}" +
        "s.timer=setTimeout(function(){if(s.stop){s.stop();}},3500);" +
        "return init;" +
        "}catch(e){return 'error';}" +
        "})();"
}
