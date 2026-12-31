"""Numbered, form-driven lifecycle editor for the two private topology files."""

from __future__ import annotations

import argparse
from copy import deepcopy
from getpass import getpass
import json
import os
from pathlib import Path
import re
import socket
import tempfile

from .access_audit import coverage
from .port_policy import next_relay_port, relay_ports
from .topology_model import validate_sections

AUTH = Path('/home/laneing/TPDIR/DS/Auth/Orch')
MAC = re.compile(r'^(?:[0-9a-f]{2}:){5}[0-9a-f]{2}$')

SCHEMAS = {
    'machines': {'name':'text','mnemonic':'text','services':'text',
                 'access_classification':'choice:public,private',
                 'platform':'choice:windows,linux',
                 'aliases':'list:alias','operating_systems':'list:platform',
                 'projects':'list:project','parent':'ref:machine',
                 'virtualization':'choice:hyper_v,wsl2,third_party',
                 'wsl':'dict:wsl',
                 'cluster':'ref:cluster'},
    'routes': {'id':'text','target':'ref:machine','protocol':'choice:ssh,winrm,tcp',
               'endpoint':'text','port':'port','username':'text',
               'credential':'ref:credential','host_key':'ref:host_key',
               'via':'list:machine','probe':'dict:probe',
               'ssh_session_mode':'choice:standard,interactive',
               'terminal_profile':'text','network_mode':'choice:nat_forward',
               'source_operating_system':'choice:windows,linux',
               'target_operating_system':'choice:windows,linux'},
    'network_links': {'id':'text','from':'ref:machine','to':'ref:machine',
                      'direction':'choice:forward,reverse,bidirectional',
                      'label':'text','evidence':'text','status_probe':'text',
                      'reverse_route_ids':'list:route','physical_endpoint':'bool'},
    'outbound_paths': {'id':'text','source':'ref:machine','target':'ref:machine',
                       'direction':'choice:forward,reverse',
                       'source_interface':'text','source_address':'text',
                       'network_boundary':'text','endpoint':'text','port':'port',
                       'probe_via':'ref:route'},
    'elements': {'id':'text','source_mac':'text','target_ip':'text',
                 'network_mode':'choice:bridged,dedicated,host_only,isolated,nat',
                 'target':'ref:machine','protocol':'choice:ssh,winrm',
                 'port':'port'},
    'clusters': {'name':'text','manager':'ref:machine','members':'list:machine'},
    'subnets': {'name':'text','members':'list:machine','parent':'ref:subnet',
                'evidence':'text'},
    'projects': {'name':'text'},
    'rdp_sessions': {'username':'text','password_mode':'text',
                     'confirm_empty_login':'bool',
                     'graphics':'choice:legacy,modern','security':'text',
                     'certificate':'text','color_depth':'port',
                     'lease_seconds':'port','candidates':'list:candidate',
                     'before_connect':'dict:before_connect'},
    'credentials': {'method':'text','username':'text','password':'secret',
                    'private_key':'secret','identity_file':'text',
                    'token':'secret','shared_secret':'secret'},
    'host_keys': {'alias':'text','keys':'list:text'},
    'tunnels': {'protocol':'text','relay':'ref:machine',
                'bind_endpoint':'text','bind_port':'port',
                'credential':'ref:credential','forwards':'list:tunnel_forward',
                'server_endpoint':'text','server_port':'port',
                'service_name':'text','ssh_forward':'dict:tunnel_forward'},
}
NESTED = {
    'wsl': {'distribution':'text','user':'text'},
    'alias': {'type':'choice:mac,network_device','value':'text','interface':'text','scope':'text'},
    'candidate': {'endpoint':'text','port':'port','access_route':'ref:route'},
    'probe': {'expected_hostname':'text','dynamic_address':'text',
              'proxy_route':'ref:route','proxy_endpoint':'text',
              'identity_only':'bool','username':'text','host_key_alias':'text',
              'endpoint':'text'},
    'before_connect': {'action':'choice:windows_display_idle',
                       'access_route':'ref:route','seconds':'port'},
    'forward': {'direction':'choice:local,remote','bind':'text',
                'listen_port':'port','target_host':'text','target_port':'port'},
    'tunnel_forward': {'local_port':'port','remote_port':'port'},
}
COLLECTIONS = [('machines','计算机'),('routes','管理路由'),
               ('elements','网卡到目标 IP 的连接'),
               ('network_links','拓扑连线'),('outbound_paths','旧版网卡路径'),
               ('clusters','集群'),('subnets','子网'),('projects','项目'),
               ('rdp_sessions','RDP 会话'),('credentials','凭据'),
               ('host_keys','主机密钥'),('tunnels','隧道')]
DICT_COLLECTIONS = {'machines','clusters','subnets','projects','rdp_sessions',
                    'credentials','host_keys','tunnels'}


def validate(config: dict, info: dict) -> None:
    machines=info['machines']; projects=info['projects']
    index={}
    for key,node in machines.items():
        if not MAC.fullmatch(key) and not node.get('wsl'): raise ValueError(f'无效主 MAC: {key}')
        if node.get('platform') not in (None,'windows','linux'):
            raise ValueError(f'无效平台: {key}')
        if node.get('platform') and node.get('operating_systems') and node['platform'] not in node['operating_systems']:
            raise ValueError(f'当前平台不在系统列表: {key}')
        for os_name in node.get('operating_systems',[]):
            if os_name not in ('windows','linux'): raise ValueError(f'无效系统: {key}')
        aliases=node.get('aliases',[])
        if not node.get('wsl') and key not in [x.get('value') for x in aliases]:
            raise ValueError(f'主 MAC 缺少别名: {key}')
        for alias in aliases:
            value=alias.get('value','').lower()
            if alias.get('type')=='mac' and not MAC.fullmatch(value):
                raise ValueError(f'无效 MAC: {value}')
            if value in index and index[value]!=key:raise ValueError(f'别名重复: {value}')
            index[value]=key
        for project in node.get('projects',[]):
            if project not in projects:raise ValueError(f'项目不存在: {project}')
        if node.get('parent') and node['parent'] not in machines:
            raise ValueError(f'父节点不存在: {key}')
        if node.get('wsl'):
            from .virtual_machine import wsl_command, wsl_id
            if node.get('virtualization')!='wsl2' or node.get('platform')!='linux' or not node.get('parent'):
                raise ValueError(f'WSL 节点需要 Linux 平台和宿主机: {key}')
            wsl_command(node['wsl'])
            if key != wsl_id(node['parent'],node['wsl']):
                raise ValueError(f'WSL 标识与宿主机或发行版不匹配: {key}')
        if node.get('cluster') and node['cluster'] not in info['clusters']:
            raise ValueError(f'集群不存在: {key}')
    if info.get('mac_index')!=index:raise ValueError('MAC 索引与别名不一致')
    for key,node in config['nodes'].items():
        if key.startswith('cluster:') and key[8:] in info['clusters']:
            continue
        if key not in machines:raise ValueError(f'连接节点无计算机记录: {key}')
        if node.get('platform') not in (None,'windows','linux'):
            raise ValueError(f'连接节点平台无效: {key}')
    for key,cluster in info['clusters'].items():
        if cluster.get('manager') not in machines:raise ValueError(f'集群管理节点不存在: {key}')
        for member in cluster.get('members',[]):
            if member not in machines:raise ValueError(f'集群成员不存在: {member}')
    for key,subnet in info['subnets'].items():
        if subnet.get('parent') and subnet['parent'] not in info['subnets']:
            raise ValueError(f'父子网不存在: {key}')
        for member in subnet.get('members',[]):
            if member not in machines:raise ValueError(f'子网成员不存在: {member}')
    route_ids=set()
    for route in config['routes']:
        if not route.get('id') or route['id'] in route_ids:raise ValueError('路由 ID 缺失或重复')
        route_ids.add(route['id'])
        if route.get('ssh_session_mode','standard') not in ('standard','interactive'):
            raise ValueError(f"无效 SSH 会话模式: {route['id']}")
        if route.get('ssh_session_mode')=='interactive' and route.get('protocol')!='ssh':
            raise ValueError(f"交互会话模式需要 SSH 路由: {route['id']}")
        if route.get('target') not in machines:raise ValueError(f"路由目标不存在: {route['id']}")
        if route.get('credential') and route['credential'] not in config['credentials']:
            raise ValueError(f"路由凭据不存在: {route['id']}")
        if route.get('host_key') and route['host_key'] not in config['host_keys']:
            raise ValueError(f"主机密钥不存在: {route['id']}")
        for hop in route.get('via',[]):
            if hop not in machines:raise ValueError(f'路由中继不存在: {hop}')
    for path in config.get('outbound_paths',[]):
        for field in ('source','target'):
            if path.get(field) not in machines:raise ValueError(f'网卡路径节点不存在: {path.get("id")}')
        if path.get('probe_via') and path['probe_via'] not in route_ids:
            raise ValueError(f'网卡路径探测路由不存在: {path.get("id")}')
    for link in info.get('network_links',[]):
        for field in ('from','to'):
            if link.get(field) not in machines:raise ValueError(f'连线节点不存在: {link.get("id")}')
        for route in link.get('reverse_route_ids',[]):
            if route not in route_ids:raise ValueError(f'连线反向路由不存在: {route}')
    for machine,profile in config.get('rdp_sessions',{}).items():
        if machine not in machines:raise ValueError(f'RDP 节点不存在: {machine}')
        for candidate in profile.get('candidates',[]):
            if candidate.get('access_route') and candidate['access_route'] not in route_ids:
                raise ValueError(f'RDP 接入路由不存在: {candidate["access_route"]}')
    relay_ports(config)
    validate_sections(config, info)


class Store:
    def __init__(self, auth: Path = AUTH):
        self.paths=(auth/'AgentOrch.json',auth/'AgentOrchInfo.json')
        self.config=json.loads(self.paths[0].read_text())
        self.info=json.loads(self.paths[1].read_text())
        self.config.setdefault('elements',[])
        validate(self.config,self.info)

    def collection(self, name: str):
        return (self.info if name in {'machines','network_links','clusters','subnets','projects'}
                else self.config)[name]

    def mutate(self, operation) -> None:
        previous=(deepcopy(self.config),deepcopy(self.info))
        try:
            operation()
            self.info['mac_index']={alias['value'].lower():key
                for key,node in self.info['machines'].items()
                for alias in node.get('aliases',[])}
            for key,node in self.info['machines'].items():
                self.config['nodes'].setdefault(key,{})
                current=self.config['nodes'][key]
                current['kind']='virtual_machine' if node.get('parent') else 'computer'
                if node.get('parent'):current['parent']=node['parent']
                else:current.pop('parent',None)
                if node.get('operating_systems'):
                    self.config['nodes'][key]['operating_systems']=node['operating_systems']
                else:self.config['nodes'][key].pop('operating_systems',None)
                if node.get('platform'):
                    self.config['nodes'][key]['platform']=node['platform']
                else:self.config['nodes'][key].pop('platform',None)
            for key in list(self.config['nodes']):
                if key.startswith('cluster:') and key[8:] not in self.info['clusters']:
                    del self.config['nodes'][key]
            for key in self.info['clusters']:
                self.config['nodes'].setdefault('cluster:'+key,{})['kind']='cluster'
            validate(self.config,self.info)
            self.save()
        except Exception:
            self.config,self.info=previous
            raise

    def save(self) -> None:
        staged=[]
        for path,data in zip(self.paths,(self.config,self.info)):
            fd,temp=tempfile.mkstemp(prefix='.agentorch-',dir=path.parent)
            try:
                os.fchmod(fd,path.stat().st_mode & 0o777)
                with os.fdopen(fd,'w',encoding='utf-8') as stream:
                    json.dump(data,stream,ensure_ascii=False,indent=2)
                    stream.write('\n');stream.flush();os.fsync(stream.fileno())
                staged.append((path,Path(temp)))
            except Exception:
                Path(temp).unlink(missing_ok=True);raise
        originals=[path.read_bytes() for path,_ in staged]
        try:
            for path,temp in staged:os.replace(temp,path)
        except Exception:
            for (path,_),content in zip(staged,originals):
                path.write_bytes(content)
            raise
        finally:
            for _,temp in staged:temp.unlink(missing_ok=True)


def numbered(title: str, options: list[str]) -> int:
    print('\n'+title)
    for index,item in enumerate(options,1):print(f'{index}. {item}')
    print('0. 返回')
    while True:
        value=input('编号: ').strip()
        if value.isdecimal() and 0<=int(value)<=len(options):return int(value)-1
        print('请输入有效编号')


def reference(store: Store, kind: str) -> str | None:
    table={'machine':store.info['machines'],'cluster':store.info['clusters'],
           'subnet':store.info['subnets'],'project':store.info['projects'],
           'credential':store.config['credentials'],'host_key':store.config['host_keys'],
           'route':{r['id']:r for r in store.config['routes']}}[kind]
    keys=list(table)
    choice=numbered('选择 '+kind,keys)
    return keys[choice] if choice>=0 else None


def scalar(store: Store, kind: str, current=None):
    if kind.startswith('ref:'):return reference(store,kind[4:])
    if kind.startswith('choice:'):
        choices=kind[7:].split(',')
        index=numbered('选择值',choices)
        return choices[index] if index>=0 else current
    if kind=='bool':
        index=numbered('布尔值',['是','否'])
        return (index==0) if index>=0 else current
    if kind=='platform':return scalar(store,'choice:windows,linux',current)
    if kind=='project':return reference(store,'project')
    if kind=='machine':return reference(store,'machine')
    if kind=='route':return reference(store,'route')
    prompt='新值'
    if kind=='secret':
        value=getpass(f'{prompt}（不回显，回车保持）: ')
    else:value=input(f'{prompt}（回车保持，输入 - 清空）: ')
    if not value:return current
    if value=='-':return None
    if kind=='port':
        number=int(value)
        if not 1<=number<=65535:raise ValueError('数值超出 1..65535')
        return number
    return value


def edit_fields(store: Store, value: dict, schema: dict) -> dict:
    value=deepcopy(value)
    fields=list(schema)
    while True:
        labels=[f'{key}: '+('已设置' if schema[key]=='secret' and value.get(key) else
                str(value.get(key,'—'))[:68]) for key in fields]
        index=numbered('编辑字段（0 保存）',labels)
        if index<0:return value
        key=fields[index];kind=schema[key]
        if kind.startswith('list:'):
            value[key]=edit_list(store,value.get(key,[]),kind[5:])
        elif kind.startswith('dict:'):
            item=value.get(key,{})
            if kind[5:]=='tunnel_forward' and not item:
                item={'remote_port':next_relay_port(store.config)}
            value[key]=edit_fields(store,item,NESTED[kind[5:]])
        else:
            result=scalar(store,kind,value.get(key))
            if result is None:value.pop(key,None)
            else:value[key]=result


def edit_list(store: Store, values: list, kind: str) -> list:
    values=deepcopy(values)
    while True:
        index=numbered('列表项目（末项为新增）',
                       [str(item)[:75] for item in values]+['新增项目'])
        if index<0:return values
        if index==len(values):
            seed={'remote_port':next_relay_port(store.config,
                reserved=[item['remote_port'] for item in values if 'remote_port' in item])} if kind=='tunnel_forward' else {}
            item=edit_fields(store,seed,NESTED[kind]) if kind in NESTED else scalar(store,kind)
            if item is not None:values.append(item)
        else:
            action=numbered('操作',['编辑','删除'])
            if action==1:values.pop(index)
            elif action==0:
                item=edit_fields(store,values[index],NESTED[kind]) if kind in NESTED else scalar(store,kind,values[index])
                if item is not None:values[index]=item


def dependencies(store: Store, key: str) -> list[str]:
    reasons=[]
    for name,node in store.info['machines'].items():
        if name!=key and node.get('parent')==key:reasons.append('子虚拟机 '+name)
    for name,cluster in store.info['clusters'].items():
        if cluster.get('manager')==key or key in cluster.get('members',[]):reasons.append('集群 '+name)
    for name,subnet in store.info['subnets'].items():
        if key in subnet.get('members',[]):reasons.append('子网 '+name)
    for route in store.config['routes']:
        if route.get('target')==key or key in route.get('via',[]):reasons.append('路由 '+route['id'])
    for link in store.info['network_links']:
        if key in (link.get('from'),link.get('to')):reasons.append('连线 '+link['id'])
    if key in store.config['rdp_sessions']:reasons.append('RDP 会话')
    for path in store.config.get('outbound_paths',[]):
        if key in (path.get('source'),path.get('target')):reasons.append('网卡路径 '+path['id'])
    for element in store.config.get('elements',[]):
        if store.info.get('mac_index',{}).get(element.get('source_mac'))==key or element.get('target')==key:
            reasons.append('连接单元 '+element['id'])
    for project in store.info['machines'][key].get('projects',[]):reasons.append('项目 '+project)
    return reasons


def manage(store: Store, name: str) -> None:
    while True:
        table=store.collection(name)
        index=numbered(name,['查看','新增','编辑','删除'])
        if index<0:return
        if index==0:
            for key,item in (table.items() if isinstance(table,dict) else enumerate(table)):
                label=item.get('mnemonic') or item.get('name') or item.get('id') or str(key)
                print(key,label)
            continue
        if index==1:
            key=input('唯一 ID / 主 MAC: ').strip().lower() if name in DICT_COLLECTIONS else None
            if name in DICT_COLLECTIONS and (not key or key in table):
                print('ID 为空或已存在');continue
            item=edit_fields(store,{},SCHEMAS[name])
            if name=='machines':
                item.setdefault('aliases',[{'type':'mac','value':key}])
                if not item.get('platform') and not item.get('operating_systems'):
                    print('新计算机必须选择 Windows/Linux 平台或登记双系统列表')
                    continue
            try:
                def add():
                    current=store.collection(name)
                    if key is not None:current[key]=item
                    else:current.append(item)
                store.mutate(add)
                print('已保存')
            except Exception as error:print('未保存:',error)
            continue
        keys=list(table) if isinstance(table,dict) else list(range(len(table)))
        selected=numbered('选择记录',[str(k) for k in keys])
        if selected<0:continue
        key=keys[selected];item=table[key]
        if index==2:
            edited=edit_fields(store,item,SCHEMAS[name])
            try:store.mutate(lambda: store.collection(name).__setitem__(key,edited));print('已保存')
            except Exception as error:print('未保存:',error)
        if index==3:
            if name=='machines':
                blocked=dependencies(store,key)
                if blocked:print('先处理依赖: '+', '.join(blocked));continue
            if input('输入 DELETE 确认删除: ').strip()!='DELETE':continue
            def remove():
                if name=='machines':store.config['nodes'].pop(key,None)
                current=store.collection(name)
                if isinstance(current,dict):del current[key]
                else:current.pop(key)
            try:store.mutate(remove);print('已删除')
            except Exception as error:print('未删除:',error)


def discover() -> None:
    host=input('目标地址: ').strip()
    port=int(input('端口: ').strip())
    try:
        with socket.create_connection((host,port),timeout=3):
            print('TCP 可达；仍需验证身份和 MAC 后再注册')
    except OSError as error:print('TCP 不可达:',type(error).__name__)


def show_coverage(store: Store) -> None:
    print('\n配置覆盖率（非实时连通性；交互桌面代理尚未部署）')
    for node in coverage(store.config,store.info):
        authenticated=sum(route['authenticated_candidate'] for route in node['ssh_routes'])
        cluster=next((route['via_cluster_manager'] for route in node['ssh_routes']
                      if route['via_cluster_manager']),None)
        print(f"{node['name']}: 系统={','.join(node['platforms']) or '未确认'} "
              f"SSH 候选={authenticated}/{len(node['ssh_routes'])} "
              f"RDP={'已配置' if node['rdp_profile'] else '无'}"
              + (f' 集群入口={cluster}' if cluster else ''))


def main() -> None:
    parser=argparse.ArgumentParser(description='AgentOrch node and relationship lifecycle TUI')
    parser.add_argument('--auth-dir',type=Path,default=AUTH)
    args=parser.parse_args()
    store=Store(args.auth_dir)
    options=['从起点 MAC 与目标 IP 添加节点/连接','发现/探测节点']+[label for _,label in COLLECTIONS]+['添加虚拟机','进入 WSL','校验全部配置','查看访问覆盖率']
    while True:
        selected=numbered('AgentOrch 节点与关系管理',options)
        if selected<0:return
        if selected==0:
            from .onboarding import add
            try:
                result=add(input('起点 MAC: ').strip(),input('目标 IP: ').strip(),store)
                print('操作结果:',{key:value for key,value in result.items() if key!='credential'})
            except (ValueError,OSError) as error:print('未添加:',error)
        elif selected==1:discover()
        elif selected in (len(options)-4,len(options)-3):
            from .virtual_machine import enroll, open_wsl
            try:
                if selected==len(options)-4:enroll(store)
                else:
                    guests=[key for key,node in store.info['machines'].items() if node.get('wsl')]
                    choice=numbered('选择 WSL 节点',guests)
                    if choice>=0:open_wsl(store,guests[choice])
            except (ValueError,OSError) as error:print('操作失败:',error)
        elif selected==len(options)-2:validate(store.config,store.info);print('配置有效')
        elif selected==len(options)-1:show_coverage(store)
        else:manage(store,COLLECTIONS[selected-2][0])


if __name__=='__main__':
    main()
