package com.sahad.metacreator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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
    private val clearGate: ClearGate,
    private val onClearAllCookies: suspend () -> Unit,
    private val onResult: (String) -> Unit,
    private val onFinished: (Boolean) -> Unit
) {
    @Volatile private var running = true
    private val tag = "A${displaySlot + 1}"
    private val solver = CaptchaSolver()

    fun stop() { running = false }

    private suspend fun eval(js: String): String {
        if (!running) return ""
        return withContext(Dispatchers.Main) {
            if (!running) return@withContext ""
            suspendCancellableCoroutine { c ->
                val ok = runCatching {
                    web.evaluateJavascript(js) { r -> if (c.isActive) c.resume(r ?: "") }
                }.isSuccess
                if (!ok && c.isActive) c.resume("")
            }
        }
    }

    private fun unquote(s: String) = s.trim().removeSurrounding("\"")

    private suspend fun waitFor(js: String, timeoutMs: Long = 30_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!running) return false
            if (unquote(eval(js)) == "true") return true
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
                  el.scrollIntoView({block:'center'});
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
                  if(partial){
                    if(t.toLowerCase().indexOf(want[j].toLowerCase())>=0) return true;
                  } else {
                    if(t===want[j]) return true;
                  }
                }
                return false;
              }
              function pickBest(sel){
                var els=document.querySelectorAll(sel);
                var best=null;
                var bestLen=999999;
                for(var i=0;i<els.length;i++){
                  var el=els[i];
                  var r=el.getBoundingClientRect();
                  if(r.width<=0 || r.height<=0) continue;
                  var t=(el.innerText||'').trim();
                  if(!t || t.length>200) continue;
                  if(matches(t) && t.length<bestLen){
                    best=el;
                    bestLen=t.length;
                  }
                }
                return best;
              }
              var target=pickBest('a,button,[role=button],[role=link]') || pickBest('span,div,p,label');
              if(!target) return false;
              var clickable=target.closest('a,button,[role=button],[role=link]') || target;
              clickable.scrollIntoView({block:'center'});
              clickable.click();
              return true;
            })()
        """
        return unquote(eval(js)) == "true"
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
        "input[type=email]", "input[name=email]",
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
        "button[type=submit]", "div[role=button][aria-label=Next]"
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
        delay(1000)
        if (unquote(eval(emailReadyJs)) != "true") {
            val clicked = clickText(listOf("Use mobile number or email address", "Use email", "Continue with email"), partial = true)
            if (clicked) Logger.log("👆 $tag clicked email signup option")
            delay(2000)
            if (unquote(eval(emailReadyJs)) != "true") {
                clickText(listOf("Use email", "Email", "Sign up with email"), partial = true)
                delay(1500)
            }
        }
        return waitFor(emailReadyJs, 20_000)
    }

    private suspend fun stepEmail(addr: String): Boolean {
        if (!fill(emailSel, addr)) return false
        delay(600)
        return click(submitSel) || clickText(listOf("Continue", "Next"))
    }

    private suspend fun stepGetStarted(): Boolean {
        val ready = waitFor(
            "document.body.innerText.toLowerCase().indexOf('get started')>=0 || " +
                    "!!document.querySelector('select,input[type=date],input[type=password]')",
            20_000
        )
        if (!ready) return false
        val hasGetStarted = unquote(eval("document.body.innerText.toLowerCase().indexOf('get started')>=0")) == "true"
        if (hasGetStarted) {
            val clicked = clickText(listOf("Get started", "Create account"), partial = true)
            if (clicked) {
                Logger.log("👉 $tag clicked Get started")
                delay(2000)
            }
            return clicked
        }
        return true
    }

    private suspend fun stepBirthday(): Boolean {
        if (unquote(eval("document.body.innerText.toLowerCase().indexOf('get started')>=0")) == "true") {
            clickText(listOf("Get started"), partial = true)
            delay(2000)
        }
        val day = Random.nextInt(1, 29)
        val month = Random.nextInt(1, 13)
        val year = Random.nextInt(1980, 2005)
        val isoDate = "$year-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"

        val ready = waitFor(
            "!!document.querySelector('#day,select[name=birthday_day],select,input[type=date],input[placeholder*=Year],input[placeholder*=YYYY],input[name*=year]')",
            15_000
        )
        if (!ready) {
            val preview = unquote(eval("(document.body.innerText||'').replace(/\\s+/g,' ').trim().slice(0,90)"))
            if (preview.isNotBlank()) Logger.log("📄 $tag page: $preview")
            return false
        }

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
            val dOk = fill(listOf("input[name*=day]", "input[placeholder*=Day]", "input[placeholder*=DD]"), day.toString())
            val mOk = fill(listOf("input[name*=month]", "input[placeholder*=Month]", "input[placeholder*=MM]"), month.toString())
            val yOk = fill(listOf("input[name*=year]", "input[placeholder*=Year]", "input[placeholder*=YYYY]"), year.toString())
            ok = dOk && mOk && yOk
        }

        Logger.log("🎂 $tag $day/$month/$year (ok=$ok)")
        if (!ok) return false
        delay(500)
        return click(submitSel) || clickText(listOf("Continue", "Next"))
    }

    private suspend fun stepPassword(): Boolean {
        val ready = waitFor("!!document.querySelector('input[type=password],input[name=password],#password_step_input')", 20_000)
        if (!ready) return false
        if (!fill(passSel, password)) return false
        delay(500)
        return click(submitSel) || clickText(listOf("Continue", "Next"))
    }

    private suspend fun stepConfirmSuggestedUsername(): Boolean {
        delay(1500)
        return clickText(listOf("Confirm", "Continue", "Next", "Sign up")) || click(submitSel)
    }

    private suspend fun stepMetaCodeWait(): Boolean {
        val came = waitFor(
            "(document.body.innerText.toLowerCase().indexOf('code')>=0 " +
                    "&& document.body.innerText.toLowerCase().indexOf('email')>=0) || " +
                    "!!document.querySelector('input[maxlength=\"1\"],input[name=code]')",
            30_000
        )
        if (came) Logger.log("📩 $tag Meta AI code page reached (skipping code)")
        return came
    }

    private suspend fun stepMuseEmail(addr: String): Boolean {
        withContext(Dispatchers.Main) { web.loadUrl(Config.MUSE_URL) }
        val loaded = waitFor("document.readyState==='complete'", 30_000)
        if (!loaded) return false
        delay(1200)
        if (unquote(eval(emailReadyJs)) != "true") {
            clickText(listOf("Continue with email", "Sign in", "Log in", "Use email"), partial = true)
            delay(1500)
        }
        val ready = waitFor(emailReadyJs, 25_000)
        if (!ready) return false
        if (!fill(emailSel, addr)) return false
        delay(600)
        return click(submitSel) || clickText(listOf("Continue", "Next"))
    }

    private suspend fun stepCode(): Boolean {
        val code = mail.pollForCode() ?: return false
        if (!running) return false
        Logger.log("🔑 $tag code $code")
        val boxes = unquote(eval("document.querySelectorAll('input[maxlength=\"1\"]').length"))
            .toIntOrNull() ?: 0
        if (boxes >= 4) {
            for ((i, ch) in code.withIndex()) {
                eval("""
                    (function(){
                      var els=document.querySelectorAll('input[maxlength="1"]');
                      var el=els[$i]; if(!el) return false;
                      el.focus();
                      var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');
                      if(d&&d.set) d.set.call(el,'$ch'); else el.value='$ch';
                      el.dispatchEvent(new Event('input',{bubbles:true}));
                      el.dispatchEvent(new Event('change',{bubbles:true}));
                      return true;
                    })()
                """)
                delay(150)
            }
            delay(800)
            click(submitSel) || clickText(listOf("Continue", "Next"))
            return true
        }
        if (!fill(listOf("input[name=confirmation_code]", "input[name=code]",
                "input[inputmode=numeric]", "input[type=tel]"), code)) return false
        delay(500)
        return click(submitSel) || clickText(listOf("Continue", "Next"))
    }

    private suspend fun stepSuspensionContinue(): Boolean {
        val seen = waitFor("document.body.innerText.toLowerCase().indexOf('suspend')>=0", 30_000)
        if (!seen) return false
        Logger.log("⛔ $tag suspended")
        return clickText(listOf("Continue", "Next"))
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
                    || document.querySelector('img[alt*=aptcha]');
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
        val crop = captureCaptchaBitmap() ?: return false
        val digits = solver.solve(crop)
        if (digits == null) {
            Logger.log("🤖 $tag OCR miss")
            clickText(listOf("Get a new code", "Try another"))
            delay(1500)
            return false
        }
        Logger.log("🤖 $tag OCR -> $digits")
        val filled = fill(listOf("input[name=captcha_response]", "input[name=captcha]",
            "input[inputmode=numeric]", "input[type=text]"), digits)
        delay(400)
        val submitted = click(submitSel) || clickText(listOf("Continue", "Next", "Submit"))
        delay(2500)
        val stillCaptcha = unquote(eval("!!document.querySelector('img[src^=\"data:image\"]')")) == "true"
        if (stillCaptcha) {
            clickText(listOf("Get a new code", "Try another"))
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
                clickText(listOf("Upload", "Choose file", "Add photo"))
        if (!clicked) return false
        delay(4000)
        clickText(listOf("Continue", "Next", "Submit"))
        return true
    }

    private suspend fun stepRestored(): Boolean {
        val ok = waitFor("document.body.innerText.toLowerCase().indexOf('restored')>=0", 60_000)
        if (ok) Logger.log("✅ $tag restored")
        return ok
    }

    private fun generateNumber(): String =
        "19" + (0 until 8).joinToString("") { Random.nextInt(0, 10).toString() }

    private suspend fun stepPhone(number: String): Boolean {
        val ok = clickText(listOf("SMS", "Phone number", "Text message", "Add phone number"), partial = true)
        delay(2500)
        if (!ok) return false
        if (!fill(listOf("input[name=phone_number]", "input[type=tel]",
                "input[inputmode=numeric]"), number)) return false
        delay(600)
        return click(submitSel) || clickText(listOf("Continue", "Next"))
    }

    private suspend fun stepContactInfo(number: String): Boolean {
        withContext(Dispatchers.Main) { web.loadUrl("https://www.facebook.com/settings?tab=contact") }
        delay(4000)
        val ok = clickText(listOf("Add mobile number", "Add phone number", "Add new number"), partial = true)
        delay(2000)
        if (!ok) return false
        if (!fill(listOf("input[type=tel]", "input[inputmode=numeric]"), number)) return false
        delay(500)
        return clickText(listOf("Add", "Save", "Continue", "Next"))
    }

    private suspend fun stepExtractSecret(): String? {
        withContext(Dispatchers.Main) {
            web.loadUrl("https://www.facebook.com/settings?tab=security&section=two_factor")
        }
        delay(5000)
        clickText(listOf("Authenticator app", "Authentication app"), partial = true)
        delay(2500)
        clickText(listOf("Can't scan QR code?", "Can't scan"), partial = true)
        delay(2000)
        val body = unquote(eval("""
            (function(){
              var els=document.querySelectorAll('div,span,code,pre,kbd');
              for(var i=0;i<els.length;i++){
                var t=(els[i].innerText||'').trim().replace(/\s+/g,'');
                if(/^[A-Z2-7]{16,64}$/.test(t)){
                  return t;
                }
              }
              return '';
            })()
        """))
        val key = if (body.isNotBlank()) body else null
        if (key != null) Logger.log("🔐 $tag secret $key")
        return key
    }

    private suspend fun stepVerifyTotp(secret: String): Boolean {
        fill(listOf("input[name*=name]", "input[placeholder*=Name]", "input[type=text]"), "Sahad")
        delay(300)
        val code = TotpGenerator.generate(secret)
        val filled = fill(listOf("input[name=approvals_code]", "input[name=code]",
            "input[inputmode=numeric]", "input[type=text]"), code)
        delay(400)
        return filled && (clickText(listOf("Verify", "Done", "Continue", "Next")) || click(submitSel))
    }

    private suspend fun stepDeleteEmail(): Boolean {
        withContext(Dispatchers.Main) { web.loadUrl("https://www.facebook.com/settings?tab=contact") }
        delay(4000)
        val ok = clickText(listOf("Remove email", "Delete email", "Remove"), partial = true)
        delay(1500)
        if (!ok) return false
        fill(passSel, password)
        delay(400)
        return clickText(listOf("Remove", "Confirm", "Save", "Delete"))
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
            val addr = mail.createInbox()
            attempt("email", { stepEmail(addr) })
            attempt("get-started", { stepGetStarted() })
            attempt("birthday", { stepBirthday() })
            attempt("password", { stepPassword() })
            attempt("username", { stepConfirmSuggestedUsername() })

            runCatching { stepMetaCodeWait() }
            delay(1200)
            Logger.log("⏳ $tag waiting for batch data clear")
            clearGate.arriveAndWait(slotIndex, onClearAllCookies)
            Logger.log("🧹 $tag cleared, switching to Muse AI")

            attempt("muse", { stepMuseEmail(addr) })
            attempt("code", { stepCode() })
            attempt("suspension", { stepSuspensionContinue() })

            var captchaOk = false
            repeat(Config.CAPTCHA_MAX_TRIES) {
                if (!running) throw FlowError("stopped")
                if (solveCaptchaOnce()) { captchaOk = true; return@repeat }
            }
            if (!captchaOk) Logger.log("⚠️ $tag captcha unresolved, continuing")

            attempt("selfie", { stepSelfie() })
            attempt("restored", { stepRestored() })

            val number = generateNumber()
            Logger.log("📱 $tag number +880$number")
            attempt("phone", { stepPhone(number) })
            attempt("contact", { stepContactInfo(number) })

            var secret = ""
            attempt("secret", {
                val k = stepExtractSecret()
                if (k != null) { secret = k; true } else false
            })
            attempt("totp", { stepVerifyTotp(secret) })
            attempt("email-delete", { stepDeleteEmail() })

            val line = "+880$number\t$password\t$secret"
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
            runCatching { clearGate.dropOut(slotIndex, onClearAllCookies) }
            solver.close()
            onFinished(success)
        }
    }
}
