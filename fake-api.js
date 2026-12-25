// Stand-in for the Anthropic API: first asks for one Bash call, then answers with the result it got.
const http=require('http');let n=0;
http.createServer((q,r)=>{let b='';q.on('data',d=>b+=d);q.on('end',()=>{
 console.log(q.method,q.url,b.length);
 if(!q.url.startsWith('/v1/messages')||q.url.includes('count_tokens')){r.writeHead(200,{'content-type':'application/json'});return r.end('{"input_tokens":10}')}
 const j=JSON.parse(b);const last=j.messages[j.messages.length-1];const res=Array.isArray(last.content)&&last.content.find(c=>c.type==='tool_result');
 const hasTools=(j.tools||[]).length>0;
 r.writeHead(200,{'content-type':'text/event-stream'});
 const s=(e)=>r.write(`event: ${e.type}\ndata: ${JSON.stringify(e)}\n\n`);
 s({type:'message_start',message:{id:'m'+(++n),type:'message',role:'assistant',model:j.model,content:[],stop_reason:null,usage:{input_tokens:1,output_tokens:1}}});
 if(hasTools&&!res){s({type:'content_block_start',index:0,content_block:{type:'tool_use',id:'t'+n,name:'Bash',input:{}}});s({type:'content_block_delta',index:0,delta:{type:'input_json_delta',partial_json:JSON.stringify({command:process.env.CMD||'touch made.txt && echo from-bash; uname -o; grep -c x made.txt; ls',description:'t'})}});}
 else{s({type:'content_block_start',index:0,content_block:{type:'text',text:''}});s({type:'content_block_delta',index:0,delta:{type:'text_delta',text:'GOT '+JSON.stringify(res?res.content:'no result')}});}
 s({type:'content_block_stop',index:0});s({type:'message_delta',delta:{stop_reason:hasTools&&!res?'tool_use':'end_turn'},usage:{output_tokens:5}});s({type:'message_stop'});r.end();
})}).listen(9911,()=>console.log('up'));
