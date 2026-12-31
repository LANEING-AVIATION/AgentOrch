"""Native Word operations in the logged-in Windows desktop."""
import argparse
import base64
import json
from pathlib import Path
import uuid
from .tui import Store
from .virtual_machine import host_transport


def execute(connection, script):
    channel = connection.open_session(timeout=10)
    channel.settimeout(160)
    encoded = base64.b64encode(script.encode('utf-16le')).decode()
    channel.exec_command('powershell.exe -NoProfile -NonInteractive -EncodedCommand ' + encoded)
    output = channel.makefile().read().decode('utf-8', 'replace')
    error = channel.makefile_stderr().read().decode('utf-8', 'replace')
    if channel.recv_exit_status():
        raise ValueError(error[-700:] or output[-700:])
    return output.strip()


class WordSession:
    def __init__(self,node):
        store=Store()
        matches=[k for k,v in store.info['machines'].items()
                 if node in (k,v.get('name'),v.get('mnemonic')) or store.info['mac_index'].get(node.lower())==k]
        if len(matches)!=1 or store.info['machines'][matches[0]].get('platform')!='windows':
            raise ValueError('Expected a registered Windows host')
        self.connection=host_transport(store,matches[0])
        self.folder=r'C:\ProgramData\AgentOrch\Word-'+uuid.uuid4().hex
        self.sftp=self.connection.open_sftp_client()
        self.sftp.get_channel().settimeout(30)
        self.sftp.mkdir(self.folder)
        adapter=Path(__file__).resolve().parents[2]/'runtime/windows/word_native.ps1'
        self.upload('word_native.ps1',b'\xef\xbb\xbf'+adapter.read_bytes())
        self.upload('word_hidden.vbs',adapter.with_name('word_hidden.vbs').read_bytes())

    def upload(self,name,data):
        with self.sftp.open(self.folder+'\\'+name,'wb') as stream:
            stream.write(data)

    def close(self):
        try:
            for name in self.sftp.listdir(self.folder):
                self.sftp.remove(self.folder+'\\'+name)
            self.sftp.rmdir(self.folder)
        finally:
            self.connection.close()

    def call(self,request,assets=None,export=None):
        for name,source in (assets or {}).items():
            if not name.isascii() or not name.replace('.','').isalnum():
                raise ValueError('Invalid image name')
            self.upload(name,Path(source).read_bytes())
        self.upload('request.json',json.dumps(request,ensure_ascii=False).encode())
        worker=r"""
$ErrorActionPreference='Stop'
try {
  $reply=& 'DIR\word_native.ps1' -RequestPath 'DIR\request.json'
} catch {
  $reply=@{error=$_.Exception.Message;line=$_.InvocationInfo.ScriptLineNumber;trace=$_.ScriptStackTrace} | ConvertTo-Json -Compress
}
[IO.File]::WriteAllText('DIR\result.tmp',[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($reply)))
[IO.File]::Move('DIR\result.tmp','DIR\result.txt')
""".replace('DIR',self.folder)
        task=base64.b64encode(worker.encode('utf-16le')).decode()
        script=r"""
$ErrorActionPreference='Stop'
$name='AgentOrch-Word-ID'
$out='DIR\result.txt'
Remove-Item $out -ErrorAction SilentlyContinue
$a=New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\wscript.exe" -Argument '//B //NoLogo "DIR\word_hidden.vbs" TASK'
$p=New-ScheduledTaskPrincipal -UserId ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $name -Action $a -Principal $p | Out-Null
try {
  Start-ScheduledTask -TaskName $name
  for($i=0;$i -lt 480 -and !(Test-Path $out);$i++){Start-Sleep -Milliseconds 250}
  if(!(Test-Path $out)){throw 'Word timeout. Inspect before retrying.'}
  Get-Content $out
} finally {Unregister-ScheduledTask $name -Confirm:$false}
""".replace('DIR',self.folder).replace('ID',uuid.uuid4().hex).replace('TASK',task)
        result=json.loads(base64.b64decode(execute(self.connection,script)))
        if 'error' in result:
            raise ValueError(result)
        if export:
            self.sftp.get(self.folder+r'\review.pdf',str(export))
        return result


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('node')
    parser.add_argument('document')
    parser.add_argument('action',choices=['inspect','section','pdf','com'])
    parser.add_argument('path',nargs='?',type=Path)
    parser.add_argument('--save',action='store_true')
    args=parser.parse_args()
    request=dict(document=args.document,action=args.action,save=args.save)
    assets={}
    if args.action=='section':
        section=json.loads(args.path.read_text(encoding='utf8'))
        request.update({k:section[k] for k in ('title','start','blocks','counts')})
        assets={b['file']:args.path.parent/b['file'] for b in request['blocks'] if b['kind']=='image'}
    if args.action=='com':
        data=json.loads(args.path.read_text(encoding='utf8'))
        request.update({k:data[k] for k in ('path','root','op','member','value','each','where') if k in data})
    if args.action=='pdf' and not args.path:
        parser.error('An output path is required')
    session=WordSession(args.node)
    try:
        print(json.dumps(session.call(request,assets,args.path if args.action=='pdf' else None),ensure_ascii=False))
    finally:
        session.close()


if __name__=='__main__':
    main()
