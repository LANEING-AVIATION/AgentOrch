param(
    [ValidateSet('ListOpen','FindOpen','Append','Replace')][string]$Action = 'ListOpen',
    [string]$DocumentName = '',
    [string]$Payload = ''
)

$ErrorActionPreference = 'Stop'
$session = [Diagnostics.Process]::GetCurrentProcess().SessionId
if ($session -eq 0) { throw 'Word requires an interactive desktop' }
if ($Payload) {
    $request = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($Payload)) | ConvertFrom-Json
    $DocumentName = $request.document
}
$word = [Runtime.InteropServices.Marshal]::GetActiveObject('Word.Application')
$documents = @($word.Documents)
if ($Action -ne 'ListOpen') {
    if (-not $DocumentName) { throw 'DocumentName is required' }
    $documents = @($documents | Where-Object {
        $_.Name -eq $DocumentName -or $_.FullName -eq $DocumentName
    })
    if ($documents.Count -ne 1) { throw 'Expected exactly one open document' }
}
$result = [ordered]@{SessionId=$session; Documents=@($documents | ForEach-Object {
    [pscustomobject]@{Name=[string]$_.Name; FullName=[string]$_.FullName}
})}
if ($Action -in 'Append','Replace') {
    $doc = $documents[0]
    function Get-Span($start, $end) {
        $span = $doc.Content.Duplicate
        $span.SetRange($start, $end)
        return $span
    }
    if ($doc.ReadOnly -or $doc.ProtectionType -ne -1) { throw 'Document is protected' }
    $text = [string]$request.text
    if (!$text) { throw 'Text is required' }
    $text = $text.Replace("`r`n","`r").Replace("`n","`r")
    if ($Action -eq 'Append') {
        if ($doc.Content.Text.TrimEnd([char]13).EndsWith($text)) {
            $position = $doc.Content.End - 1 - $text.Length
            $range = (Get-Span $position ($position+$text.Length))
        } else {
        $position = $doc.Content.End - 1
        $range = Get-Span $position $position
        if ($position -gt 0) { $text = "`r" + $text }
        }
    } else {
        $search = [string]$request.search
        if (!$search) { throw 'Search text is required' }
        $range = $doc.Content.Duplicate
        $find = $range.Find
        $find.ClearFormatting()
        $find.MatchWildcards = $false
        $find.MatchCase = $true
        $find.MatchWholeWord = $false
        $find.Wrap = 0
        $find.Text = $search
        if (!$find.Execute() -or $range.Text -cne $search) { throw 'Exact text unavailable' }
        $remaining = Get-Span $range.End $doc.Content.End
        if ($remaining.Text.Contains($search)) { throw 'Multiple matches' }
        $position = $range.Start
    }
    if ($range.Text -cne $text) { $range.Text = $text }
    if ((Get-Span $position ($position+$text.Length)).Text -cne $text) { throw 'Readback failed' }
    $doc.Activate()
    $visibleRange = (Get-Span $position ($position+$text.Length))
    $visibleRange.Select()
    if ($request.save) { $doc.Save() }
    $result.Verified = $true
    $result.Saved = [bool]$doc.Saved
}
$json = $result | ConvertTo-Json -Depth 4 -Compress
'AGENTORCH_WORD:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json))
