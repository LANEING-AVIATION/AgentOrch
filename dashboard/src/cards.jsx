import React, {useEffect, useState} from 'react';
import {createRoot} from 'react-dom/client';
import {Button, Card, FluentProvider, Text, webDarkTheme, webLightTheme} from '@fluentui/react-components';

const types={cluster:'集群',dual_computer:'计算机（双系统）',
  operating_system:'操作系统',computer:'计算机'};
const origin=location.origin;
const send=type=>parent.postMessage({agentorchCard:true,type},origin);

function NodeCard({payload}) {
  const {node,online,childrenCount,expanded}=payload;
  const [connecting,setConnecting]=useState(false);
  useEffect(()=>{
    const receive=event=>{
      if(event.source===parent&&event.origin===origin&&
          event.data?.agentorchCard&&event.data.type==='connect-result')setConnecting(false);
    };
    addEventListener('message',receive);
    return ()=>removeEventListener('message',receive);
  },[]);
  const kind=node.virtualization?`虚拟机 · ${node.virtualization}`:
    node.cluster&&node.parent?.startsWith('cluster:')?'管理节点':types[node.type]||'计算机';
  return <FluentProvider theme={matchMedia('(prefers-color-scheme: dark)').matches?webDarkTheme:webLightTheme}
      className="card-provider">
    <Card className="fluent-node-card" appearance="filled" onClick={()=>send('detail')}>
      <div className="card-top">
        <Text size={200} className="kind">{kind}</Text>
        <div className="card-actions">
          {node.rdp_available&&online&&<Button size="small" appearance="outline"
            disabled={connecting} onClick={event=>{
              event.stopPropagation();setConnecting(true);send('connect');
            }}>{connecting?'连接中':'连接'}</Button>}
          {childrenCount>0&&<Button size="small" appearance="outline"
            aria-expanded={expanded} onClick={event=>{event.stopPropagation();send('expand');}}>
            {expanded?'收起 −':`展开 ${childrenCount} +`}
          </Button>}
        </div>
      </div>
      <Text weight="semibold" size={400} className="name">{node.mnemonic}</Text>
      <Text size={200} className="row">{node.services}</Text>
      <Text size={200} className="row">{node.macs?.[0]||''}</Text>
      <Text size={200} className="row">{node.operating_systems?.join(' / ')||''}</Text>
    </Card>
  </FluentProvider>;
}

const root=createRoot(document.getElementById('card-root'));
addEventListener('message',event=>{
  if(event.source!==parent||event.origin!==origin||!event.data?.agentorchCard)return;
  if(event.data.type==='scale'&&Number.isFinite(event.data.scale)&&event.data.scale>0){
    document.documentElement.style.setProperty('--fixed-border',`${1.5/event.data.scale}px`);
  }else if(event.data.type==='render')root.render(<NodeCard payload={event.data.payload}/>);
});
addEventListener('wheel',event=>{
  event.preventDefault();
  parent.postMessage({agentorchCard:true,type:'wheel',deltaY:event.deltaY},origin);
},{passive:false});
send('ready');
