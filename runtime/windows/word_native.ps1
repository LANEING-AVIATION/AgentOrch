param([string]$RequestPath)
$ErrorActionPreference='Stop'
$req=Get-Content -LiteralPath $RequestPath -Raw -Encoding UTF8 | ConvertFrom-Json
$word=[Runtime.InteropServices.Marshal]::GetActiveObject('Word.Application')
$docs=@($word.Documents | Where-Object {$_.FullName -eq $req.document -or $_.Name -eq $req.document})
if($docs.Count -ne 1){throw 'Expected exactly one open document'}
$doc=$docs[0]
$dir=Split-Path $RequestPath
if($req.action -eq 'com'){
    if($req.op -eq 'paragraphIndent'){
        $normal=$doc.Styles.Item(-1).NameLocal
        $changed=0
        $skipped=0
        foreach($p in $doc.Paragraphs){
            $r=$p.Range
            if($r.Information(12) -or $r.Style.NameLocal -ne $normal -or $r.InlineShapes.Count -or $r.Fields.Count){continue}
            if($r.Text.Trim().Length -eq 0 -or $r.Text.StartsWith('关键词')){continue}
            if($r.OMaths.Count -eq 1 -and $r.OMaths.Item(1).Type -eq 0){$skipped++;continue}
            $r.ParagraphFormat.CharacterUnitFirstLineIndent=[single]$req.value
            if($r.ParagraphFormat.CharacterUnitFirstLineIndent -ne $req.value){throw 'Indent readback failed'}
            $changed++
        }
        return (@{changed=$changed;display=$skipped;normal=$normal} | ConvertTo-Json -Compress)
    }
    $obj=$doc
    if($req.root -eq 'application'){$obj=$word}
    foreach($step in $req.path){
        $name=[string]$step.name
        if($name -notmatch '^[A-Za-z][A-Za-z0-9_]*$'){throw 'Invalid COM member'}
        if($step.call){
            $params=[object[]]$step.args
            $obj=$obj.GetType().InvokeMember($name,[Reflection.BindingFlags]::InvokeMethod,$null,$obj,$params)
        }
        else{$obj=$obj.$name}
    }
    if($req.op -eq 'members'){
        $obj | Get-Member -MemberType Property,Method | Select-Object Name,MemberType,Definition | ConvertTo-Json -Depth 4 -Compress
        return
    }
    if($req.op -eq 'set'){
        $name=[string]$req.member
        if($name -notmatch '^[A-Za-z][A-Za-z0-9_]*$'){throw 'Invalid property'}
        $obj.$name=$req.value
        $obj=$obj.$name
    }
    if([Runtime.InteropServices.Marshal]::IsComObject($obj)){
        $obj | Get-Member -MemberType Property,Method | Select-Object Name,Definition | ConvertTo-Json -Depth 4 -Compress
    }else{ConvertTo-Json -InputObject @{value=$obj} -Depth 4 -Compress}
    return
}

function Status {
    $h=@()
    foreach($p in $doc.Paragraphs){
        if($p.OutlineLevel -lt 10){$h+=([string]$p.Range.Text).Trim()}
    }
    $text=[string]$doc.Content.Text
    [ordered]@{version=$word.Version;build=$word.Build;document=$doc.FullName;active=$word.ActiveDocument.FullName;length=$doc.Content.End;
        paragraphs=$doc.Paragraphs.Count;headings=$h;math=$doc.OMaths.Count;images=$doc.InlineShapes.Count;
        tables=$doc.Tables.Count;endnotes=$doc.Endnotes.Count;fields=$doc.Fields.Count;
        saved=$doc.Saved;tracking=$doc.TrackRevisions;tail=$text.Substring([Math]::Max(0,$text.Length-90))}
}
function Span($a,$b){$r=$doc.Content.Duplicate; $r.SetRange($a,$b); $r}
function AtEnd { $i=$doc.Content.End-1; Span $i $i }
function Paragraph($style,$text) {
    $r=AtEnd
    $start=$r.Start
    $r.InsertAfter($text+[char]13)
    $p=(Span $start ($start+1)).Paragraphs.Item(1)
    $p.Range.Style=[int]$style
    $p
}
function WriteBlock($b) {
    switch($b.kind) {
        'paragraph' {
            $start=$doc.Content.End-1
            $r=AtEnd
            if($b.math){$r.InsertXML([string]$b.xml)}else{$r.InsertAfter([string]$b.text+[char]13)}
            $r=(Span $start ($doc.Content.End-1))
            if($r.End -le $start){throw 'Empty paragraph insertion'}
            if(!$r.Text.EndsWith([string][char]13)){(AtEnd).InsertAfter([string][char]13)}
            $p=(Span $start ($start+1)).Paragraphs.Item(1)
            $p.Range.Style=[int]$b.style
            if($b.display){$p.Range.ParagraphFormat.Alignment=1}
            if($p.Range.OMaths.Count -ne $b.math){throw "Math count mismatch at $start"}
            foreach($n in $b.notes){
                $loc=$p.Range.Duplicate
                $loc.Find.ClearFormatting()
                $loc.Find.Wrap=0
                $loc.Find.MatchWildcards=$false
                $loc.Find.Text=[string]$n.anchor
                if(!$loc.Find.Execute()){throw "Endnote anchor missing: $($n.anchor)"}
                $loc.Collapse(0)
                $note=$doc.Endnotes.Add($loc,[Type]::Missing,[string]$n.text)
                $italic=$note.Range.Duplicate
                $italic.Find.ClearFormatting()
                $italic.Find.Text=[string]$n.italic
                $italic.Find.Wrap=0
                if($italic.Find.Execute()){$italic.Font.Italic=-1}
            }
        }
        'image' {
            $p=Paragraph -1 ' '
            $r=$p.Range.Duplicate
            $r.End=$r.Start+1
            $pic=$doc.InlineShapes.AddPicture((Join-Path $dir $b.file),$false,$true,$r)
            $pic.LockAspectRatio=-1
            $pic.Width=285
            $pic.AlternativeText=$b.alt
            $p.Range.ParagraphFormat.Alignment=1
            $p.Range.ParagraphFormat.KeepWithNext=-1
        }
        'caption' {
            $label=[string]$b.label
            try{$null=$word.CaptionLabels.Item($label)}catch{$null=$word.CaptionLabels.Add($label)}
            $p=Paragraph -35 ($label+'  '+$b.text)
            $r=$p.Range.Duplicate
            $r.SetRange($r.Start+$label.Length+1,$r.Start+$label.Length+1)
            $field=$doc.Fields.Add($r,-1,('SEQ '+$label+' \* ARABIC'),$false)
            $null=$field.Update()
            if([int]$field.Result.Text -ne [int]$b.number){throw 'Caption number mismatch'}
            $p.Range.ParagraphFormat.Alignment=1
            if($label -eq '表'){$p.Range.ParagraphFormat.KeepWithNext=-1}
        }
        'table' {
            $table=$doc.Tables.Add((AtEnd),$b.rows.Count,$b.rows[0].Count)
            $table.Borders.Enable=1
            for($i=0;$i -lt $b.rows.Count;$i++){
                for($j=0;$j -lt $b.rows[$i].Count;$j++){
                    $cell=$table.Cell($i+1,$j+1).Range
                    $cell.Text=[string]$b.rows[$i][$j]
                }
            }
            $table.Rows.Item(1).HeadingFormat=-1
            $table.Rows.AllowBreakAcrossPages=0
            $table.Range.Font.Size=9
            $table.AutoFitBehavior(2)
        }
        default {throw 'Unsupported native operation'}
    }
}
if($req.action -eq 'inspect'){return (Status | ConvertTo-Json -Depth 6 -Compress)}
if($req.action -eq 'pdf'){
    $doc.ExportAsFixedFormat((Join-Path $dir 'review.pdf'),17)
    return (Status | ConvertTo-Json -Depth 6 -Compress)
}
if($req.action -notin 'section','sections'){throw 'Unsupported action'}
$sections=if($req.action -eq 'sections'){$req.sections}else{$req}
$checkStart=$req.start
foreach($section in $sections){
$req=$section
if($doc.ReadOnly -or $doc.ProtectionType -ne -1){throw 'Protected document'}
$doc.Activate()
$before=Status
if($before.length -ne $checkStart -or $before.tracking){throw 'Document changed or tracking enabled'}
$undo=$null
if([int]$word.Version.Split(".")[0] -ge 15){$undo=$word.UndoRecord}
if($undo){$undo.StartCustomRecord([string]$req.title)}
try {
    foreach($block in $req.blocks){WriteBlock $block}
    $result=Status
    foreach($k in 'math','images','tables','endnotes','fields'){
        if($result[$k]-$before[$k] -ne $req.counts.$k){throw "Unexpected $k count"}
    }
    if($undo){$undo.EndCustomRecord()}
} catch {
    if($undo){$undo.EndCustomRecord()}
    if($doc.Content.End -gt $before.length){if($undo){$null=$doc.Undo(1)}else{$null=(Span ($before.length-1) ($doc.Content.End-1)).Delete()}}
    throw
}
$checkStart=$result.length
}
if($req.save){$doc.Save()}
$result.saved=$doc.Saved
$result | ConvertTo-Json -Depth 6 -Compress
