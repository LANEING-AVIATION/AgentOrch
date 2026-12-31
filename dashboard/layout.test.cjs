const assert=require('node:assert/strict');
const {calculateTopology,points,externalClusterEndpoint,subnetFrames,subnetCornerRadii}=require('./layout.js');
function check(nodes,edges,state,root){
 const result=calculateTopology(nodes,edges,state,root);
 assert.equal(result.diagnostics.routed,edges.length);
 const byId=new Map(result.nodes.map(n=>[n.id,n]));
 assert.equal(byId.get(root).x,Math.min(...result.nodes.map(n=>n.x)));
 for(const {edge,arc,points:ends} of result.paths){
  const from=byId.get(edge.from),to=byId.get(edge.to);
  const rightward=from.x<=to.x;
  assert.equal(ends[0].x,from.x+(rightward?1:-1)*(from.card_width||190)/2);
  assert.equal(ends[1].x,to.x+(rightward?-1:1)*(to.card_width||190)/2);
  assert(arc.radius>0&&arc.length>0);
  assert(Math.abs(arc.delta)<160*Math.PI/180,`${edge.id} exceeds 160 degrees`);
  const sign=Math.sign(arc.delta);
  assert(-Math.sin(arc.start)*sign>=.5,`${edge.id} start tangent`);
  assert(-Math.sin(arc.start+arc.delta)*sign>=.5,`${edge.id} end tangent`);
  for(const p of points(arc,3))for(const n of result.nodes){
   if(n.id===edge.from||n.id===edge.to)continue;
   const left=n.x-(n.card_width||190)/2-9,right=n.x+(n.card_width||190)/2+9;
   const top=n.y-(n.card_height||178)/2-9,bottom=n.y+(n.card_height||178)/2+9;
   assert(p.x<=left||p.x>=right||p.y<=top||p.y>=bottom,
    `${edge.id} intersects ${n.id}`);
  }
 }
 return result;
}
const nodes=['a','b','c','d'].map(id=>({id,name:id}));
const chain=[['a','b'],['b','c']].map(([from,to])=>({id:from+to,from,to,direction:'forward'}));
const status={routes:{ab:'online',bc:'online'}};
check(nodes.slice(0,3),chain,status,'a');
const fork=[...chain,{id:'bd',from:'b',to:'d',direction:'forward'}];
check(nodes,fork,{routes:{ab:'online',bc:'online',bd:'online'}},'a');
const bidirectional=check(nodes.slice(0,2),
 [{id:'ab',from:'a',to:'b'},{id:'ba',from:'b',to:'a'}],status,'a');
assert.equal(bidirectional.paths[0].arc.cx,bidirectional.paths[1].arc.cx);
assert.equal(bidirectional.paths[0].arc.cy,bidirectional.paths[1].arc.cy);
assert.equal(Math.abs(bidirectional.paths[0].offset-bidirectional.paths[1].offset),5);
const familyNodes=[{id:'root'},{id:'relay'},{id:'host',child_count:1},
 {id:'vm',parent:'host'},{id:'manager',cluster:'c',child_count:2},
 {id:'member1',cluster:'c'},{id:'member2',cluster:'c'},{id:'outsider'}];
const familyEdges=[['root','relay'],['relay','host'],['host','vm'],
 ['relay','manager'],['manager','member1'],['manager','member2'],
 ['root','outsider']].map(([from,to])=>({id:from+'>'+to,from,to}));
check(familyNodes,familyEdges,{routes:{}},'root');
const clusterNodes=new Map([
 {id:'vps'}, {id:'cluster',type:'cluster'},
 {id:'manager',parent:'cluster'}, {id:'member',parent:'manager'}
].map(n=>[n.id,n]));
const lookup=id=>clusterNodes.get(id);
assert.equal(externalClusterEndpoint('manager','vps',lookup),'cluster');
assert.equal(externalClusterEndpoint('member','vps',lookup),'cluster');
assert.equal(externalClusterEndpoint('manager','member',lookup),null);
assert.equal(externalClusterEndpoint('vps','manager',lookup),null);
const columnNodes=[{id:'root'},{id:'cluster',type:'cluster'},
 {id:'manager',parent:'cluster',cluster:'school',child_count:4},
 ...['m1','m2','m3','m4'].map(id=>({id,parent:'manager',cluster:'school'}))];
const columnEdges=[{id:'entry',from:'root',to:'cluster'},
 {id:'manage',from:'cluster',to:'manager'},
 ...['m1','m2','m3','m4'].map(id=>({id:'to'+id,from:'manager',to:id}))];
const columnResult=check(columnNodes,columnEdges,{routes:{}},'root');
assert.equal(new Set(columnResult.nodes.filter(n=>n.parent==='manager').map(n=>n.x)).size,1);
const grouped=[{id:'local'},{id:'relay'},
 {id:'campus1',layout_group:'campus'},
 {id:'lab',layout_group:'campus/laboratory'},
 {id:'campus2',layout_group:'campus'},
 {id:'outside'}];
const groupedEdges=[['local','relay'],['relay','campus1'],['relay','lab'],
 ['relay','campus2'],['local','outside']].map(([from,to])=>({id:from+'>'+to,from,to}));
const groupedResult=check(grouped,groupedEdges,{routes:{}},'local');
const frames=subnetFrames(groupedResult.nodes);
const campusFrame=frames.get('campus'),labFrame=frames.get('campus/laboratory');
assert(campusFrame&&labFrame);
assert.equal(labFrame.radius,50);
assert.equal(campusFrame.radius,90);
for(const side of ['left','top'])assert(labFrame.core[side]>=campusFrame.core[side]);
for(const side of ['right','bottom'])assert(labFrame.core[side]<=campusFrame.core[side]);
for(const frame of [campusFrame,labFrame]){
 assert(frame.core.left+2<frame.core.right);
 assert(frame.core.top+20<frame.core.bottom);
}
for(const side of ['left','top'])assert(labFrame[side]-campusFrame[side]>=40);
for(const side of ['right','bottom'])assert(campusFrame[side]-labFrame[side]>=40);
for(const node of groupedResult.nodes){
 const b={left:node.x-95,right:node.x+95,top:node.y-89,bottom:node.y+89};
 if(node.layout_group?.startsWith('campus')){
  const core={left:b.left+10,right:b.right-10,top:b.top+10,bottom:b.bottom-10};
  assert(core.left>=campusFrame.core.left&&core.right<=campusFrame.core.right);
  assert(core.top>=campusFrame.core.top&&core.bottom<=campusFrame.core.bottom);
  assert(b.left-campusFrame.left>=40&&campusFrame.right-b.right>=40);
  assert(b.top-campusFrame.top>=40&&campusFrame.bottom-b.bottom>=40);
 }else assert(b.right<=campusFrame.left-40||b.left>=campusFrame.right+40||
  b.bottom<=campusFrame.top-40||b.top>=campusFrame.bottom+40);
}
const groupedById=new Map(groupedResult.nodes.map(n=>[n.id,n]));
const innerTop=Math.min(...['campus1','lab','campus2'].map(id=>groupedById.get(id).y-89));
const innerBottom=Math.max(...['campus1','lab','campus2'].map(id=>groupedById.get(id).y+89));
const innerLeft=Math.min(...['campus1','lab','campus2'].map(id=>groupedById.get(id).x-95));
const innerRight=Math.max(...['campus1','lab','campus2'].map(id=>groupedById.get(id).x+95));
for(const id of ['relay','outside','local']){
 const n=groupedById.get(id);
 assert(n.x+95<=innerLeft-17||n.x-95>=innerRight+17||
  n.y+89<=innerTop-17||n.y-89>=innerBottom+17,
  `${id} intrudes into the campus envelope`);
}
const siblings=check([{id:'origin'},{id:'first',layout_group:'site/a'},
 {id:'second',layout_group:'site/b'}],
 [{id:'one',from:'origin',to:'first'},{id:'two',from:'origin',to:'second'}],
 {routes:{}},'origin');
const siblingFrames=subnetFrames(siblings.nodes),one=siblingFrames.get('site/a'),
 two=siblingFrames.get('site/b');
assert(one&&two);
assert(one.right+40<=two.left||two.right+40<=one.left||
 one.bottom+40<=two.top||two.bottom+40<=one.top);
const radii=subnetCornerRadii({campus:{},laboratory:{parent:'campus'},
 rack:{parent:'laboratory'}});
assert.equal(radii.get('rack'),50);
assert.equal(radii.get('laboratory'),90);
assert.equal(radii.get('campus'),130);
console.log('circular layout: chain, branch, cycle, families, card clearance passed');
const labeled=[{id:'inside',x:200,y:200,layout_group:'site',
  subnet_label_min_widths:{site:300},subnet_label_min_heights:{site:100}}];
const labeledFrame=subnetFrames(labeled).get('site');
assert(labeledFrame.core.right-labeledFrame.core.left>=300);
assert(labeledFrame.core.top<=200-89-140);
