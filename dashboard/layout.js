/* Fast topology layout with shortest unobstructed circular arcs. */
(function (root) {
  const CARD_W=190,CARD_H=178,COLUMN_GAP=100,ROW_GAP=46,CLEARANCE=10;
  const FRAME_CLEARANCE=40,CARD_RADIUS=10,LABEL_BAND=26;
  const width=n=>n.card_width||CARD_W,height=n=>n.card_height||CARD_H;
  const box=n=>({left:n.x-width(n)/2,right:n.x+width(n)/2,
    top:n.y-height(n)/2,bottom:n.y+height(n)/2});
  const edgeKey=e=>e.id;
  function externalClusterEndpoint(id,otherId,getNode){
    const clusterOf=value=>{
      let node=getNode(value),seen=new Set();
      while(node&&!seen.has(node.id)){
        if(node.type==='cluster')return node.id;
        seen.add(node.id);node=getNode(node.parent);
      }
      return null;
    };
    const own=clusterOf(id);
    return own&&own!==clusterOf(otherId)?own:null;
  }
  function components(nodes,edges){
    const outgoing=new Map(nodes.map(n=>[n.id,[]]));
    for(const e of edges)if(outgoing.has(e.from)&&outgoing.has(e.to))outgoing.get(e.from).push(e.to);
    const index=new Map(),low=new Map(),stack=[],active=new Set(),groups=[];let next=0;
    function visit(id){
      index.set(id,next);low.set(id,next++);stack.push(id);active.add(id);
      for(const to of outgoing.get(id)){
        if(!index.has(to)){visit(to);low.set(id,Math.min(low.get(id),low.get(to)));}
        else if(active.has(to))low.set(id,Math.min(low.get(id),index.get(to)));
      }
      if(low.get(id)===index.get(id)){
        const group=[];let item;
        do{item=stack.pop();active.delete(item);group.push(item);}while(item!==id);
        groups.push(group);
      }
    }
    for(const n of nodes)if(!index.has(n.id))visit(n.id);
    const owner=new Map();groups.forEach((g,i)=>g.forEach(id=>owner.set(id,i)));
    return {groups,owner};
  }
  function ranks(nodes,edges,rootId){
    const {groups,owner}=components(nodes,edges.filter(e=>e.kind!=='network'));
    const rank=new Map(groups.map((_,i)=>[i,groups[i].includes(rootId)?0:1]));
    const dag=edges.filter(e=>e.kind!=='network'&&owner.has(e.from)&&owner.has(e.to)&&owner.get(e.from)!==owner.get(e.to));
    for(let pass=0;pass<groups.length;pass++)for(const e of dag)
      rank.set(owner.get(e.to),Math.max(rank.get(owner.get(e.to)),rank.get(owner.get(e.from))+1));
    return new Map(nodes.map(n=>[n.id,n.id===rootId?0:Math.max(1,rank.get(owner.get(n.id)))]));
  }
  function layout(nodes,edges,rootId){
    const byId=new Map(nodes.map(n=>[n.id,n])),rank=ranks(nodes,edges,rootId);
    const managers=new Map(nodes.filter(n=>n.cluster&&n.child_count>0).map(n=>[n.cluster,n.id]));
    const parent=n=>n.parent&&byId.has(n.parent)?n.parent:
      n.cluster&&managers.get(n.cluster)!==n.id?managers.get(n.cluster)||null:null;
    const children=new Map(nodes.map(n=>[n.id,[]]));
    for(const n of nodes){const id=parent(n);if(id)children.get(id).push(n);}
    const footprint=(n,seen=new Set())=>{
      if(seen.has(n.id))return CARD_H+ROW_GAP;
      const next=new Set(seen);next.add(n.id);
      return Math.max(height(n)+ROW_GAP,
        children.get(n.id).reduce((sum,c)=>sum+footprint(c,next),0));
    };
    const columns=new Map();
    for(const n of nodes){const r=rank.get(n.id);columns.set(r,[...(columns.get(r)||[]),n]);}
    const xByRank=new Map();let x=60;
    for(const r of [...columns.keys()].sort((a,b)=>a-b)){
      const w=Math.max(...columns.get(r).map(width));xByRank.set(r,x+w/2);x+=w+COLUMN_GAP;
    }
    const degree=id=>edges.filter(e=>e.from===id||e.to===id).length+
      (byId.get(id).child_count||0)*2;
    function assign(n,y){
      n.x=xByRank.get(rank.get(n.id));n.y=y;
      const members=children.get(n.id).sort((a,b)=>degree(b.id)-degree(a.id)||a.id.localeCompare(b.id));
      let cursor=y-members.reduce((sum,c)=>sum+footprint(c),0)/2;
      for(const child of members){const span=footprint(child);assign(child,cursor+span/2);cursor+=span;}
    }
    const roots=nodes.filter(n=>!parent(n));
    for(const [r,members] of columns){
      const own=members.filter(n=>roots.includes(n))
        .sort((a,b)=>degree(b.id)-degree(a.id)||a.id.localeCompare(b.id));
      const span=own.reduce((sum,n)=>sum+footprint(n),0);
      let cursor=-span/2;
      for(const n of own){const size=footprint(n);assign(n,cursor+size/2);cursor+=size;}
    }
    const families=roots.map(root=>{
      const members=[];
      const visit=n=>{members.push(n);for(const child of children.get(n.id))visit(child);};
      visit(root);return {root,members};
    });
    const bounds=members=>({left:Math.min(...members.map(n=>box(n).left)),
      right:Math.max(...members.map(n=>box(n).right)),
      top:Math.min(...members.map(n=>box(n).top)),
      bottom:Math.max(...members.map(n=>box(n).bottom))});
    // Keep subnet families contiguous so their rectangular envelopes cannot
    // swallow unrelated cards. Nested subnets occupy one end of the group.
    const groupKey=family=>family.root.layout_group||'';
    families.sort((a,b)=>{
      const left=groupKey(a),right=groupKey(b);
      if(left&&right){
        if(left.startsWith(right+'/'))return -1;
        if(right.startsWith(left+'/'))return 1;
        return left.localeCompare(right)||bounds(a.members).top-bounds(b.members).top;
      }
      if(left)return -1;if(right)return 1;
      return (a.root.id===rootId?-1:b.root.id===rootId?1:0)||
        bounds(a.members).top-bounds(b.members).top;
    });
    const placed=[];
    for(const family of families){
      let current=bounds(family.members);
      for(const earlier of placed){
        if(current.top<earlier.bottom+140){
          const shift=earlier.bottom+140-current.top;
          for(const node of family.members)node.y+=shift;
          current=bounds(family.members);
        }
      }
      placed.push(current);
    }
    // Pack complete dependency families as indivisible vertical bands.
    const minY=Math.min(...nodes.map(n=>box(n).top));
    for(const n of nodes)n.y+=48-minY;
  }
  function tangentGap(a,b){
    return (width(a)+width(b))/2+Math.max(60,Math.abs(a.y-b.y)+40);
  }
  function memberColumns(nodes){
    const byId=new Map(nodes.map(n=>[n.id,n])),columns=new Map();
    for(const node of nodes){
      const manager=byId.get(node.parent);
      if(node.cluster&&manager?.cluster===node.cluster&&manager.child_count>0){
        if(!columns.has(manager.id))columns.set(manager.id,[]);
        columns.get(manager.id).push(node);
      }
    }
    return [...columns.values()].filter(members=>members.length>1);
  }
  function roundedCore(rect,radius){
    return {left:rect.left+radius,right:rect.right-radius,
      top:rect.top+radius,bottom:rect.bottom-radius};
  }
  function subnetFrames(nodes){
    const labelWidths=nodes[0]?.subnet_label_min_widths||{};
    const labelHeights=nodes[0]?.subnet_label_min_heights||{};
    const groups=new Set();
    for(const node of nodes){
      const parts=node.layout_group?.split('/')||[];
      for(let i=1;i<=parts.length;i++)groups.add(parts.slice(0,i).join('/'));
    }
    const frames=new Map();
    for(const group of [...groups].sort((a,b)=>b.split('/').length-a.split('/').length)){
      const cards=nodes.filter(n=>n.layout_group===group||
        n.layout_group?.startsWith(group+'/')).map(node=>{
          const outer=box(node);return {outer,core:roundedCore(outer,CARD_RADIUS)};
        });
      const children=[...frames].filter(([key])=>key.slice(0,key.lastIndexOf('/'))===group)
        .map(([,outer])=>({outer,core:roundedCore(outer,outer.radius)}));
      const items=[...cards,...children];if(!items.length)continue;
      const radius=(children.length?Math.max(...children.map(item=>item.outer.radius)):
        CARD_RADIUS)+FRAME_CLEARANCE;
      const core={left:Math.min(...items.map(item=>item.core.left)),
        right:Math.max(...items.map(item=>item.core.right)),
        top:Math.min(...items.map(item=>item.outer.top))-Math.max(LABEL_BAND,(labelHeights[group]||0)+FRAME_CLEARANCE),
        bottom:Math.max(...items.map(item=>item.core.bottom))};
      core.right=Math.max(core.right,core.left+(labelWidths[group]||0));
      frames.set(group,{left:core.left-radius,right:core.right+radius,
        top:core.top-radius,bottom:core.bottom+radius,radius,core});
    }
    return frames;
  }
  function subnetCornerRadii(subnets,cardRadius=10,spacing=FRAME_CLEARANCE){
    const radii=new Map(),visiting=new Set();
    const radius=id=>{
      if(radii.has(id))return radii.get(id);
      if(visiting.has(id))return cardRadius+spacing;
      visiting.add(id);
      const children=Object.entries(subnets).filter(([,item])=>item.parent===id)
        .map(([child])=>child);
      const value=(children.length?Math.max(...children.map(radius)):cardRadius)+spacing;
      visiting.delete(id);radii.set(id,value);return value;
    };
    for(const id of Object.keys(subnets))radius(id);
    return radii;
  }
  function spreadForTangents(nodes,edges,rootId){
    const byId=new Map(nodes.map(n=>[n.id,n]));
    const columns=memberColumns(nodes);
    for(const members of columns){
      const aligned=Math.max(...members.map(n=>n.x));
      for(const node of members)node.x=aligned;
    }
    const columnOf=new Map(columns.flatMap(members=>members.map(n=>[n.id,members])));
    const initialX=new Map(nodes.map(n=>[n.id,n.x]));
    for(let pass=0;pass<nodes.length;pass++){
      let changed=false;
      for(const edge of edges){
        const a=byId.get(edge.from),b=byId.get(edge.to);
        if(!a||!b||a===b)continue;
        const left=a.id===rootId||b.id!==rootId&&
          (initialX.get(a.id)<initialX.get(b.id)||
            initialX.get(a.id)===initialX.get(b.id)&&a.id<b.id)?a:b;
        const right=left===a?b:a,needed=tangentGap(left,right);
        if(right.x-left.x<needed){
          const delta=left.x+needed-right.x;
          for(const node of columnOf.get(right.id)||[right])node.x+=delta;
          changed=true;
        }
      }
      if(!changed)break;
    }
  }
  function compactLayout(nodes,edges,rootId,viewport,routeAware=false){
    const byId=new Map(nodes.map(n=>[n.id,n]));
    const columns=memberColumns(nodes);
    const baseline=new Map(nodes.map(n=>[n.id,{x:n.x,y:n.y}]));
    const belongs=(node,group)=>node.layout_group===group||
      node.layout_group?.startsWith(group+'/');
    const roots=nodes.filter(n=>!n.parent||!byId.has(n.parent));
    const families=roots.map(root=>{
      const members=nodes.filter(n=>{
        let current=n,seen=new Set();
        while(current&&!seen.has(current.id)){
          if(current.id===root.id)return true;
          seen.add(current.id);current=byId.get(current.parent);
        }
        return false;
      });
      return members;
    });
    const bounds=items=>({left:Math.min(...items.map(n=>box(n).left)),
      right:Math.max(...items.map(n=>box(n).right)),
      top:Math.min(...items.map(n=>box(n).top)),
      bottom:Math.max(...items.map(n=>box(n).bottom))});
    const intersects=(a,b,gap=0)=>a.left<b.right+gap&&a.right>b.left-gap&&
      a.top<b.bottom+gap&&a.bottom>b.top-gap;
    const directed=edges.filter(e=>e.kind!=='network'&&e.direction!=='bidirectional'&&
      byId.has(e.from)&&byId.has(e.to)&&baseline.get(e.to).x>baseline.get(e.from).x+1);
    const valid=()=>{
      const boxes=nodes.map(box),local=box(byId.get(rootId)||nodes[0]);
      for(let i=0;i<nodes.length;i++){
        if(nodes[i].id!==rootId&&boxes[i].left<local.left-0.01)return false;
        for(let j=i+1;j<nodes.length;j++)if(intersects(boxes[i],boxes[j],10))return false;
      }
      for(const e of directed)if(byId.get(e.to).x<byId.get(e.from).x+20)return false;
      for(const e of edges){
        const from=byId.get(e.from),to=byId.get(e.to);
        if(from&&to&&Math.abs(from.x-to.x)<tangentGap(from,to)-0.01)return false;
      }
      for(const members of columns)if(members.some(n=>Math.abs(n.x-members[0].x)>.01))
        return false;
      const frames=subnetFrames(nodes);
      for(const [group,region] of frames){
        for(const node of nodes)if(!belongs(node,group)&&
          intersects(region,box(node),FRAME_CLEARANCE))return false;
        for(const [other,otherRegion] of frames)if(other!==group&&
          !other.startsWith(group+'/')&&!group.startsWith(other+'/')&&
          intersects(region,otherRegion,FRAME_CLEARANCE))return false;
      }
      return true;
    };
    const score=()=>{
      if(routeAware){
        const paths=routePaths(nodes,edges);
        if(paths.length!==edges.length)return Infinity;
        return areaMetric(footprint(nodes,paths),viewport)+
          paths.reduce((sum,p)=>sum+p.arc.length,0)*3;
      }
      const region=bounds(nodes),area=areaMetric(region,viewport);
      const cable=edges.reduce((sum,e)=>{
        const from=byId.get(e.from),to=byId.get(e.to);
        return from&&to?sum+Math.hypot(to.x-from.x,to.y-from.y):sum;
      },0);
      return area+22*cable;
    };
    let current=score();
    let accepted=0;
    const started=performance.now();
    const move=(members,step,axis,sign)=>{
      for(const node of members)node[axis]+=step*sign;
      const next=valid()?score():Infinity;
      if(next<current-0.5){current=next;accepted++;return true;}
      for(const node of members)node[axis]-=step*sign;
      return false;
    };
    // Four-sided, deterministic coordinate descent; no random jitter between refreshes.
    for(const step of routeAware?[40,20]:[80,40,20,10]){
      for(let pass=0;pass<(routeAware?1:3);pass++){
        if(routeAware&&performance.now()-started>120)break;
        let changed=false;
        for(const members of [...families,...columns,...nodes.map(n=>[n])]){
          if(routeAware&&performance.now()-started>120)break;
          if(members.some(n=>n.id===rootId))continue;
          for(const [axis,sign] of [['x',-1],['x',1],['y',-1],['y',1]])
            changed=move(members,step,axis,sign)||changed;
        }
        if(!changed)break;
      }
    }
    if(!routeAware&&nodes.length<=60){
      // A slot jump can escape the flat gradient where moving one axis alone
      // only widens the drawing before another axis can shorten it.
      for(let pass=0;pass<2;pass++){
        let changed=false;
        for(const node of nodes){
          if(node.id===rootId)continue;
          const nearby=nodes.filter(other=>other!==node)
            .sort((a,b)=>Math.abs(a.y-node.y)-Math.abs(b.y-node.y)).slice(0,8);
          for(const other of nearby)for(const side of [-1,1]){
            const oldX=node.x,oldY=node.y;
            node.x=other.x+side*(width(node)+width(other))/2+side*20;
            node.y=other.y;
            const next=valid()?score():Infinity;
            if(next<current-0.5){current=next;accepted++;changed=true;}
            else {node.x=oldX;node.y=oldY;}
          }
        }
        if(!changed)break;
      }
    }
    return {accepted,score:Math.round(current)};
  }
  const normalize=a=>(a%(2*Math.PI)+2*Math.PI)%(2*Math.PI);
  function circle(a,b,sagitta){
    const dx=b.x-a.x,dy=b.y-a.y,d=Math.hypot(dx,dy);
    if(d<1)return null;
    const nx=-dy/d,ny=dx/d,mx=(a.x+b.x)/2,my=(a.y+b.y)/2;
    const h=sagitta/2-d*d/(8*sagitta),cx=mx+nx*h,cy=my+ny*h;
    const radius=Math.hypot(a.x-cx,a.y-cy),start=Math.atan2(a.y-cy,a.x-cx);
    const end=Math.atan2(b.y-cy,b.x-cx),ccw=normalize(end-start),cw=ccw-2*Math.PI;
    const apex={x:mx+nx*sagitta,y:my+ny*sagitta};
    const point=delta=>({x:cx+radius*Math.cos(start+delta/2),
      y:cy+radius*Math.sin(start+delta/2)});
    const dist=p=>Math.hypot(p.x-apex.x,p.y-apex.y);
    const delta=dist(point(ccw))<dist(point(cw))?ccw:cw;
    return {cx,cy,radius,start,delta,length:Math.abs(delta)*radius};
  }
  function points(arc,spacing=6){
    const steps=Math.max(2,Math.ceil(arc.length/spacing));
    return Array.from({length:steps+1},(_,i)=>({
      x:arc.cx+arc.radius*Math.cos(arc.start+arc.delta*i/steps),
      y:arc.cy+arc.radius*Math.sin(arc.start+arc.delta*i/steps)}));
  }
  function clear(arc,nodes,edge){
    const obstacles=nodes.filter(n=>n.id!==edge.from&&n.id!==edge.to).map(box);
    return points(arc).every(p=>obstacles.every(b=>
      p.x<b.left-CLEARANCE||p.x>b.right+CLEARANCE||
      p.y<b.top-CLEARANCE||p.y>b.bottom+CLEARANCE));
  }
  function ports(nodes,edges){
    const byId=new Map(nodes.map(n=>[n.id,n])),out=new Map(),input=new Map();
    for(const e of edges){out.set(e.from,[...(out.get(e.from)||[]),e]);
      input.set(e.to,[...(input.get(e.to)||[]),e]);}
    const offset=(groups,other)=>{
      const result=new Map();
      for(const members of groups.values()){
        members.sort((a,b)=>byId.get(a[other]).y-byId.get(b[other]).y||a.id.localeCompare(b.id));
        members.forEach((e,i)=>result.set(e.id,(i-(members.length-1)/2)*12));
      }
      return result;
    };
    const exits=offset(out,'to'),entries=offset(input,'from');
    return new Map(edges.map(e=>{
      const from=byId.get(e.from),to=byId.get(e.to);
      const rightward=from.x<=to.x;
      return [e.id,{from:{x:rightward?box(from).right:box(from).left,
        y:from.y+exits.get(e.id)},
        to:{x:rightward?box(to).left:box(to).right,
          y:to.y+entries.get(e.id)}}];
    }));
  }
  function shortestArc(a,b,nodes,edge){
    const d=Math.hypot(b.x-a.x,b.y-a.y),limit=Math.max(1800,d*4);
    const candidates=[];
    for(let sagitta=10;sagitta<=limit;sagitta=sagitta<80?sagitta+10:Math.ceil(sagitta*1.35))
      for(const sign of [-1,1]){
        const arc=circle(a,b,sign*sagitta);
        if(arc)candidates.push(arc);
      }
    candidates.sort((a,b)=>a.length-b.length);
    return candidates.find(arc=>arcAllowed(arc)&&clear(arc,nodes,edge))||null;
  }
  function arcAllowed(arc){
    if(Math.abs(arc.delta)>=160*Math.PI/180)return false;
    const tangent=angle=>{
      const sign=Math.sign(arc.delta);
      return {x:-Math.sin(angle)*sign,y:Math.cos(angle)*sign};
    };
    const start=tangent(arc.start),end=tangent(arc.start+arc.delta);
    // Forward at the start is 1–5 o'clock; viewed backward from the end,
    // the arrival tangent is 7–11 o'clock.
    return start.x>=0.5&&end.x>=0.5;
  }
  function routePaths(nodes,edges){
    const anchors=ports(nodes,edges),paths=[];
    const paired=new Map();
    for(const edge of edges){
      const {from,to}=anchors.get(edge.id);
      const reversed=from.x>to.x;
      const a=reversed?to:from,b=reversed?from:to;
      const reverseKey=edge.to+'\0'+edge.from;
      const prior=paired.get(reverseKey);
      const arc=prior?{...prior.arc}:shortestArc(a,b,nodes,edge);
      if(arc){
        const path={edge,arc,points:[from,to],reversed,offset:prior?2.5:0};
        if(prior)prior.offset=-2.5;
        else paired.set(edge.from+'\0'+edge.to,path);
        paths.push(path);
      }
    }
    return paths;
  }
  function repairRoutes(nodes,edges){
    const byId=new Map(nodes.map(n=>[n.id,n]));
    let best=routePaths(nodes,edges),snapshot=nodes.map(n=>({x:n.x,y:n.y}));
    for(let pass=0;pass<8&&best.length<edges.length;pass++){
      const present=new Set(routePaths(nodes,edges).map(p=>p.edge.id));
      const missing=edges.filter(e=>!present.has(e.id));
      for(const edge of missing){
        const a=byId.get(edge.from),b=byId.get(edge.to);
        if(!a||!b)continue;
        const pivot=Math.max(a.x,b.x);
        for(const node of nodes)if(node.x>=pivot-0.01)node.x+=80;
      }
      const next=routePaths(nodes,edges);
      if(next.length>best.length){best=next;snapshot=nodes.map(n=>({x:n.x,y:n.y}));}
      if(next.length===edges.length)break;
    }
    nodes.forEach((n,i)=>{n.x=snapshot[i].x;n.y=snapshot[i].y;});
    const safe=()=>{
      const boxes=nodes.map(box);
      const overlaps=(a,b,g)=>a.left<b.right+g&&a.right>b.left-g&&
        a.top<b.bottom+g&&a.bottom>b.top-g;
      for(let i=0;i<nodes.length;i++)for(let j=i+1;j<nodes.length;j++)
        if(overlaps(boxes[i],boxes[j],10))return false;
      const frames=subnetFrames(nodes);
      for(const [group,frame] of frames){
        for(const node of nodes)
          if(node.layout_group!==group&&!node.layout_group?.startsWith(group+'/')&&
            overlaps(frame,box(node),FRAME_CLEARANCE))return false;
        for(const [other,otherFrame] of frames)if(other!==group&&
          !other.startsWith(group+'/')&&!group.startsWith(other+'/')&&
          overlaps(frame,otherFrame,FRAME_CLEARANCE))return false;
      }
      return true;
    };
    for(let pass=0;pass<2&&best.length<edges.length;pass++){
      let improved=false;
      const present=new Set(best.map(p=>p.edge.id));
      for(const edge of edges.filter(e=>!present.has(e.id))){
        const a=byId.get(edge.from),b=byId.get(edge.to);
        if(!a||!b)continue;
        const left=a.x<b.x?a:b,right=left===a?b:a;
        const column=memberColumns(nodes).find(members=>members.includes(right))||[right];
        for(const desired of [left.y,left.y-220,left.y+220]){
          const old=column.map(n=>n.y),delta=desired-right.y;
          for(const node of column)node.y+=delta;
          const candidate=safe()?routePaths(nodes,edges):[];
          if(candidate.length>best.length){
            best=candidate;snapshot=nodes.map(n=>({x:n.x,y:n.y}));
            improved=true;break;
          }
          column.forEach((n,i)=>{n.y=old[i];});
        }
        if(improved)break;
      }
      nodes.forEach((n,i)=>{n.x=snapshot[i].x;n.y=snapshot[i].y;});
      if(!improved)break;
    }
  }
  function alignOutsideFamilies(nodes,rootId,localOnly=false){
    const frames=subnetFrames(nodes),outer=[...frames].filter(([key])=>!key.includes('/'))
      .map(([,frame])=>frame);
    if(!outer.length)return;
    const boundary=Math.min(...outer.map(frame=>frame.left));
    const center=(Math.min(...outer.map(frame=>frame.top))+
      Math.max(...outer.map(frame=>frame.bottom)))/2;
    const byId=new Map(nodes.map(n=>[n.id,n])),placed=[];
    const roots=nodes.filter(n=>!n.layout_group&&(!n.parent||!byId.has(n.parent))&&
      (!localOnly||n.id===rootId));
    for(const root of roots){
      const family=nodes.filter(n=>{
        let current=n,seen=new Set();
        while(current&&!seen.has(current.id)){
          if(current.id===root.id)return true;
          seen.add(current.id);current=byId.get(current.parent);
        }
        return false;
      });
      if(family.some(n=>n.layout_group))continue;
      const current={left:Math.min(...family.map(n=>box(n).left)),
        right:Math.max(...family.map(n=>box(n).right)),
        top:Math.min(...family.map(n=>box(n).top)),
        bottom:Math.max(...family.map(n=>box(n).bottom))};
      if(current.right+FRAME_CLEARANCE>boundary)continue;
      let top=center-(current.bottom-current.top)/2;
      for(const prior of placed)if(current.left<prior.right+10&&current.right>prior.left-10&&
        top<prior.bottom+20)top=prior.bottom+20;
      const delta=top-current.top;
      for(const node of family)node.y+=delta;
      placed.push({...current,top,bottom:top+current.bottom-current.top});
    }
  }
  function footprint(nodes,paths){
    const all=paths.flatMap(p=>points(p.arc,12));
    const left=Math.min(...nodes.map(n=>box(n).left),...all.map(p=>p.x));
    const top=Math.min(...nodes.map(n=>box(n).top),...all.map(p=>p.y));
    const right=Math.max(...nodes.map(n=>box(n).right),...all.map(p=>p.x));
    const bottom=Math.max(...nodes.map(n=>box(n).bottom),...all.map(p=>p.y));
    return {left,top,right,bottom,area:(right-left)*(bottom-top)};
  }
  function areaMetric(region,viewport){
    const w=region.right-region.left,h=region.bottom-region.top;
    if(!viewport?.width||!viewport?.height)return w*h;
    const aspect=viewport.width/viewport.height;
    return Math.max(w,h*aspect)*Math.max(h,w/aspect);
  }
  function calculateTopology(inputNodes,inputEdges,state,rootId,viewport){
    const nodes=inputNodes.map(n=>({...n})),ids=new Set(nodes.map(n=>n.id));
    const edges=inputEdges.filter(e=>ids.has(e.from)&&ids.has(e.to));
    if(!nodes.length)return {nodes:[],paths:[],width:1,height:1,
      diagnostics:{routed:0,expected:0,unrouted:0,length:0}};
    layout(nodes,edges,rootId);
    spreadForTangents(nodes,edges,rootId);
    repairRoutes(nodes,edges);
    const beforeAlign=nodes.map(n=>({x:n.x,y:n.y}));
    let bestPositions=beforeAlign,bestPaths=routePaths(nodes,edges);
    let bestArea=areaMetric(footprint(nodes,bestPaths),viewport);
    for(const localOnly of [true,false]){
      nodes.forEach((n,i)=>{n.x=beforeAlign[i].x;n.y=beforeAlign[i].y;});
      alignOutsideFamilies(nodes,rootId,localOnly);
      repairRoutes(nodes,edges);
      const candidate=routePaths(nodes,edges);
      const area=areaMetric(footprint(nodes,candidate),viewport);
      if(candidate.length>=bestPaths.length&&area<bestArea){
        bestPaths=candidate;bestArea=area;
        bestPositions=nodes.map(n=>({x:n.x,y:n.y}));
      }
    }
    nodes.forEach((n,i)=>{n.x=bestPositions[i].x;n.y=bestPositions[i].y;});
    const baseline=nodes.map(n=>({x:n.x,y:n.y}));
    const baselinePaths=routePaths(nodes,edges);
    const baselineArea=areaMetric(footprint(nodes,baselinePaths),viewport);
    const compact=compactLayout(nodes,edges,rootId,viewport);
    let paths=routePaths(nodes,edges);
    if(paths.length<baselinePaths.length||
      (paths.length===baselinePaths.length&&
        areaMetric(footprint(nodes,paths),viewport)>baselineArea)){
      nodes.forEach((n,i)=>{n.x=baseline[i].x;n.y=baseline[i].y;});
      paths=baselinePaths;compact.accepted=0;
      const refined=compactLayout(nodes,edges,rootId,viewport,true);
      const refinedPaths=routePaths(nodes,edges);
      if(refinedPaths.length===baselinePaths.length&&
        areaMetric(footprint(nodes,refinedPaths),viewport)<=baselineArea){
        paths=refinedPaths;compact.accepted=refined.accepted;
      }else nodes.forEach((n,i)=>{n.x=baseline[i].x;n.y=baseline[i].y;});
    }
    const geometry=footprint(nodes,paths);
    const minX=geometry.left,minY=geometry.top;
    const shiftX=36-minX,shiftY=36-minY;
    for(const n of nodes){n.x+=shiftX;n.y+=shiftY;}
    for(const p of paths){p.arc.cx+=shiftX;p.arc.cy+=shiftY;
      for(const point of p.points){point.x+=shiftX;point.y+=shiftY;}}
    const maxX=geometry.right+shiftX,maxY=geometry.bottom+shiftY;
    const resultWidth=Math.ceil(maxX+36),resultHeight=Math.ceil(maxY+36);
    const cardArea=nodes.reduce((sum,n)=>sum+width(n)*height(n),0);
    const scaledFill=viewport?.width&&viewport?.height?
      cardArea*Math.min(viewport.width/resultWidth,viewport.height/resultHeight)**2/
        (viewport.width*viewport.height):cardArea/(resultWidth*resultHeight);
    return {nodes,paths,width:resultWidth,height:resultHeight,
      diagnostics:{routed:paths.length,expected:edges.length,unrouted:edges.length-paths.length,
        length:Math.round(paths.reduce((sum,p)=>sum+p.arc.length,0)),
        fill:Math.round(scaledFill*1000)/10,
        moves:compact.accepted}};
  }
  root.calculateTopology=calculateTopology;
  root.externalClusterEndpoint=externalClusterEndpoint;
  root.subnetFrames=subnetFrames;
  root.subnetCornerRadii=subnetCornerRadii;
  if(typeof module!=='undefined')module.exports={calculateTopology,circle,points,externalClusterEndpoint,subnetFrames,subnetCornerRadii};
})(typeof window!=='undefined'?window:globalThis);
