// Sin red. Una instancia del módulo por caso; almacenamiento y respuesta inmediatos.
import {readFile} from 'node:fs/promises';
import {setImmediate as tick} from 'node:timers/promises';
import assert from 'node:assert/strict';
const js = new URL('../../extension/src/service_worker.js',import.meta.url);
const source = (await readFile(js,'utf8')).replace("'./protocol.js'",JSON.stringify(new URL('./protocol.js',js).href));
const config={bridgeOrigin:'http://127.0.0.1:8741'};
const listener={addListener(){}};
let serial=0, pending=0, unconfirmed=0;
for(const op of ['pair','unlink','pending']) {
  for(const [status,code] of [[401,'no_autorizado'],[403,'puente_desactivado'],[409,'perfil_cambiado'],
      [409,'espacio_cambiado'],[409,'nonce_repetido'],[409,'reclamo_rechazado'],[429,'demasiadas_solicitudes'],
      ...(op==='unlink'?[[0,'expired'],[204,'ok']]:[])]) {
    let cleared=false, requests=0;
    const area={
      async setAccessLevel(){}, async clear(){cleared=true;},
      async get(){return {'session:pairing':{...config,bearerToken:'test',pairEpoch:1,
        expiresAt:new Date(Date.now()+(status?60000:-1000)).toISOString()}};}
    };
    globalThis.chrome={storage:{local:area,session:area},tabs:{onRemoved:listener},
      runtime:{onInstalled:listener,onStartup:listener,onMessage:listener}};
    globalThis.fetch=async()=>{
      requests++;
      return new Response(status===204?null:JSON.stringify({code}),{status});
    };
    const body=source+'\nexport {handlePair,handleUnlink,handleFetchPending};\n//'+serial++;
    const sw=await import('data:text/javascript;base64,'+Buffer.from(body).toString('base64'));
    const result=op==='pair'?sw.handlePair(config,{pairingCode:'test'}):
      op==='unlink'?sw.handleUnlink(config):sw.handleFetchPending(config);
    // Los dobles no programan temporizadores. Drenar promesas y dar margen al stream de Response.
    const r=await Promise.race([result,(async()=>{for(let i=0;i<10;i++) await tick();return null;})()]);
    assert.equal(requests,status?1:0);
    console.log(op,status,code,r?.error??(r?.ok?'OK':'PENDING'),`clear=${cleared}`);
    if(!r) pending++;
    if(op==='unlink' && status===429 && r?.ok) unconfirmed++;
    if(op==='pending') assert.ok(r);
    if(status===204) assert.ok(r?.ok && cleared);
  }
}
console.log(`Unresolved: ${pending}/${serial}; unlink OK on 429: ${unconfirmed}`);
if(pending || unconfirmed) process.exitCode=1;
