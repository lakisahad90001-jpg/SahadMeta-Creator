package com.sahad.metacreator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebView
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.random.Random

class FlowError(message: String) : Exception(message)

class MetaToolEngine(
    private val slotIndex: Int,
    private val displaySlot: Int,
    private val web: WebView,
    private val ctx: Context,
    private val password: String,
    private val mail: TempMailApi,
    private val manualEmail: String = "",
    private val onResult: (String) -> Unit,
    private val onFinished: (Boolean) -> Unit
) {
    @Volatile private var running = true
    private val tag = "A${displaySlot + 1}"
    private val solver = CaptchaSolver()
    private val manualCodeChannel = Channel<String>(Channel.UNLIMITED)

    fun stop() { running = false; manualCodeChannel.close() }

    fun offerManualCode(code: String) {
        val c = code.trim()
        if (c.isNotEmpty()) manualCodeChannel.trySend(c)
    }

    suspend fun submitCodeDirectToWebView(code: String): Boolean {
        val clean = code.trim()
        if (clean.isEmpty()) return false
        return fillAndSubmitCode(clean)
    }

    private suspend fun eval(js: String): String {
        if (!running && js.indexOf("CodeBox") < 0) return ""
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { c ->
                val ok = runCatching {
                    web.evaluateJavascript(js) { r -> if (c.isActive) c.resume(r ?: "") }
                }.isSuccess
                if (!ok && c.isActive) c.resume("")
            }
        }
    }

    private fun unquote(s: String) = s.trim().removeSurrounding("\"")

    private suspend fun dismissJunkPopups() {
        eval("""
            (function(){
              var txt=(document.body?document.body.innerText:'').toLowerCase();
              if(txt.indexOf('captcha')>=0 || txt.indexOf('selfie')>=0 || txt.indexOf('two-factor')>=0 || txt.indexOf('authenticator')>=0) return false;
              var junk=['allow all cookies','accept all cookies','decline optional cookies','only allow essential','turn off','no thanks','maybe later','not interested','dismiss','got it'];
              var els=document.querySelectorAll('button,[role=button],a');
              for(var i=0;i<els.length;i++){
                var el=els[i];
                var r=el.getBoundingClientRect();
                if(r.width<=0||r.height<=0) continue;
                var t=(el.innerText||el.getAttribute('aria-label')||'').trim().toLowerCase();
                if(!t||t.length>50) continue;
                for(var j=0;j<junk.length;j++){
                  if(t===junk[j] || (t.indexOf(junk[j])>=0 && t.length<35)){
                    el.click(); return true;
                  }
                }
              }
              return false;
            })()
        """)
    }

    private suspend fun waitFor(js: String, timeoutMs: Long = 30_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var tick = 0
        while (System.currentTimeMillis() < deadline) {
            if (!running) return false
            if (unquote(eval(js)) == "true") return true
            tick++
            if (tick % 4 == 0) dismissJunkPopups()
            delay(400)
        }
        return false
    }

    private suspend fun fill(selectors: List<String>, text: String): Boolean {
        val esc = text
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "")
        for (sel in selectors) {
            val js = """
                (function(){
                  var el=document.querySelector('$sel');
                  if(!el) return false;
                  var r=el.getBoundingClientRect();
                  if(r.width<=0 || r.height<=0) return false;
                  el.focus();
                  var proto=(el.tagName==='TEXTAREA')?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
                  var d=Object.getOwnPropertyDescriptor(proto,'value');
                  if(d&&d.set) d.set.call(el,'$esc'); else el.value='$esc';
                  el.dispatchEvent(new Event('input',{bubbles:true}));
                  el.dispatchEvent(new Event('change',{bubbles:true}));
                  el.dispatchEvent(new Event('blur',{bubbles:true}));
                  return true;
                })()
            """
            if (unquote(eval(js)) == "true") return true
        }
        return false
    }

    private suspend fun click(selectors: List<String>): Boolean {
        for (sel in selectors) {
            val js = """
                (function(){
                  var el=document.querySelector('$sel');
                  if(!el) return false;
                  var r=el.getBoundingClientRect();
                  if(r.width<=0 || r.height<=0) return false;
                  if(el.disabled || el.getAttribute('aria-disabled')==='true') return false;
                  el.scrollIntoView({block:'center'});
                  el.focus();
                  try{
                    el.dispatchEvent(new PointerEvent('pointerdown',{bubbles:true,cancelable:true}));
                    el.dispatchEvent(new MouseEvent('mousedown',{bubbles:true,cancelable:true}));
                    el.dispatchEvent(new PointerEvent('pointerup',{bubbles:true,cancelable:true}));
                    el.dispatchEvent(new MouseEvent('mouseup',{bubbles:true,cancelable:true}));
                    el.dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true}));
                  }catch(e){}
                  el.click();
                  return true;
                })()
            """
            if (unquote(eval(js)) == "true") return true
        }
        return false
    }

    private suspend fun clickText(texts: List<String>, partial: Boolean = false): Boolean {
        val arr = texts.joinToString(",") { "'${it.replace("'", "\\'")}'" }
        val js = """
            (function(){
              var want=[$arr];
              var partial=$partial;
              function matches(t){
                for(var j=0;j<want.length;j++){
                  var w=want[j].toLowerCase();
                  if(partial){
                    if(t.toLowerCase().indexOf(w)>=0) return true;
                  } else {
                    if(t.toLowerCase()===w) return true;
                  }
                }
                return false;
              }
              function pickBest(sel){
                var els=document.querySelectorAll(sel);
                var best=null;
                var bestLen=999999;
                for(var i=els.length-1;i>=0;i--){
                  var el=els[i];
                  var r=el.getBoundingClientRect();
                  if(r.width<=0 || r.height<=0) continue;
                  var txt=(el.innerText||'').trim();
                  var aria=(el.getAttribute('aria-label')||'').trim();
                  var val=(el.value||'').trim();
                  var t=txt || aria || val;
                  if(!t || t.length>200) continue;
                  if(matches(t) && t.length<=bestLen){
                    best=el;
                    bestLen=t.length;
                  }
                }
                return best;
              }
              var target=pickBest('button,[role=button],input[type=submit],a,[tabindex="0"]') || pickBest('span,div,p,label');
              if(!target) return false;
              var clk=target.closest('button,[role=button],a,[tabindex="0"],input[type=submit]') || target;
              if(clk.disabled || clk.getAttribute('aria-disabled')==='true') return false;
              clk.scrollIntoView({block:'center'});
              clk.focus();
              try{
                clk.dispatchEvent(new PointerEvent('pointerdown',{bubbles:true,cancelable:true}));
                clk.dispatchEvent(new MouseEvent('mousedown',{bubbles:true,cancelable:true}));
                clk.dispatchEvent(new PointerEvent('pointerup',{bubbles:true,cancelable:true}));
                clk.dispatchEvent(new MouseEvent('mouseup',{bubbles:true,cancelable:true}));
                clk.dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true}));
              }catch(e){}
              clk.click();
              return true;
            })()
        """
        return unquote(eval(js)) == "true"
    }

    private suspend fun clickNextOrContinue(): Boolean {
        if (clickText(listOf("Confirm", "Continue", "Next", "Submit"), partial = false)) return true
        if (click(submitSel)) return true
        return clickText(listOf("Confirm", "Continue", "Next"), partial = true)
    }

    private suspend fun setSelect(selectors: List<String>, value: String): Boolean {
        for (sel in selectors) {
            val js = """
                (function(){
                  var el=document.querySelector('$sel');
                  if(!el) return false;
                  el.value='$value';
                  el.dispatchEvent(new Event('input',{bubbles:true}));
                  el.dispatchEvent(new Event('change',{bubbles:true}));
                  return true;
                })()
            """
            if (unquote(eval(js)) == "true") return true
        }
        return false
    }

    private suspend fun attempt(name: String, block: suspend () -> Boolean) {
        repeat(Config.MAX_RETRY) { i ->
            if (!running) throw FlowError("stopped")
            if (block()) return
            if (!running) throw FlowError("stopped")
            Logger.log("↻ $tag $name retry ${i + 1}/${Config.MAX_RETRY}")
            delay(Config.RETRY_DELAY_MS)
        }
        throw FlowError("$name failed")
    }

    private val emailSel = listOf(
        "input[type=email]", "input[name=email]", "input[name*=email]",
        "input[name=reg_email__]", "input[autocomplete=email]",
        "input[name=identifier]", "input[inputmode=email]",
        "input[name=contactpoint]", "input[type=text]"
    )
    private val passSel = listOf(
        "#password_step_input", "input[name=reg_passwd__]",
        "input[type=password]", "input[name=password]"
    )
    private val submitSel = listOf(
        "button[name=websubmit]", "div[role=button][aria-label=Continue]",
        "div[role=button][aria-label=Next]", "button[type=submit]", "input[type=submit]"
    )
    private val emailReadyJs =
        "!!document.querySelector('input[type=email],input[name=email],input[name=reg_email__],input[inputmode=email],input[name=contactpoint],input[type=text]')"

    private suspend fun stepOpenMetaAuth(): Boolean {
        withContext(Dispatchers.Main) { web.loadUrl(Config.META_SIGNUP_URL) }
        val loaded = waitFor(
            "document.readyState==='complete' && " +
                    "(document.body.innerText.toLowerCase().indexOf('email')>=0 || $emailReadyJs)",
            40_000
        )
        if (!loaded) return false
        delay(900)
        dismissJunkPopups()
        if (unquote(eval(emailReadyJs)) != "true") {
            val clicked = clickText(listOf("Use mobile number or email address", "Use email", "Continue with email"), partial = true)
            if (clicked) Logger.log("👆 $tag clicked email signup option")
            delay(1800)
            if (unquote(eval(emailReadyJs)) != "true") {
                clickText(listOf("Use email", "Email", "Sign up with email"), partial = true)
                delay(1400)
            }
        }
        return waitFor(emailReadyJs, 20_000)
    }

    private suspend fun stepEmail(addr: String): Boolean {
        if (!fill(emailSel, addr)) return false
        delay(500)
        return clickNextOrContinue()
    }

    private suspend fun pickPopupField(triggerWords: List<String>, optionValues: List<String>): Boolean {
        val trigArr = triggerWords.joinToString(",") { "'$it'" }
        val trigJs = """
            (function(){
              var words=[$trigArr];
              var els=document.querySelectorAll('button,[role=button],[role=combobox],input,select,div[tabindex],span[role=button]');
              for(var i=0;i<els.length;i++){
                var el=els[i];
                var r=el.getBoundingClientRect();
                if(r.width<=0 || r.height<=0) continue;
                var blob=((el.getAttribute('aria-label')||'')+' '+(el.getAttribute('placeholder')||'')+' '+(el.getAttribute('name')||'')+' '+(el.innerText||'')).toLowerCase();
                if(blob.length>80) continue;
                for(var j=0;j<words.length;j++){
                  if(blob.indexOf(words[j])>=0){
                    el.scrollIntoView({block:'center'});
                    el.click();
                    return true;
                  }
                }
              }
              return false;
            })()
        """
        if (unquote(eval(trigJs)) != "true") return false
        delay(650)

        val optArr = optionValues.joinToString(",") { "'${it.replace("'", "\\'")}'" }
        val pickJs = """
            (function(){
              var wants=[$optArr];
              var sels=['[role=dialog] [role=option]','[role=listbox] [role=option]','[role=dialog] [role=radio]','[role=option]','[role=radio]','[role=dialog] li','[role=dialog] button','[role=dialog] span','[role=dialog] div','li'];
              for(var s=0;s<sels.length;s++){
                var els=document.querySelectorAll(sels[s]);
                var best=null; var bestLen=99999;
                for(var i=0;i<els.length;i++){
                  var el=els[i];
                  var r=el.getBoundingClientRect();
                  if(r.width<=0 || r.height<=0) continue;
                  var t=(el.innerText||'').trim();
                  if(!t || t.length>40) continue;
                  for(var j=0;j<wants.length;j++){
                    if(t.toLowerCase()===wants[j].toLowerCase() && t.length<bestLen){
                      best=el; bestLen=t.length;
                    }
                  }
                }
                if(best){
                  var clk=best.closest('[role=option],[role=radio],button,li,a,[role=button]') || best;
                  clk.scrollIntoView({block:'center'});
                  clk.click();
                  return true;
                }
              }
              return false;
            })()
        """
        val picked = unquote(eval(pickJs)) == "true"
        delay(450)
        clickText(listOf("Set", "Done", "OK"), partial = false)
        return picked
    }

    private suspend fun handleBirthday(): Boolean {
        val day = Random.nextInt(1, 29)
        val month = Random.nextInt(1, 13)
        val year = Random.nextInt(1986, 2003)
        val monthNames = arrayOf(
            listOf("January", "Jan", "1", "01"),
            listOf("February", "Feb", "2", "02"),
            listOf("March", "Mar", "3", "03"),
            listOf("April", "Apr", "4", "04"),
            listOf("May", "5", "05"),
            listOf("June", "Jun", "6", "06"),
            listOf("July", "Jul", "7", "07"),
            listOf("August", "Aug", "8", "08"),
            listOf("September", "Sep", "Sept", "9", "09"),
            listOf("October", "Oct", "10"),
            listOf("November", "Nov", "11"),
            listOf("December", "Dec", "12")
        )
        val isoDate = "$year-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
        var ok = false

        if (unquote(eval("!!document.querySelector('input[type=date]')")) == "true") {
            ok = fill(listOf("input[type=date]"), isoDate)
        }
        if (!ok) {
            val ok1 = setSelect(listOf("#day", "select[name=birthday_day]", "select[aria-label*=Day]"), day.toString())
            val ok2 = setSelect(listOf("#month", "select[name=birthday_month]", "select[aria-label*=Month]"), month.toString())
            val ok3 = setSelect(listOf("#year", "select[name=birthday_year]", "select[aria-label*=Year]"), year.toString())
            ok = ok1 && ok2 && ok3
        }
        if (!ok) {
            val smartSelectJs = """
                (function(){
                  var sels = document.querySelectorAll('select');
                  if(sels.length < 3) return false;
                  var mDone=false, dDone=false, yDone=false;
                  function pickOpt(s, target){
                    for(var k=0;k<s.options.length;k++){
                      var o=s.options[k];
                      if(o.value==String(target) || parseInt(o.value,10)===target || (o.text||'').trim()==String(target)){
                        s.selectedIndex=k; return true;
                      }
                    }
                    if(target>=0 && target<s.options.length){ s.selectedIndex=target; return true; }
                    return false;
                  }
                  for(var i=0;i<sels.length;i++){
                    var s=sels[i];
                    var len=s.options.length;
                    var sample='';
                    for(var k=0;k<Math.min(len,4);k++) sample += ' '+(s.options[k].text||'');
                    if(!mDone && (/jan|feb|month/i.test(sample) || (len>=12 && len<=13))){
                      mDone=pickOpt(s, $month);
                    } else if(!yDone && (/year/i.test(sample) || len>=40)){
                      yDone=pickOpt(s, $year);
                    } else if(!dDone && (/day/i.test(sample) || (len>=28 && len<=32))){
                      dDone=pickOpt(s, $day);
                    }
                    s.dispatchEvent(new Event('input',{bubbles:true}));
                    s.dispatchEvent(new Event('change',{bubbles:true}));
                  }
                  return mDone && dDone && yDone;
                })()
            """
            ok = unquote(eval(smartSelectJs)) == "true"
        }
        if (!ok) {
            val yOk = pickPopupField(listOf("year", "yyyy"), listOf(year.toString()))
            val mOk = pickPopupField(listOf("month", "mm"), monthNames[month - 1])
            val dOk = pickPopupField(listOf("day", "dd"), listOf(day.toString(), day.toString().padStart(2, '0')))
            ok = yOk && mOk && dOk
        }
        if (!ok) {
            val yOk = fill(listOf("input[name*=year]", "input[placeholder*=Year]", "input[placeholder*=YYYY]"), year.toString())
            val mOk = fill(listOf("input[name*=month]", "input[placeholder*=Month]", "input[placeholder*=MM]"), month.toString())
            val dOk = fill(listOf("input[name*=day]", "input[placeholder*=Day]", "input[placeholder*=DD]"), day.toString())
            ok = yOk && mOk && dOk
        }

        if (ok) {
            Logger.log("🎂 $tag $year/${monthNames[month - 1][0]}/$day")
            delay(500)
            clickNextOrContinue() || clickText(listOf("Set", "Save"), partial = false)
        }
        return ok
    }

    private suspend fun handleFirstAndSurname(): Boolean {
        val alreadyFilled = unquote(eval("""
            (function(){
              var boxes=[];
              var ins=document.querySelectorAll('input[type=text],input:not([type])');
              for(var i=0;i<ins.length;i++){
                var r=ins[i].getBoundingClientRect();
                if(r.width>0 && r.height>0) boxes.push(ins[i]);
              }
              return boxes.length>=2 && boxes[0].value.trim().length>0 && boxes[1].value.trim().length>0;
            })()
        """)) == "true"

        if (!alreadyFilled) {
            val firstNames = listOf("James", "Daniel", "Ethan", "Mason", "Noah", "Liam", "Ryan", "Lucas")
            val surnames = listOf("Carter", "Bennett", "Parker", "Cooper", "Morgan", "Reed", "Evans", "Brooks")
            val fn = firstNames.random()
            val sn = surnames.random()

            var fnOk = fill(
                listOf("input[name*=first]", "input[placeholder*=First]", "input[aria-label*=First]", "input[autocomplete=given-name]"),
                fn
            )
            var snOk = fill(
                listOf("input[name*=sur]", "input[name*=last]", "input[placeholder*=Sur]", "input[placeholder*=Last]",
                    "input[aria-label*=Sur]", "input[aria-label*=Last]", "input[autocomplete=family-name]"),
                sn
            )
            if (!(fnOk && snOk)) {
                val twoBoxJs = """
                    (function(){
                      var boxes=[];
                      var ins=document.querySelectorAll('input[type=text],input:not([type])');
                      for(var i=0;i<ins.length;i++){
                        var r=ins[i].getBoundingClientRect();
                        if(r.width>0 && r.height>0) boxes.push(ins[i]);
                      }
                      if(boxes.length<2) return false;
                      var proto=HTMLInputElement.prototype;
                      var d=Object.getOwnPropertyDescriptor(proto,'value');
                      var vals=['$fn','$sn'];
                      for(var k=0;k<2;k++){
                        boxes[k].focus();
                        if(d&&d.set) d.set.call(boxes[k],vals[k]); else boxes[k].value=vals[k];
                        boxes[k].dispatchEvent(new Event('input',{bubbles:true}));
                        boxes[k].dispatchEvent(new Event('change',{bubbles:true}));
                        boxes[k].dispatchEvent(new Event('blur',{bubbles:true}));
                      }
                      return true;
                    })()
                """
                val okBoth = unquote(eval(twoBoxJs)) == "true"
                fnOk = okBoth
                snOk = okBoth
            }
            if (!(fnOk && snOk)) return false
            Logger.log("👤 $tag Name: $fn $sn")
            delay(650)
        }

        val clicked = clickNextOrContinue()
        if (!clicked) {
            eval("(function(){var f=document.querySelector('form');if(f&&f.requestSubmit)f.requestSubmit();else if(f)f.submit();})()")
        }
        return clicked
    }

    private suspend fun stepMetaSignupLoop(): Boolean {
        val deadline = System.currentTimeMillis() + 150_000
        var idleRounds = 0
        var lastLogged = ""

        while (System.currentTimeMillis() < deadline) {
            if (!running) return false
            dismissJunkPopups()

            val state = unquote(eval("""
                (function(){
                  var txt=(document.body.innerText||'').toLowerCase();
                  var hasPass=!!document.querySelector('input[type=password]');
                  var hasCodeBox=!!document.querySelector('input[maxlength="1"],input[name=code],input[name=confirmation_code]');
                  var hasNameBox=!!document.querySelector('input[name*=first],input[placeholder*=First],input[name*=sur],input[name*=last],input[placeholder*=Sur],input[placeholder*=Last],input[autocomplete=given-name]');
                  var visTextIns=0;
                  var ins=document.querySelectorAll('input[type=text],input:not([type])');
                  for(var i=0;i<ins.length;i++){
                    var r=ins[i].getBoundingClientRect();
                    if(r.width>0 && r.height>0) visTextIns++;
                  }
                  var hasBday=!!document.querySelector('select,input[type=date]') ||
                    txt.indexOf('birthday')>=0 || txt.indexOf('date of birth')>=0 ||
                    (txt.indexOf('year')>=0 && txt.indexOf('month')>=0);
                  if((hasCodeBox || (txt.indexOf('code')>=0 && (txt.indexOf('email')>=0 || txt.indexOf('enter')>=0 || txt.indexOf('sent')>=0)))
                      && !hasPass && !hasNameBox && txt.indexOf('get started')<0 && txt.indexOf('i agree')<0){
                    return 'CODE';
                  }
                  if(txt.indexOf('get started')>=0) return 'GET_STARTED';
                  if(hasNameBox || (visTextIns>=2 && txt.indexOf('name')>=0)) return 'NAME';
                  if(hasBday && txt.indexOf('not now')<0 && txt.indexOf('i agree')<0) return 'BIRTHDAY';
                  if(hasPass) return 'PASSWORD';
                  if(txt.indexOf('not now')>=0) return 'NOT_NOW';
                  if(txt.indexOf('i agree')>=0 || txt.indexOf('agree to meta')>=0) return 'I_AGREE';
                  return 'OTHER';
                })()
            """))

            when (state) {
                "CODE" -> {
                    Logger.log("📩 $tag Meta code screen reached")
                    return true
                }
                "GET_STARTED" -> {
                    idleRounds = 0
                    if (clickText(listOf("Get started", "Create account"), partial = true)) {
                        Logger.log("👉 $tag clicked Get started")
                    }
                    delay(1800)
                }
                "NAME" -> {
                    idleRounds = 0
                    handleFirstAndSurname()
                    delay(2200)
                }
                "BIRTHDAY" -> {
                    idleRounds = 0
                    handleBirthday()
                    delay(2000)
                }
                "PASSWORD" -> {
                    idleRounds = 0
                    if (fill(passSel, password)) {
                        Logger.log("🔑 $tag password filled")
                        delay(450)
                        clickNextOrContinue()
                    }
                    delay(2000)
                }
                "NOT_NOW" -> {
                    idleRounds = 0
                    if (clickText(listOf("Not now", "Not Now"), partial = false) ||
                        clickText(listOf("not now"), partial = true)
                    ) {
                        Logger.log("⏭️ $tag clicked Not Now")
                    }
                    delay(2000)
                }
                "I_AGREE" -> {
                    idleRounds = 0
                    if (clickText(listOf("I agree", "Agree"), partial = true)) {
                        Logger.log("✅ $tag clicked I agree")
                    }
                    delay(2600)
                }
                else -> {
                    val acted = clickNextOrContinue() || clickText(listOf("Create", "Sign up"), partial = false)
                    if (acted) {
                        delay(1800)
                    } else {
                        idleRounds++
                        if (idleRounds % 4 == 0) {
                            val snippet = unquote(eval("(document.body.innerText||'').replace(/\\s+/g,' ').trim().slice(0,95)"))
                            if (snippet.isNotBlank() && snippet != lastLogged) {
                                lastLogged = snippet
                                Logger.log("📄 $tag waiting: $snippet")
                            }
                        }
                        if (idleRounds >= 15) return false
                        delay(1400)
                    }
                }
            }
        }
        return false
    }

    private suspend fun fillAndSubmitCode(code: String): Boolean {
        val safeCode = JSONObject.quote(code.trim())
        repeat(4) { tryIdx ->
            val res = unquote(eval("""
                (function(){
                  // CodeBox finder across main doc + iframes
                  var docs=[document];
                  var ifs=document.querySelectorAll('iframe');
                  for(var i=0;i<ifs.length;i++){
                    try{ if(ifs[i].contentDocument) docs.push(ifs[i].contentDocument); }catch(e){}
                  }
                  function vis(el){
                    if(!el) return false;
                    var r=el.getBoundingClientRect();
                    var st=window.getComputedStyle(el);
                    if(st && (st.display==='none'||st.visibility==='hidden')) return false;
                    return (r.width>0 && r.height>0) || el.maxLength===1;
                  }
                  function setV(el,val){
                    el.focus();
                    var win=(el.ownerDocument&&el.ownerDocument.defaultView)||window;
                    var proto=(win.HTMLInputElement||window.HTMLInputElement).prototype;
                    var d=Object.getOwnPropertyDescriptor(proto,'value');
                    if(d&&d.set) d.set.call(el,val); else el.value=val;
                    try{el.dispatchEvent(new InputEvent('input',{bubbles:true,cancelable:true,inputType:'insertText',data:val}));}catch(e){el.dispatchEvent(new Event('input',{bubbles:true}));}
                    el.dispatchEvent(new Event('change',{bubbles:true}));
                    el.dispatchEvent(new KeyboardEvent('keyup',{bubbles:true}));
                    el.dispatchEvent(new Event('blur',{bubbles:true}));
                  }
                  var s=$safeCode;
                  for(var d=0;d<docs.length;d++){
                    var doc=docs[d];
                    var m1=Array.prototype.slice.call(doc.querySelectorAll('input[maxlength="1"]')).filter(vis);
                    if(m1.length>=4){
                      for(var k=0;k<m1.length && k<s.length;k++) setV(m1[k], s.charAt(k));
                      return 'MULTI';
                    }
                  }
                  var sels=['input[name=confirmation_code]','input[name=code]','input[autocomplete="one-time-code"]','input[inputmode=numeric]','input[type=tel]','input[type=number]','input[id*=code]','input[name*=code]','input[type=text]','input:not([type])'];
                  for(var d=0;d<docs.length;d++){
                    var doc=docs[d];
                    for(var i=0;i<sels.length;i++){
                      var ls=doc.querySelectorAll(sels[i]);
                      for(var j=0;j<ls.length;j++){
                        var el=ls[j];
                        var tp=(el.type||'text').toLowerCase();
                        if(tp==='hidden'||tp==='password'||tp==='checkbox'||tp==='radio'||tp==='submit'||tp==='button') continue;
                        var id=((el.id||'')+' '+(el.name||'')+' '+(el.placeholder||'')).toLowerCase();
                        if(id.indexOf('search')>=0) continue;
                        if(vis(el)){
                          setV(el, s);
                          return 'SINGLE';
                        }
                      }
                    }
                  }
                  return 'NONE';
                })()
            """))
            if (res == "MULTI" || res == "SINGLE") {
                Logger.log("✅ $tag Code filled ($res): $code")
                delay(700)
                clickNextOrContinue()
                return true
            }
            if (tryIdx < 3) delay(700)
        }
        Logger.log("⚠️ $tag Code box not found")
        return false
    }

    private suspend fun stepEnterMetaCode(): Boolean {
        val code = if (manualEmail.isNotBlank()) {
            Logger.log("⏳ $tag Manual email used — Code লিখে SUBMIT চাপুন!")
            withTimeoutOrNull(180_000) { manualCodeChannel.receive() } ?: return false
        } else {
            mail.pollForCode() ?: return false
        }
        if (!running) return false
        Logger.log("🔑 $tag Meta Code: $code")
        return fillAndSubmitCode(code)
    }

    private suspend fun captureCaptchaBitmap(): Bitmap? {
        val dataSrc = unquote(eval("""
            (function(){
              var img=document.querySelector('img[src^="data:image"]');
              return img ? img.src : '';
            })()
        """))
        if (dataSrc.startsWith("data:image") && dataSrc.contains(",")) {
            val b64 = dataSrc.substringAfter(",")
            val decoded = runCatching {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
            if (decoded != null) return decoded
        }

        val geom = unquote(eval("""
            (function(){
              var img=document.querySelector('img[src^="data:image"]')
                    || document.querySelector('img[alt*=aptcha]')
                    || document.querySelector('img[src*=captcha]')
                    || document.querySelector('[role=dialog] img');
              if(!img) return '';
              var r=img.getBoundingClientRect();
              return r.left+','+r.top+','+r.width+','+r.height+','+window.innerWidth;
            })()
        """))
        val shot = withContext(Dispatchers.Main) { CaptchaShot.capture(web) } ?: return null
        val parts = if (geom.isNotBlank()) geom.split(",") else emptyList()
        val inner = parts.getOrNull(4)?.toFloatOrNull() ?: 0f
        val scale = if (inner > 0f && web.width > 0) web.width / inner else 1f

        return if (parts.size >= 4) {
            val l0 = ((parts[0].toFloatOrNull() ?: 0f) * scale).toInt()
            val t0 = ((parts[1].toFloatOrNull() ?: 0f) * scale).toInt()
            val w0 = ((parts[2].toFloatOrNull() ?: shot.width.toFloat()) * scale).toInt()
            val h0 = ((parts[3].toFloatOrNull() ?: shot.height.toFloat()) * scale).toInt()
            val cl = l0.coerceIn(0, (shot.width - 1).coerceAtLeast(0))
            val ct = t0.coerceIn(0, (shot.height - 1).coerceAtLeast(0))
            val cw = w0.coerceIn(1, (shot.width - cl).coerceAtLeast(1))
            val ch = h0.coerceIn(1, (shot.height - ct).coerceAtLeast(1))
            runCatching { Bitmap.createBitmap(shot, cl, ct, cw, ch) }.getOrDefault(shot)
        } else shot
    }

    private suspend fun solveCaptchaOnce(): Boolean {
        waitFor("!!document.querySelector('img[src^=\"data:image\"],img[alt*=aptcha],img[src*=captcha],[role=dialog] img')", 15_000)
        val crop = captureCaptchaBitmap() ?: return false
        val digits = solver.solve(crop)
        if (digits == null) {
            Logger.log("🤖 $tag OCR miss")
            clickText(listOf("Get a new code", "Try another", "New code"), partial = true)
            delay(1500)
            return false
        }
        Logger.log("🤖 $tag OCR -> $digits")
        val filled = fill(listOf("input[name=captcha_response]", "input[name=captcha]",
            "input[inputmode=numeric]", "input[type=text]"), digits)
        delay(400)
        val submitted = clickNextOrContinue()
        delay(2500)
        val stillCaptcha = unquote(eval("!!document.querySelector('img[src^=\"data:image\"],img[alt*=aptcha],img[src*=captcha]')")) == "true"
        if (stillCaptcha) {
            clickText(listOf("Get a new code", "Try another", "New code"), partial = true)
            delay(1500)
            return false
        }
        return filled && submitted
    }

    private suspend fun stepSelfie(): Boolean {
        if (!SelfieStore.exists(ctx)) {
            Logger.log("⚠️ $tag no selfie saved")
            return false
        }
        val clicked = click(listOf("input[type=file]")) ||
                clickText(listOf("Upload", "Choose file", "Add photo", "Take selfie", "Upload photo"), partial = true)
        if (!clicked) return false
        delay(4500)
        clickNextOrContinue()
        return true
    }

    private suspend fun stepHandleSuspensionIfAny() {
        delay(3000)
        val deadline = System.currentTimeMillis() + 14_000
        var isSuspended = false
        while (System.currentTimeMillis() < deadline) {
            if (!running) throw FlowError("stopped")
            val check = unquote(eval("""
                (function(){
                  var t=(document.body.innerText||'').toLowerCase();
                  if(!!document.querySelector('img[src^="data:image"],img[alt*=aptcha],img[src*=captcha]')) return 'CAPTCHA';
                  if(t.indexOf('suspend')>=0 || t.indexOf('appeal')>=0 || t.indexOf('disabled')>=0) return 'SUSPEND';
                  if(t.indexOf('continue')>=0 && t.indexOf('code')<0) return 'CONTINUE_BTN';
                  return 'NONE';
                })()
            """))
            if (check == "SUSPEND" || check == "CAPTCHA" || check == "CONTINUE_BTN") {
                isSuspended = true
                if (check != "CAPTCHA") {
                    Logger.log("⛔ $tag suspended/continue detected, clicking Continue")
                    clickNextOrContinue()
                    delay(2000)
                }
                break
            }
            delay(800)
        }

        if (!isSuspended) {
            Logger.log("✅ $tag no suspension/captcha, going to meta.ai")
            return
        }

        val sawCaptcha = waitFor(
            "!!document.querySelector('img[src^=\"data:image\"],img[alt*=aptcha],img[src*=captcha],[role=dialog] img')",
            12_000
        )
        if (sawCaptcha) {
            var captchaOk = false
            repeat(Config.CAPTCHA_MAX_TRIES) {
                if (!running) throw FlowError("stopped")
                if (solveCaptchaOnce()) { captchaOk = true; return@repeat }
            }
            if (!captchaOk) Logger.log("⚠️ $tag captcha unresolved, continuing")
        }

        val sawSelfie = waitFor(
            "!!document.querySelector('input[type=file]') || document.body.innerText.toLowerCase().indexOf('selfie')>=0 || document.body.innerText.toLowerCase().indexOf('upload')>=0",
            15_000
        )
        if (sawSelfie) {
            attempt("selfie", { stepSelfie() })
            val restored = waitFor("document.body.innerText.toLowerCase().indexOf('restored')>=0", 60_000)
            if (restored) {
                Logger.log("✅ $tag restored")
                delay(800)
                clickNextOrContinue() || clickText(listOf("Done"), partial = false)
                delay(1500)
            }
        }
    }

    private fun generateLowercaseUsername(): String {
        val firsts = listOf("mahim", "rafi", "tanvir", "nabil", "siam", "arif", "tareq", "rakib", "shakib", "nahid", "fahim", "hasib")
        val lasts = listOf("khan", "ahmed", "islam", "hasan", "rahman", "hossain", "chowdhury", "mia", "sheikh", "sarkar")
        val digits = (0 until 5).joinToString("") { Random.nextInt(0, 10).toString() }
        return "${firsts.random()}${lasts.random()}$digits"
    }

    private suspend fun stepMetaAiLoginAndUsername(): Boolean {
        withContext(Dispatchers.Main) { web.loadUrl("https://meta.ai") }
        val loaded = waitFor("window.location.href.indexOf('meta.ai')>=0 && document.readyState==='complete'", 35_000)
        if (!loaded) return false
        delay(2000)
        dismissJunkPopups()

        if (clickText(listOf("Log in", "Sign in", "Continue with Meta"), partial = true)) {
            Logger.log("👆 $tag clicked meta.ai Log in")
            delay(3500)
            dismissJunkPopups()
        }

        val sawUserPopup = waitFor(
            "!!document.querySelector('input[name*=username],input[placeholder*=username],input[placeholder*=Username],input[aria-label*=username],input[aria-label*=Username]') || " +
                    "(document.body.innerText.toLowerCase().indexOf('username')>=0 && !!document.querySelector('input[type=text],input:not([type])'))",
            18_000
        )
        if (sawUserPopup) {
            val uname = generateLowercaseUsername()
            val filled = fill(
                listOf(
                    "input[name*=username]", "input[placeholder*=username]", "input[placeholder*=Username]",
                    "input[aria-label*=username]", "input[aria-label*=Username]", "input[type=text]", "input:not([type])"
                ),
                uname
            )
            if (filled) {
                Logger.log("🆔 $tag meta.ai Username: $uname")
                delay(600)
                clickNextOrContinue() || clickText(listOf("Save", "Done", "Finish"), partial = true)
                delay(3000)
            }
        }
        return true
    }

    private suspend fun openAccountsCenterSecurity() {
        withContext(Dispatchers.Main) {
            web.loadUrl("https://accountscenter.meta.com/password_and_security")
        }
        delay(4500)
        dismissJunkPopups()
    }

    private suspend fun openAccountsCenterContacts() {
        withContext(Dispatchers.Main) {
            web.loadUrl("https://accountscenter.meta.com/personal_info/contact_points/")
        }
        delay(4500)
        dismissJunkPopups()
    }

    private suspend fun selectAccountIfPrompted() {
        val hasPicker = unquote(eval("document.body.innerText.toLowerCase().indexOf('choose an account')>=0 || document.body.innerText.toLowerCase().indexOf('select account')>=0")) == "true"
        if (hasPicker) {
            eval("""
                (function(){
                  var items=document.querySelectorAll('[role=button],[role=radio],[role=checkbox],button');
                  for(var i=0;i<items.length;i++){
                    var r=items[i].getBoundingClientRect();
                    if(r.width>100 && r.height>36 && (items[i].innerText||'').trim().length>2){
                      items[i].click(); return true;
                    }
                  }
                  return false;
                })()
            """)
            delay(800)
            clickNextOrContinue()
            delay(2000)
        }
    }

    private fun generateNumber(): String =
        "19" + (0 until 8).joinToString("") { Random.nextInt(0, 10).toString() }

    private suspend fun stepTwoFactorSms(number: String): Boolean {
        openAccountsCenterSecurity()
        clickText(listOf("Two-factor authentication"), partial = true)
        delay(2500)
        selectAccountIfPrompted()

        val selectedSms = clickText(listOf("Text message (SMS)", "Text message", "SMS", "Phone number"), partial = true)
        if (!selectedSms) return false
        delay(700)
        clickNextOrContinue()
        delay(2200)

        clickText(listOf("Bangladesh", "+880"), partial = true)
        delay(300)

        if (!fill(listOf("input[name=phone_number]", "input[type=tel]", "input[inputmode=numeric]", "input[type=text]"), number)) {
            return false
        }
        delay(600)
        if (!clickNextOrContinue()) return false

        waitFor("document.body.innerText.toLowerCase().indexOf('code')>=0 || !!document.querySelector('input[maxlength=\"1\"],input[name*=code]')", 20_000)
        Logger.log("📱 $tag SMS code prompt reached (skipping code)")
        return true
    }

    private suspend fun stepContactAddNumber(number: String): Boolean {
        openAccountsCenterContacts()
        val ok = clickText(listOf("Add new contact", "Add mobile number", "Add phone number"), partial = true)
        delay(2000)
        if (!ok) return false
        clickText(listOf("Add mobile number", "Add phone number"), partial = true)
        delay(1500)
        if (!fill(listOf("input[type=tel]", "input[inputmode=numeric]", "input[name*=phone]", "input[type=text]"), number)) {
            return false
        }
        delay(500)
        eval("(function(){var cbs=document.querySelectorAll('input[type=checkbox],[role=checkbox]');for(var i=0;i<cbs.length;i++){if(!cbs[i].checked)cbs[i].click();}})()")
        delay(400)
        val clicked = clickNextOrContinue() || clickText(listOf("Add", "Save"), partial = true)
        delay(3500)
        Logger.log("➕ $tag added mobile 880$number (no code)")
        return clicked
    }

    private suspend fun stepTwoFactorAppAndVerify(): String? {
        openAccountsCenterSecurity()
        clickText(listOf("Two-factor authentication"), partial = true)
        delay(2500)
        selectAccountIfPrompted()

        val appClicked = clickText(listOf("Authenticator app", "Authentication app"), partial = true)
        if (!appClicked) return null
        delay(700)
        clickNextOrContinue()
        delay(2500)

        clickText(listOf("Can't scan QR code?", "Can't scan", "Copy key"), partial = true)
        delay(2000)

        val secret = unquote(eval("""
            (function(){
              var o=document.querySelector('a[href*="otpauth://"]');
              if(o){var m=o.href.match(/secret=([A-Z2-7]{12,64})/i);if(m)return m[1].toUpperCase();}
              var els=document.querySelectorAll('div,span,code,pre,kbd,p');
              for(var i=0;i<els.length;i++){
                var t=(els[i].innerText||'').trim().replace(/\s+/g,'');
                if(/^[A-Z2-7]{16,64}$/.test(t)) return t;
              }
              return '';
            })()
        """)).takeIf { it.isNotBlank() } ?: return null

        Logger.log("🔐 $tag 2FA Key: $secret")
        clickNextOrContinue()
        delay(2000)

        val hasNameInput = unquote(eval("document.body.innerText.toLowerCase().indexOf('name')>=0 && !!document.querySelector('input[type=text]')")) == "true"
        if (hasNameInput) {
            fill(listOf("input[name*=name]", "input[placeholder*=Name]", "input[type=text]"), "Sahad")
            delay(500)
            clickNextOrContinue()
            delay(2000)
        }

        val totp = TotpGenerator.generate(secret)
        Logger.log("🔢 $tag TOTP: $totp")
        val filledTotp = fill(
            listOf("input[name=approvals_code]", "input[name=code]", "input[inputmode=numeric]", "input[type=tel]", "input[type=text]"),
            totp
        )
        if (!filledTotp) return null
        delay(500)
        clickNextOrContinue()
        delay(2500)

        clickText(listOf("Done", "Finish", "Close"), partial = true)
        delay(1500)
        return secret
    }

    private suspend fun stepDeleteEmail(addr: String): Boolean {
        openAccountsCenterContacts()
        clickText(listOf(addr, "@"), partial = true)
        delay(1800)

        val delClicked = clickText(listOf("Delete email", "Remove email", "Delete", "Remove"), partial = true)
        if (!delClicked) return false
        delay(1500)
        clickText(listOf("Delete", "Remove", "Continue"), partial = true)
        delay(1500)

        val hasPass = waitFor("!!document.querySelector('input[type=password]')", 10_000)
        if (hasPass) {
            fill(passSel, password)
            delay(500)
            clickNextOrContinue()
            delay(2800)
        }
        clickText(listOf("Done", "Close", "OK"), partial = true)
        Logger.log("🗑️ $tag email deleted")
        return true
    }

    private suspend fun saveDebugShot() {
        runCatching {
            val bmp = withContext(Dispatchers.Main) { CaptchaShot.capture(web) } ?: return
            FileOutputStream(File(ctx.filesDir, "debug_${displaySlot + 1}.png")).use {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    suspend fun run() {
        var success = false
        try {
            attempt("open-meta", { stepOpenMetaAuth() })
            val addr = if (manualEmail.isNotBlank()) {
                Logger.log("📧 $tag Manual Email: $manualEmail")
                manualEmail.trim()
            } else {
                mail.createInbox()
            }
            attempt("email", { stepEmail(addr) })
            delay(1500)
            if (!stepMetaSignupLoop()) {
                Logger.log("⚠️ $tag signup loop ended before code screen")
            }

            attempt("meta-code", { stepEnterMetaCode() })
            stepHandleSuspensionIfAny()
            attempt("meta-ai-login", { stepMetaAiLoginAndUsername() })

            val number = generateNumber()
            Logger.log("📱 $tag number 880$number")
            attempt("2fa-sms", { stepTwoFactorSms(number) })
            attempt("contact-add", { stepContactAddNumber(number) })

            var secret = ""
            attempt("2fa-app", {
                val k = stepTwoFactorAppAndVerify()
                if (k != null) { secret = k; true } else false
            })
            attempt("email-delete", { stepDeleteEmail(addr) })

            val line = "880$number\t$password\t$secret"
            onResult(line)
            Logger.log("🏁 $tag complete")
            success = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (running) {
                Logger.log("❌ $tag failed: ${e.message}")
                saveDebugShot()
            }
        } finally {
            solver.close()
            onFinished(success)
        }
    }
}
