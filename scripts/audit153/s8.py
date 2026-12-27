"""Reutiliza el laboratorio loopback. Solo añade estímulos y aserciones al driver de pruebas."""
from pathlib import Path
import os
import subprocess
import tempfile

base = Path("extension/tests/bridge-mv3.spec.mjs")
src = base.read_text()
def inject(anchor, body):
    global src
    assert src.count(anchor) == 1
    src = src.replace(anchor, body + "\n" + anchor)

inject("      const beforePosts = judge.submissions.length;", r"""
      const preCancel = judge.submissions.length;
      const preCandidate = bridge.state.candidates.length;
      await tab508.evaluate(() => {
        document.querySelector('form').addEventListener('submit', e => {
          e.preventDefault();
          document.body.dataset.cancelled = 'yes';
        }, {once:true});
      });
      await tab508.getByRole('button',{name:'Enviar'}).click();
      assert.equal(await tab508.evaluate(()=>document.body.dataset.cancelled),'yes');
      assert.equal(judge.submissions.length,preCancel);
      assert.equal(bridge.state.candidates.length,preCandidate);
      assert.equal(await tab508.evaluate(()=>Object.keys(sessionStorage).some(k=>k.startsWith('algora:s8:'))),false);
      // Otra pestaña de laboratorio hereda la sesión del origen, pero no la entrega del SW.
      const copied = context.waitForEvent('page');
      await tab508.evaluate(() => {
        sessionStorage.setItem('algora:s8:'+navigation.currentEntry.id,crypto.randomUUID());
        window.open('/problem/submission.php?id=90201','_blank');
      });
      const other = await copied;
      await other.waitForLoadState('domcontentloaded');
      await waitFor(async()=>serviceWorker.evaluate(async()=>{
        const all=await chrome.storage.session.get(null);
        return Object.values(all).some(x=>x?.remoteId==='90201' && x.intentId===null);
      }),{label:'copia sin entrega'});
      assert.equal(bridge.state.candidates.length,preCandidate);
      assert.equal(judge.submissions.length,preCancel);
      await other.close();
      await tab508.bringToFront();
""")
inject("      const before508 = bridge.state.candidates.length;", r"""
      const disturbed = change==='REMOVED' || change==='INVALID';
      if (disturbed) await tab508.evaluate(mode=>{
        document.querySelector('form').addEventListener('formdata',()=>{
          const key='algora:s8:'+navigation.currentEntry.id;
          if (!sessionStorage.getItem(key)) return;
          sessionStorage.setItem('test-touched','yes');
          if(mode==='REMOVED') sessionStorage.removeItem(key);
          else sessionStorage.setItem(key,crypto.randomUUID());
        },{once:true});
      },change);
""")
inject("      await waitFor(async () => bridge.state.candidates.length > before508, {", r"""
      if (disturbed) {
        assert.equal(await tab508.evaluate(()=>sessionStorage.getItem('test-touched')),'yes');
        serviceWorker=context.serviceWorkers()[0];
        await waitFor(async()=>serviceWorker.evaluate(async()=>{
          const all=await chrome.storage.session.get(null);
          return Object.values(all).some(x=>x?.remoteId==='9007199254741508');
        }),{label:'candidato tras pérdida de referencia'});
        await tab508.reload();
        await waitFor(async()=>!(await findTabEntryByProblem(serviceWorker,'508')),{label:'fin de entrega'});
        const reports=bridge.state.candidates.slice(preCandidate);
        assert.ok(reports.length<=1);
        if(reports.length) {
          assert.equal(reports[0].intentId,intentId);
          assert.equal(reports[0].change,'UNCHANGED');
        }
        assert.equal(judge.submissions.length,preCancel+1);
        assert.equal(judge.submissions.at(-1).code,code508);
        console.log(`LOSS ${name} ${change} POST=1 observed=${reports.length}`);
        await cdpS8.detach().catch(()=>{});
        await tab508.close();
        return;
      }
""")
inject("    // S9 (/statistics/submissions.php",r"""
    await checkS8('intent-508-loss',0,'REMOVED');
    await checkS8('intent-508-invalid',0,'INVALID');
""")
inject("      cdpS8.off('ServiceWorker.workerVersionUpdated', onSwS8);", r"""
      // Nueva navegación GET con referencia ficticia y posterior vuelta a la página de resultado.
      await tab508.evaluate(()=>sessionStorage.setItem('algora:s8:'+navigation.currentEntry.id,crypto.randomUUID()));
      await tab508.goto(`${judge.origin}/problem/submission.php?id=90202`);
      await waitFor(async()=>serviceWorker.evaluate(async()=>{
        const all=await chrome.storage.session.get(null);
        return Object.values(all).some(x=>x?.remoteId==='90202' && x.intentId===null);
      }),{label:'navegación posterior sin entrega'});
      await tab508.goBack();
      await tab508.waitForURL('**/submission.php?id=9007199254741508');
      await tab508.reload();
      assert.equal(judge.submissions.length,preCancel+1);
      assert.equal(bridge.state.candidates.length,preCandidate+1);
      assert.equal(bridge.state.requests.filter(r=>r.pathname.endsWith(`/${intentId}/observed`)).length,1);
      console.log(`AUDIT ${name} ${change} ${delay}ms cancel=0 clone=0 POST=1 observed=1 navigation+reload=0`);
""")
inject("    await popupRehyd.close();", r"""
    const pair = () => popupRehyd.evaluate(()=>chrome.runtime.sendMessage({type:'PAIR',pairingCode:'LAB-1234'}));
    for (const [status, code] of [[429,'demasiadas_solicitudes'],[401,'no_autorizado']]) {
      assert.equal((await pair()).ok,true);
      bridge.state.nextStatusOverride=status;
      bridge.state.nextErrorBodyOverride={code};
      const failed=await Promise.race([pair(),new Promise(resolve=>setTimeout(()=>resolve({ok:false,error:'PENDING'}),12000))]);
      assert.equal(bridge.state.nextStatusOverride,null);
      const local=await popupRehyd.evaluate(()=>chrome.runtime.sendMessage({type:'STATUS'}));
      assert.equal(failed.ok,false);
      assert.equal(bridge.state.paired,true);
      console.log(`PAIR ${name} ${status} ${code} => ${failed.error} local=${local.paired} previousMock=true`);
    }
""")
inject("    // S9 (/statistics/submissions.php", r"""
    async function checkNativeDuplicateAndReplay() {
      serviceWorker = context.serviceWorkers()[0] || serviceWorker;
      const problemId = '508';
      const intentId = 'intent-508-native-replay';
      const code508 = 'int main() { /* NATIVE-DUPLICATE */ return 0; }';
      judge.s8.delay = 0;
      bridge.state.intents.set(intentId, {
        id: intentId, problemId, language: 'CPP', version: 1, sourceCode: code508,
      });
      const tab = await context.newPage();
      await tab.goto(`${judge.origin}/problem/send.php?id=${problemId}`, {waitUntil: 'domcontentloaded'});
      await waitFor(async () => (await findTabEntryByProblem(serviceWorker, problemId))?.pageState === 'FORM_READY',
        {label: '508 native FORM_READY'});
      const entry = await findTabEntryByProblem(serviceWorker, problemId);
      const sendEntryId = await tab.evaluate(() => navigation.currentEntry.id);
      bridge.state.pendingIntent = {id: intentId, problemId: 508, language: 'CPP', state: 'PREPARED', version: 1};
      const popup = await attachPopupDriver(context, tab, serviceWorker, extensionId);
      await popup.evaluate(async () => chrome.runtime.sendMessage({type: 'FETCH_PENDING'}));
      const deliveredResponse = await popup.evaluate(async ({intentId, tabId}) => chrome.runtime.sendMessage({
        type: 'DELIVER_INTENT', intentId, tabId, acknowledgeDisclosure: true,
      }), {intentId, tabId: entry.tabId});
      await popup.close();
      assert.equal(deliveredResponse.ok, true);
      const delivered = await serviceWorker.evaluate(async (tabId) => {
        const all = await chrome.storage.session.get(null);
        return all[`session:tab:${tabId}`];
      }, entry.tabId);
      assert.equal(delivered.state, 'DELIVERED');
      const validReceipt = delivered.receipts.UNCHANGED;
      assert.match(validReceipt, /^[0-9a-f-]{36}$/);
      assert.equal(await tab.evaluate((id) => sessionStorage.getItem(`algora:s8:${id}`),
        sendEntryId), null);

      async function duplicateNative(tabId, label) {
        const pagePromise = context.waitForEvent('page', {timeout: 8000});
        const duplicate = await serviceWorker.evaluate(async (id) => {
          const created = await chrome.tabs.duplicate(id);
          return {id: created.id, url: created.url};
        }, tabId);
        const page = await pagePromise;
        await page.waitForLoadState('domcontentloaded').catch(() => {});
        await waitFor(async () => page.url().includes('/problem/'), {label: `duplicada ${label}`});
        console.log(`DUP ${name} ${label} tab=${duplicate.id} path=${new URL(page.url()).pathname}`);
        return page;
      }

      const beforePosts = judge.submissions.length;
      const beforeCandidates = bridge.state.candidates.length;
      const duplicateSend = await duplicateNative(entry.tabId, 'send-before-submit');
      await duplicateSend.waitForTimeout(500);
      assert.equal(judge.submissions.length, beforePosts);
      assert.equal(bridge.state.candidates.length, beforeCandidates);
      await duplicateSend.close();
      await tab.bringToFront();

      await tab.getByRole('button', {name: 'Enviar'}).click();
      await tab.waitForURL('**/submission.php?id=9007199254741508');
      await waitFor(async () => bridge.state.candidates.length > beforeCandidates,
        {label: '508 candidato correlacionado'});
      assert.equal(judge.submissions.length, beforePosts + 1);
      assert.equal(bridge.state.candidates.at(-1).intentId, intentId);
      assert.equal(bridge.state.candidates.at(-1).change, 'UNCHANGED');
      assert.equal(bridge.state.candidates.at(-1).receipt, undefined);

      const duplicateResult = await duplicateNative(entry.tabId, 'result-after-submit');
      await duplicateResult.waitForTimeout(500);
      assert.equal(judge.submissions.length, beforePosts + 1);
      assert.equal(bridge.state.candidates.length, beforeCandidates + 1);
      await duplicateResult.close();

      await tab.goBack();
      await tab.waitForURL('**/send.php?id=508');
      await tab.waitForTimeout(300);
      const replayEntryId = await tab.evaluate((receipt, fallback) => {
        const current = navigation.currentEntry.id || fallback;
        sessionStorage.setItem(`algora:s8:${current}`, receipt);
        return current;
      }, {receipt: validReceipt, fallback: sendEntryId});
      await tab.evaluate(() => { location.href = '/problem/submission.php?id=90210'; });
      await tab.waitForURL('**/submission.php?id=90210');
      await waitFor(async () => serviceWorker.evaluate(async () => {
        const all = await chrome.storage.session.get(null);
        return Object.values(all).some((value) => value?.remoteId === '90210');
      }), {label: 'replay 90210 procesado sin correlación'});
      await tab.waitForTimeout(500);
      assert.equal(judge.submissions.length, beforePosts + 1);
      assert.equal(bridge.state.candidates.length, beforeCandidates + 1);
      assert.equal(bridge.state.candidates.filter((candidate) => candidate.intentId === intentId).length, 1);
      assert.equal(bridge.state.requests.filter((request) =>
        request.pathname.endsWith(`/${intentId}/observed`)).length, 1);
      assert.equal(bridge.state.candidates.some((candidate) => candidate.remoteId === '90210'), false);
      console.log(`NATIVE ${name} duplicateSend=0 duplicateResult=0 POST=1 observed=1 replayEntry=${replayEntryId === sendEntryId} replay90210=0`);
      await tab.close();
    }
    await checkNativeDuplicateAndReplay();
""")
with tempfile.NamedTemporaryFile(mode="w",dir=base.parent,suffix=".mjs") as test:
    test.write(src)
    test.flush()
    subprocess.run(["node",test.name],check=True,timeout=240,
                   env=dict(HOME=os.environ["HOME"],PATH=os.environ["PATH"],ALGORA_REQUIRE_BRAVE="1"))
