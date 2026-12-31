import React, {useEffect, useRef, useState} from 'react';
import {createRoot} from 'react-dom/client';
import {Terminal} from '@xterm/xterm';
import {FitAddon} from '@xterm/addon-fit';
import '@xterm/xterm/css/xterm.css';
import {Button, Dialog, DialogActions, DialogBody, DialogContent, DialogSurface,
  DialogTitle, Field, FluentProvider, Input, Select, Text, Textarea,
  webDarkTheme, webLightTheme} from '@fluentui/react-components';

const origin=location.origin;
const send=(type,extra={})=>parent.postMessage({agentorchDetail:true,type,...extra},origin);
const statuses={online:'在线',offline:'不可达',unknown:'未确认'};

function TerminalPane({node,mode}) {
  const holder=useRef(null);
  useEffect(()=>{
    if(!node?.id||node.type==='cluster'||node.type==='operating_system')return;
    let stopped=false,session=null,timer=null,cursor=0;
    // A raw SSH PTY can emit LF without CR. Treat LF as a new line at column zero.
    const terminal=new Terminal({convertEol:true,fontFamily:'Consolas, ui-monospace, monospace',fontSize:14,
      theme:{background:'#111820',foreground:'#d5e2ee'},cursorBlink:true,scrollback:3000});
    const pane=holder.current;
    const surface=document.createElement('div');
    surface.style.height="100%";
    pane.append(surface);
    const fit=new FitAddon();
    terminal.loadAddon(fit);
    terminal.open(surface);
    const {rows=24}=fit.proposeDimensions()||{};
    terminal.resize(512,rows);
    const screen=surface.querySelector('.xterm-screen');
    surface.style.width=`${screen.offsetWidth+20}px`;
    pane.scrollLeft=0;
    terminal.writeln('正在验证 SSH 路径…');
    const encode=value=>btoa(String.fromCharCode(...new TextEncoder().encode(value)));
    const input=terminal.onData(data=>{
      if(!session)return;
      fetch('/api/terminal/input',{method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify({session,data:encode(data)})}).catch(()=>{});
    });
    async function poll(){
      if(stopped||!session)return;
      try{
        const response=await fetch(`/api/terminal/output?id=${encodeURIComponent(session)}&cursor=${cursor}`,{cache:'no-store'});
        const result=await response.json();if(!response.ok)throw Error(result.error||'终端连接中断');
        if(result.data){const bytes=Uint8Array.from(atob(result.data),ch=>ch.charCodeAt(0));
          terminal.write(bytes);}
        cursor=result.cursor;
        if(!result.alive){terminal.writeln('\r\n[SSH 会话已结束]');return;}
      }catch(error){terminal.writeln(`\r\n[${error.message}]`);return;}
      timer=setTimeout(poll,180);
    }
    (async()=>{
      try{
        const response=await fetch('/api/terminal/start',{method:'POST',
          headers:{'Content-Type':'application/json'},body:JSON.stringify({node:node.id,rows,mode})});
        const result=await response.json();if(!response.ok)throw Error(result.error||'无法连接 SSH');
        session=result.session;
        if(stopped){fetch('/api/terminal/close',{method:'POST',headers:{'Content-Type':'application/json'},
          body:JSON.stringify({session})}).catch(()=>{});return;}
        terminal.clear();
        poll();
      }catch(error){if(!stopped)terminal.writeln(`\r\n${error.message}`);}
    })();
    return ()=>{
      stopped=true;clearTimeout(timer);input.dispose();terminal.dispose();surface.remove();
      if(session)fetch('/api/terminal/close',{method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify({session})}).catch(()=>{});
    };
  },[node?.id,mode]);
  return <div className="detail-terminal" role="region" aria-label="节点终端">
    {node?.type==='cluster'||node?.type==='operating_system'?
      <div className="terminal-message">展开并选择实际计算机节点。</div>:null}
    <div className="terminal-screen" ref={holder}/>
  </div>;
}

function Detail() {
  const [payload,setPayload]=useState(null);
  const [notice,setNotice]=useState('');
  const [mode,setMode]=useState('standard');
  const [editing,setEditing]=useState(false);
  const [draft,setDraft]=useState('');
  const [saving,setSaving]=useState(false);
  const [editingServices,setEditingServices]=useState(false);
  const [servicesDraft,setServicesDraft]=useState('');
  const lastId=useRef(null);
  React.useEffect(()=>{
    const receive=event=>{
      if(event.source!==parent||event.origin!==origin||!event.data?.agentorchDetail)return;
      if(event.data.type==='render'){
        if(lastId.current!==event.data.payload.node.id){setNotice('');setEditing(false);setMode('standard');
          setEditingServices(false);setDraft(event.data.payload.node.mnemonic||'');
          setServicesDraft(event.data.payload.node.services||'');}
        lastId.current=event.data.payload.node.id;
        setPayload(event.data.payload);
      }
      if(event.data.type==='hide'){setPayload(null);lastId.current=null;setNotice('');}
      if(event.data.type==='notice')setNotice(event.data.message||'');
    };
    addEventListener('message',receive);
    return ()=>removeEventListener('message',receive);
  },[]);
  const node=payload?.node||{};
  const row=(label,value)=><Field label={label} className="detail-field" key={label}>
    <Input readOnly value={String(value||'—')} />
  </Field>;
  const readSelect=(label,value,options)=><Field label={label} className="detail-field" key={label}>
    <Select value={value||''} onChange={()=>{}} aria-label={label}>
      {options.map(([id,name])=><option value={id} key={id}>{name}</option>)}
    </Select>
  </Field>;
  const saveMnemonic=async()=>{
    const name=draft.trim();if(!name||saving)return;
    setSaving(true);
    try{
      const response=await fetch('/api/node/mnemonic',{method:'POST',
        headers:{'Content-Type':'application/json'},body:JSON.stringify({node:node.id,mnemonic:name})});
      const result=await response.json();if(!response.ok)throw Error(result.error||'保存失败');
      setEditing(false);send('renamed');
    }catch(error){setNotice(error.message);}finally{setSaving(false);}
  };
  const saveServices=async()=>{
    if(saving)return;setSaving(true);
    try{
      const response=await fetch('/api/node/services',{method:'POST',
        headers:{'Content-Type':'application/json'},body:JSON.stringify({node:node.id,services:servicesDraft})});
      const result=await response.json();if(!response.ok)throw Error(result.error||'保存失败');
      setEditingServices(false);send('renamed');
    }catch(error){setNotice(error.message);}finally{setSaving(false);}
  };
  const typeOptions=[['computer','计算机'],['dual_computer','计算机（双系统）'],
    ['operating_system','操作系统'],['virtual_machine','虚拟机'],['cluster','集群']];
  const clusterOptions=[['','无'],...(payload?.clusterOptions||[]).map(item=>[item.id,item.name])];
  const projectOptions=(payload?.projectOptions||[]).map(item=>[item.id,item.name]);
  return <FluentProvider theme={matchMedia('(prefers-color-scheme: dark)').matches?webDarkTheme:webLightTheme}>
    <Dialog open={Boolean(payload)} onOpenChange={(_,data)=>{if(!data.open)send('close');}}>
      <DialogSurface className="detail-surface">
        <DialogBody>
          <DialogTitle><div className="detail-title">
            {editing?<Input aria-label="助记名" value={draft} onChange={(_,data)=>setDraft(data.value)}
              onKeyDown={event=>{if(event.key==='Enter')saveMnemonic();if(event.key==='Escape')setEditing(false);}}/>:
              <Text weight="semibold" size={500}>{node.mnemonic||'节点详情'}</Text>}
            {editing?<><Button size="small" disabled={saving} onClick={saveMnemonic}>保存</Button>
                <Button size="small" onClick={()=>setEditing(false)}>取消</Button></>:
              <Button size="small" appearance="subtle" aria-label="编辑助记名"
                onClick={()=>setEditing(true)}>✎</Button>}
          </div></DialogTitle>
          <DialogContent>
            <div className="detail-columns">
              <div className="detail-info">
                <div className="detail-grid">
                  {readSelect('类型',node.type||'computer',typeOptions)}
                  {readSelect('实时状态',payload?.status||'unknown',
                    Object.entries(statuses).map(([id,name])=>[id,name]))}
                  {readSelect('所属集群',node.cluster||'',clusterOptions)}
                  <Field label="MAC 地址" className="detail-field">
                    {(node.macs||[]).length?(node.macs||[]).map((mac,index)=><Input
                      key={index} aria-label={`MAC 地址 ${index+1}`} readOnly value={mac}/>):
                      <Input readOnly value="—"/>}
                  </Field>
                  <Field label="直达节点" className="detail-field">
                    {(payload?.links||[]).length?payload.links.map((name,index)=><Input
                      key={index} aria-label={`直达节点 ${index+1}`} readOnly value={name}/>):
                      <Input readOnly value="—"/>}
                  </Field>
                  <Field label="使用项目" className="detail-field">
                    {projectOptions.length?projectOptions.map(([id,name])=><label key={id}
                      className="detail-project"><input type="checkbox" checked={(node.projects||[]).includes(id)}
                      onChange={()=>{}}/>{name}</label>):<Input readOnly value="闲置"/>}
                  </Field>
                  {node.desktop_commands&&<Field label="终端会话" className="detail-field">
                    <Select value={mode} onChange={(_,data)=>setMode(data.value)}>
                      <option value="standard">普通 SSH</option>
                      <option value="interactive">桌面会话命令</option>
                    </Select>
                  </Field>}
                  {node.rdp_available&&<Field label="RDP" className="detail-field"><Button
                    disabled={!node.rdp_available||payload?.status!=='online'}
                    onClick={()=>send('connect')}>连接</Button></Field>}
                </div>
                <Field label="服务概述" className="detail-field">
                  <Textarea readOnly={!editingServices} resize="vertical" value={editingServices?servicesDraft:node.services||''}
                    onChange={(_,data)=>setServicesDraft(data.value)} />
                </Field>
                {editingServices?<><Button size="small" disabled={saving} onClick={saveServices}>保存</Button>
                  <Button size="small" onClick={()=>setEditingServices(false)}>取消</Button></>:
                  <Button size="small" appearance="subtle" onClick={()=>setEditingServices(true)}>编辑服务概述</Button>}
                {notice&&<Text role="status">{notice}</Text>}
              </div>
              <TerminalPane node={node} mode={mode}/>
            </div>
          </DialogContent>
          <DialogActions><Button appearance="primary" onClick={()=>send('close')}>关闭</Button></DialogActions>
        </DialogBody>
      </DialogSurface>
    </Dialog>
  </FluentProvider>;
}

createRoot(document.getElementById('detail-root')).render(<Detail/>);
send('ready');
