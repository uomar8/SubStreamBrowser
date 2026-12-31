package com.substream.browser.browser

import org.mozilla.geckoview.GeckoSession

/**
 * In-page helper scripts and finder actions extracted from [GeckoBrowserManager].
 */
internal object GeckoTabActions {
    fun toggleReaderMode(session: GeckoSession) {
        val js = """javascript:(function(){
            var id='__substream_reader__';
            var ex=document.getElementById(id);
            if(ex){ex.remove();return;}
            var root=document.querySelector('article,main,[role="main"]')||document.body;
            var title=(document.querySelector('h1')&&document.querySelector('h1').innerText)||document.title||'Reader View';
            var parts=Array.from(root.querySelectorAll('p,h2,h3,li,blockquote')).map(function(e){return e.innerText.trim();}).filter(function(t){return t.length>25;});
            if(!parts.length)parts=[document.body.innerText.slice(0,12000)];
            var d=document.createElement('div');d.id=id;
            d.style.cssText='position:fixed;inset:0;z-index:2147483647;background:#0B0F17;color:#E2E8F0;overflow:auto;padding:24px 18px 80px;font:18px/1.75 system-ui,sans-serif;';
            var btn=document.createElement('button');btn.textContent='✕ Exit Reader';
            btn.style.cssText='position:sticky;top:0;float:right;background:#1E293B;color:#38BDF8;border:1px solid #334155;border-radius:16px;padding:6px 14px;font-size:14px;';
            btn.onclick=function(){d.remove();};
            var h=document.createElement('h1');h.textContent=title;h.style.cssText='font-size:24px;line-height:1.3;color:#F8FAFC;margin:0 0 18px;';
            d.appendChild(btn);d.appendChild(h);
            parts.forEach(function(t){var p=document.createElement('p');p.textContent=t;p.style.margin='0 0 14px';d.appendChild(p);});
            document.body.appendChild(d);
        })();""".trimIndent().replace("\n", "")
        runCatching { session.loadUri(js) }
    }

    fun toggleElementZapper(session: GeckoSession) {
        val js = """javascript:(function(){
            if(window.__substreamZapperOff){window.__substreamZapperOff();return;}
            var bar=document.createElement('div');
            bar.textContent='⚡ Element Zapper ON — Tap any annoying banner/header to hide it (tap here to exit)';
            bar.style.cssText='position:fixed;bottom:10px;left:10px;right:10px;z-index:2147483647;background:#0C4A6E;color:#E0F2FE;padding:10px 14px;border-radius:12px;font:600 13px system-ui;text-align:center;box-shadow:0 4px 16px rgba(0,0,0,0.5);';
            var handler=function(e){
                if(e.target===bar){off();return;}
                e.preventDefault();e.stopPropagation();
                e.target.style.setProperty('display','none','important');
            };
            var off=function(){
                document.removeEventListener('click',handler,true);
                bar.remove();
                window.__substreamZapperOff=null;
            };
            window.__substreamZapperOff=off;
            bar.onclick=off;
            document.body.appendChild(bar);
            document.addEventListener('click',handler,true);
        })();""".trimIndent().replace("\n", "")
        runCatching { session.loadUri(js) }
    }

    fun findInPage(session: GeckoSession, query: String, backward: Boolean, onResult: (current: Int, total: Int) -> Unit) {
        val q = query.trim()
        if (q.isEmpty()) {
            clearFindInPage(session)
            onResult(0, 0)
            return
        }
        val flags = if (backward) GeckoSession.FINDER_FIND_BACKWARDS else 0
        runCatching {
            session.finder.find(q, flags).accept(
                { res -> onResult(res?.current ?: 0, res?.total ?: 0) },
                { onResult(0, 0) },
            )
        }.onFailure { onResult(0, 0) }
    }

    fun clearFindInPage(session: GeckoSession) {
        runCatching { session.finder.clear() }
    }
}
