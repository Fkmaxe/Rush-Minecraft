// Real Minecraft 1.9.4 clients; only used against the isolated localhost test proxy.
const mineflayer = require('../.cache/bots/node_modules/mineflayer');
const readline = require('node:readline');
const bots = {};
const output = (data) => process.stdout.write(JSON.stringify(data)+'\n');
for (const name of ['RushBotA','RushBotB']) {
  // Positions are controlled by test-console teleports. Mineflayer 4.33's legacy
  // physics emits NaN positions here; do not confuse this with server PvP physics.
  const bot = mineflayer.createBot({host:'127.0.0.1',port:Number(process.argv[2]),username:name,auth:'offline',version:'1.9.4',hideErrors:true,physicsEnabled:false});
  bots[name]=bot;
  const write=bot._client.write.bind(bot._client);
  bot._client.write=(packet,data)=> {
    if(['position','position_look','look'].includes(packet) && Object.values(data).some(v=>typeof v==='number'&&!Number.isFinite(v)))
      output({event:'error',name,error:'Non-finite bot movement',packet,data,position:bot.entity?.position,attributes:bot.entity?.attributes});
    return write(packet,data);
  };
  const TradeItem=require('../.cache/bots/node_modules/prismarine-item')(bot.registry);
  bot._client.on('MC|TrList',packet=>{
    const w=bot.currentWindow;if(!w||packet.windowId!==w.id)return;
    w.trades=packet.trades.map(t=>{
      const a=TradeItem.fromNotch(t.inputItem1||{blockId:-1}),b=t.hasItem2?TradeItem.fromNotch(t.inputItem2||{blockId:-1}):null;
      return {...t,inputItem1:a,inputItem2:b,outputItem:TradeItem.fromNotch(t.outputItem||{blockId:-1}),hasItem2:!!b,realPrice:a.count};
    });
  });
  bot.on('spawn',()=>{bot.inventory.requiresConfirmation=false;output({event:'spawn',name});});
  bot.on('actionBar',message=>{bot.lastActionBar=message.toString();});
  bot.on('messagestr',message=>output({event:'chat',name,message}));
  bot.on('kicked',reason=>output({event:'kicked',name,reason}));
  bot.on('error',error=>output({event:'error',name,error:String(error)}));
  bot.on('windowOpen',w=>{
    // Predict merchant clicks as the vanilla client does instead of waiting for
    // each transaction ACK (ViaVersion did not translate them when the servers
    // ran 1.21; Paper 1.9.4 sends them). Purchases and inventories are verified
    // server-side in the smoke assertions.
    if(w.type==='minecraft:villager')w.requiresConfirmation=false;
    output({event:'window',name,title:w.title});
  });
}
readline.createInterface({input:process.stdin}).on('line', async line=> {
  let req;
  try {
    req=JSON.parse(line);const bot=bots[req.name || 'RushBotA'];
    let result;
    if(req.action==='chat'){bot.chat(req.message);result=true;}
    if(req.action==='state') result={position:bot.entity.position,health:bot.health,actionBar:bot.lastActionBar,items:bot.inventory.items().map(i=>({name:i.name,count:i.count,slot:i.slot,nbt:i.nbt,metadata:i.metadata})),armor:bot.inventory.slots.slice(5,9).map(i=>i&&({name:i.name,nbt:i.nbt})),window:bot.currentWindow?.title,windowType:bot.currentWindow?.type,tradeCount:bot.currentWindow?.trades?.length,windowSlots:bot.currentWindow?.slots.slice(0,3).map(i=>i&&({name:i.name,count:i.count})),cursor:bot.currentWindow?.selectedItem?.name};
    if(req.action==='click'){await bot.clickWindow(req.slot,req.button||0,req.mode||0);result=true;}
    if(req.action==='tradeSelect'){bot._client.writeChannel('MC|TrSel',req.index);result=true;}
    if(req.action==='trade'){
      const w=bot.currentWindow,t=w.trades[req.index];
      bot._client.writeChannel('MC|TrSel',req.index);
      // 1.9 merchants never fill the inputs on selection (1.21 ones did, through
      // ViaVersion): give the server a moment, then move the missing payment.
      await new Promise(resolve=>setTimeout(resolve,300));
      for(const [slot,input] of [[0,t.inputItem1],[1,t.inputItem2]]){
        if(!input)continue;
        const missing=input.count-(w.slots[slot]?.count||0);
        if(missing>0)await bot.transfer({window:w,itemType:input.type,metadata:input.metadata,count:missing,sourceStart:w.inventoryStart,sourceEnd:w.inventoryEnd,destStart:slot,destEnd:slot+1});
      }
      await new Promise(resolve=>setTimeout(resolve,200));
      await bot.putAway(2);result=true;
    }
    if(req.action==='deposit'){
      const w=bot.currentWindow,item=w.slots.slice(w.inventoryStart,w.inventoryEnd).find(i=>i?.name===req.item);
      if(!item)throw new Error('Missing input '+req.item);
      await bot.transfer({window:w,itemType:item.type,metadata:item.metadata,count:req.count,sourceStart:w.inventoryStart,sourceEnd:w.inventoryEnd,destStart:req.slot,destEnd:req.slot+1});result=true;
    }
    if(req.action==='close'){if(bot.currentWindow)bot.closeWindow(bot.currentWindow);result=true;}
    if(req.action==='attack') {
      const target=bot.players[req.target]?.entity;if(!target)throw new Error('Target not visible');
      await bot.lookAt(target.position.offset(0,1.5,0));bot.attack(target);result=true;
    }
    if(req.action==='dig') {
      const Vec3=require('../.cache/bots/node_modules/vec3').Vec3;
      const block=bot.blockAt(new Vec3(...req.position));if(!block)throw new Error('Block not loaded');
      bot.entity.onGround=true;bot._client.write('flying',{onGround:true});
      await bot.dig(block);result={block:block.name};
    }
    if(req.action==='equip'){const item=bot.inventory.items().find(i=>i.name===req.item);if(!item)throw new Error('Missing '+req.item);await bot.equip(item,req.destination||'hand');result=true;}
    if(req.action==='ground'){bot.entity.onGround=true;bot._client.write('flying',{onGround:true});result=true;}
    if(req.action==='sprint'){bot._client.write('entity_action',{entityId:bot.entity.id,actionId:3,jumpBoost:0});result=true;}
    if(req.action==='block'||req.action==='place'){
      const Vec3=require('../.cache/bots/node_modules/vec3').Vec3;const block=bot.blockAt(new Vec3(...req.position));
      if(!block)throw new Error('Block not loaded');
      if(req.action==='place')await bot.placeBlock(block,new Vec3(...(req.face||[0,1,0])));
      result={name:block.name};
    }
    if(req.action==='ignite'){
      const Vec3=require('../.cache/bots/node_modules/vec3').Vec3;
      await bot.activateBlock(bot.blockAt(new Vec3(...req.position)));result=true;
    }
    if(req.action==='toss'){const item=bot.inventory.items().find(i=>i.name===req.item);if(!item)throw new Error('Missing '+req.item);await bot.equip(item,'hand');bot._client.write('block_dig',{status:3,location:{x:0,y:0,z:0},face:0});result=true;}
    if(req.action==='throw') {await bot.lookAt(bot.entity.position.offset(0,-1,0),true);bot.activateItem();result=true;}
    if(req.action==='moveTo') {
      bot._client.write('position',{x:req.position[0],y:req.position[1],z:req.position[2],onGround:false});result=true;
    }
    if(req.action==='npc') {
      const target=Object.values(bot.entities).find(e=>e.name==='Villager' && Math.hypot(e.position.x-req.position[0],e.position.z-req.position[2])<0.2);
      if(!target)throw new Error('NPC not visible');await bot.lookAt(target.position.offset(0,1.5,0));bot.activateEntity(target);result=true;
    }
    if(req.action==='entities') result=Object.values(bot.entities).map(e=>({name:e.name,position:e.position,metadata:e.metadata}));
    if(req.action==='players') result=Object.keys(bot.players);
    if(req.action==='reconnect'){const again=mineflayer.createBot({host:'127.0.0.1',port:Number(process.argv[2]),username:req.name,auth:'offline',version:'1.9.4',hideErrors:true,physicsEnabled:false});
      result=await new Promise(done=>{again.once('spawn',()=>{again.quit();done('spawned');});again.once('kicked',r=>done('kicked:'+r));again.once('error',e=>done('error:'+e));setTimeout(()=>done('timeout'),15000);});}
    if(req.action==='quit'){for(const b of Object.values(bots))b.quit();setTimeout(()=>process.exit(0),500);result=true;}
    output({id:req.id,result});
  } catch(error){output({id:req?.id,error:String(error)});}
});
