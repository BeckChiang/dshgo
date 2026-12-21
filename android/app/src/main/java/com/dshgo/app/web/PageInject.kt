package com.dshgo.app.web

import com.dshgo.app.Prefs

/**
 * 往 DSH 页面里注入的一小段脚本 —— **客户端侧的布局控制**。
 *
 * ## 为什么不能在主文档之外做
 *
 * DSH 决定用抽屉布局还是电脑布局，看的是页面启动时的一次媒体查询：
 *
 * ```js
 * const narrowMQ = window.matchMedia('(max-width: 1023px)');
 * ```
 *
 * 它是**纯看视口宽度**的，而且只在启动时判定一次。所以：
 *
 * - 页面加载完再改，已经晚了（布局早定了）
 * - 改 CSS 也没用（判定走的是 JS，不是 CSS 媒体查询）
 *
 * 只有一个时机有效：**在页面自己的脚本执行之前**，把 `matchMedia` 对这一个查询的
 * 返回值改掉。这正是 `shouldInterceptRequest` + HTML 注入能做的事。
 *
 * ## 为什么不改视口宽度
 *
 * 把 `<meta viewport>` 的 `width=device-width` 换成 `width=1100` 确实能让
 * `matchMedia` 返回 false，但手机只有 ~411dp 宽，WebView 会把 1100px 的布局
 * 缩到 0.37 倍 —— 字小到没法看。
 *
 * 覆盖媒体查询的结果则是**在原始宽度下**切换布局形态，跟 DSH 自己认的窄屏/宽屏
 * 是同一个效果。
 *
 * ## 失败会怎样
 *
 * 判断依据是那个查询字符串。DSH 若改了断点，这段覆盖会静默失效 ——
 * 退化成「自动」，不会把页面弄坏。polyfill 同理：只在缺失时才补。
 */
object PageInject {

    /** 注入标记。既用于防重复注入，也让测试能断言。 */
    const val MARK = "data-dsh-app-inject"

    /**
     * 不同适配层用的查询串**不一样**，所以按语义匹配而不是精确比对：
     *
     * ```
     * pocket 移植版：  (max-width: 1023px)
     * dsh-web-mobile： (max-width: 1023px) and (pointer: coarse)   ← 多个 pointer 条件
     *                  (min-width: 1024px)                          ← 还有一条反向查询
     * ```
     *
     * 早期版本只精确匹配第一种，结果驱动不了上游版本 —— 症状是「设置了但布局不变」，
     * 而且不报错。所以这里归一化后只认「这是窄屏判定还是宽屏判定」，两种都喂。
     */
    private const val NARROW_KEY = "(max-width:1023px)"
    private const val WIDE_KEY = "(min-width:1024px)"

    /**
     * 生成注入脚本。
     *
     * @param layout [Prefs.LAYOUT_AUTO] / [Prefs.LAYOUT_MOBILE] / [Prefs.LAYOUT_DESKTOP]
     * @param needPolyfill 上游代理没注入过 polyfill 时才补（避免重复）
     */
    fun script(layout: String, needPolyfill: Boolean): String {
        // null = 不覆盖，交给 DSH 自己按视口宽度判定
        val forced: String = when (layout) {
            Prefs.LAYOUT_DESKTOP -> "false"   // 不是窄屏 → 电脑布局
            Prefs.LAYOUT_MOBILE -> "true"     // 是窄屏 → 抽屉布局
            else -> "null"
        }

        return buildString {
            append("<script ").append(MARK).append("=\"1\">(function(){")
            if (needPolyfill) {
                append(POLYFILL_JS)
            }
            append("try{")
            append("var F=").append(forced).append(";")
            append("if(F!==null){")
            append("var orig=window.matchMedia.bind(window);")
            append("var key=function(s){return String(s).replace(/\\s+/g,'').toLowerCase()};")
            // 只截「窄屏/宽屏」这两类断言，其余原样转发 —— 别影响页面上的其它库
            append("window.matchMedia=function(q){")
            append("var k=key(q),want=null;")
            append("if(k.indexOf('").append(NARROW_KEY).append("')>=0)want=F;")
            append("else if(k.indexOf('").append(WIDE_KEY).append("')>=0)want=!F;")
            append("if(want===null||want===undefined)return orig(q);")
            append("var ls=[];")
            append("return{matches:want,media:String(q),onchange:null,")
            append("addEventListener:function(t,f){if(t==='change'&&ls.indexOf(f)<0)ls.push(f)},")
            append("removeEventListener:function(t,f){var i=ls.indexOf(f);if(i>=0)ls.splice(i,1)},")
            append("addListener:function(f){if(ls.indexOf(f)<0)ls.push(f)},")
            append("removeListener:function(f){var i=ls.indexOf(f);if(i>=0)ls.splice(i,1)},")
            append("dispatchEvent:function(){return false}};")
            append("};")
            append("}")
            append("}catch(e){}")
            append(SIDEBAR_JS)
            append("})();</script>")
        }
    }

    /**
     * 把脚本插到 `<head>` 之后（页面自己的脚本之前）。
     * 已经有标记就原样返回，重复注入会让标记失去意义。
     */
    fun inject(html: String, script: String): String {
        if (html.contains(MARK)) return html
        val head = HEAD_RE.find(html)
        return if (head != null) {
            val at = head.range.last + 1
            html.substring(0, at) + script + html.substring(at)
        } else {
            script + html
        }
    }

    /** 上游代理（dsh-lan / dsh-pocket）已经补过 polyfill 就不再补。 */
    fun proxyAlreadyPolyfilled(html: String): Boolean =
        html.contains("data-dsh-lan-polyfill") || html.contains("data-dsh-pocket-polyfill")

    private val HEAD_RE = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)

    /**
     * 两个 polyfill，只在缺失时定义，绝不覆盖原生实现。
     *
     * `crypto.randomUUID` 在 `http://<IP>`（非安全上下文）里原生不可用，
     * 而 DSH 连接层拿它生成 RPC id；`AbortSignal.any` 在旧 WebView 上缺失会让
     * 发送消息直接失败。正常情况下上游代理会注入，这里只是**不依赖代理的兜底**。
     */
    private const val POLYFILL_JS = """
try{if(self.crypto&&!self.crypto.randomUUID){self.crypto.randomUUID=function(){var b=new Uint8Array(16);self.crypto.getRandomValues(b);b[6]=b[6]&15|64;b[8]=b[8]&63|128;var h='';for(var i=0;i<16;i++){var x=b[i].toString(16);h+=x.length<2?'0'+x:x;if(i===3||i===5||i===7||i===9)h+='-'}return h}}}catch(e){}
try{if(self.AbortSignal&&!self.AbortSignal.any){self.AbortSignal.any=function(signals){var ctrl=new AbortController(),list=Array.prototype.slice.call(signals||[]),done=false;function stop(s){if(done)return;done=true;try{ctrl.abort(s&&s.reason)}catch(e){ctrl.abort()}}for(var i=0;i<list.length;i++){if(list[i].aborted){stop(list[i]);break}list[i].addEventListener('abort',(function(s){return function(){stop(s)}})(list[i]),{once:true})}return ctrl.signal}}}catch(e){}
"""

    /**
     * 侧边栏面板固定状态的记忆逻辑（按电脑存到原生 SharedPreferences）。
     *
     * DSH 自己的 pin 状态只存在页面内存里，刷新就回到默认（插件管理固定、其它未固定）。
     * 这里启动时用 `/__dshgo__/info` 的设备 id 作 key（取不到退回 host），
     * 读取这台电脑「曾取消固定」的面板显示名，重新点掉对应面板的取消固定按钮；
     * 点面板或侧栏条目的固定/取消固定按钮时同步增删并落盘。
     *
     * 全是防御式查询：页面结构没匹配上就静默跳过，不影响 DSH 本身。
     * 用 Kotlin 原始字符串书写，JS 里不使用模板字符串，避免 `$` 插值问题。
     */
    private const val SIDEBAR_JS = """
(function(){
try{
var B=window.DshGoSidebar;
if(!B||typeof B.get!=='function'||typeof B.save!=='function')return;
var norm=function(s){return String(s==null?'':s).replace(/\s+/g,' ').trim();};
var saved=[];
var key='';
var ready=false;
 var lastClick={};
 var timer=0;
 var retry=0;
 var hideStyle=null;
 // 收起成图标栏（rail）时 DSH 不渲染取消固定按钮，restore() 无从点击。
 // 所以只要拿到这份未固定名单，就先用 CSS 把对应面板隐藏掉：
 // 任何宽度、首次展开、刷新之后都立即生效，不再等那一次点击。
 function cssEsc(s){return String(s).replace(/\\/g,'\\\\').replace(/"/g,'\\"');}
 function applyHide(){
  try{
   if(!hideStyle||!hideStyle.parentNode){hideStyle=document.createElement('style');hideStyle.id='dshgo-sidebar-hide';(document.head||document.documentElement).appendChild(hideStyle);}
   hideStyle.textContent=saved.map(function(l){return '[class*="panelEntry"]:has(button[class*="panelRow"][aria-label="'+cssEsc(l)+'"]){display:none!important;}';}).join('\n');
  }catch(e){}
 }
 function rowLabel(row){try{var b=row.querySelector('button[class*="panelRow"]');if(!b)return '';return norm((b.getAttribute('aria-label')||'').replace(/^(取消固定|固定|取消|Fixed|Pin)\s*/i,''));}catch(e){return '';}}
function restore(){
 if(!ready)return 0;
 try{
  var rows=document.querySelectorAll('[class*="panelEntry"]');
  var now=Date.now();
  var pending=0;
  for(var i=0;i<rows.length;i++){
   var row=rows[i];var label=rowLabel(row);if(!label||saved.indexOf(label)<0)continue;
   var b=row.querySelector('button[class*="panelUnpin"]');
   if(!b)continue;
   if(lastClick[label]&&now-lastClick[label]<1200){pending++;continue;}
   lastClick[label]=now;
   try{b.click();}catch(e){}
  }
  return pending;
 }catch(e){return 0;}
 }
 // 只在还有「点了但 React 还没退场」的按钮时才补一小轮重试，不再 700ms 永久轮询 DOM。
 function schedule(){if(timer)return;timer=setTimeout(function(){
  timer=0;
  var pending=restore();
  if(pending>0&&!retry){retry=setTimeout(function(){retry=0;schedule();},350);}
 },60);}
 function push(){try{B.save(key,saved.join('\n'));}catch(e){}applyHide();}
document.addEventListener('click',function(ev){
 try{
  var t=ev.target&&ev.target.closest?ev.target:null;if(!t)return;
  var unpin=t.closest('button[class*="panelUnpin"]');
  if(unpin){
   var row=unpin.closest('[class*="panelEntry"]');var label=row?rowLabel(row):'';
   if(label){lastClick[label]=Date.now();if(saved.indexOf(label)<0){saved.push(label);push();}}
   return;
  }
  var pin=t.closest('button[class*="pinButton"]');
  if(pin){
   var entry=pin.closest('[class*="sidebarEntry"]');
   var title=entry?entry.querySelector('[class*="entryTitle"]'):null;
   var label2=title?norm(title.textContent):'';
   if(label2){var idx=saved.indexOf(label2);if(idx>=0){saved.splice(idx,1);push();}}
  }
 }catch(e){}
},true);
function observe(){
 try{var mo=new MutationObserver(function(ms){
  for(var i=0;i<ms.length;i++){
   var m=ms[i];
   if(m.type==='attributes'){var t=m.target;if(t&&t.closest&&t.closest('[class*="panelEntry"]')){schedule();return;}}
   var ns=m.addedNodes||[];
   for(var j=0;j<ns.length;j++){
    var n=ns[j];if(!n||n.nodeType!==1)continue;
    if((n.matches&&n.matches('[class*="panelEntry"],[class*="panelRow"],[class*="pinButton"],[class*="panelUnpin"]'))||(n.querySelector&&n.querySelector('[class*="panelEntry"],[class*="panelRow"],[class*="pinButton"],[class*="panelUnpin"]'))){schedule();return;}
   }
  }
 });mo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['aria-label']});}catch(e){}
}
function boot(){
 try{
  fetch('/__dshgo__/info',{credentials:'same-origin'}).then(function(r){return r.ok?r.json():null;}).catch(function(){return null;}).then(function(j){
   try{
    var id=(j&&j.deviceId)||'';
    key=String(id||location.host||'default').replace(/[^A-Za-z0-9_-]/g,'_').slice(0,64)||'default';
    saved=String(B.get(key)||'').split('\n').map(norm).filter(Boolean);
    applyHide();
    ready=true;
    restore();observe();
   }catch(e){}
  });
 }catch(e){}
}
if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',boot);}else{boot();}
}catch(e){}
})();
"""
}
