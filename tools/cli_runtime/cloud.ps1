param(
    [Parameter(Mandatory)][string]$Serial,
    [Parameter(Mandatory)][string]$Receipt,
    [string]$ProtectedInput,
    [switch]$ApprovalChecks,
    [switch]$Flash
)
# PowerShell 7 on the Windows account holding the one-time DPAPI file.
# Pipe only an encrypted challenge response to the verified QA instrumentation.
$ErrorActionPreference='Stop'
$live=$PSBoundParameters.ContainsKey('ProtectedInput')
if($ApprovalChecks -and (!$live -or $Flash)){throw 'One live QA mode required'}
$mode=if($ApprovalChecks){'liveapproval'}elseif($live -and $Flash){'liveflash'}elseif($live){'live'}else{'wire'}
$state=Get-Content -LiteralPath $Receipt -Raw|ConvertFrom-Json
$bridge=Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
function Invoke-QABridge {
    $out=(& $bridge -s $Serial @args 2>$null) -join "`n"
    if($LASTEXITCODE){throw 'Device operation failed'}
    return $out.Trim()
}
if($Serial -ne $state.serial -or $Serial -notmatch '^[a-zA-Z0-9]+$'){throw 'QA serial'}
$hostId='dev.vklab.lab.cliproof'
foreach($id in @($hostId,($hostId+'.test'),($hostId+'.runtime'))){
    $where=Invoke-QABridge shell pm path $id
    if($where -notmatch '^package:/data/app/[A-Za-z0-9_~=./+-]+/base.apk$'){throw 'Unexpected package path'}
    $actual=(Invoke-QABridge shell sha256sum $where.Substring(8)).Split(' ')[0]
    if($actual -notmatch '^[a-f0-9]{64}$' -or $actual -cne $state.$id){throw 'QA digest mismatch'}
}
if((Invoke-QABridge shell getprop ro.product.cpu.abi) -ne 'arm64-v8a'){throw 'ARM64 only'}
$levels=Invoke-QABridge shell dumpsys thermalservice
if($levels -notmatch 'Thermal Status:\s*([012])\b'){throw 'Allow device to cool'}
$start=[Diagnostics.ProcessStartInfo]::new()
$start.FileName=$bridge
$start.CreateNoWindow=$true
$start.UseShellExecute=$false
$start.RedirectStandardOutput=$true
$start.RedirectStandardError=$true
$start.Arguments="-s $Serial shell am instrument -w -r -e exercise cli-proof-$mode $hostId.test/dev.vklab.lab.StudioAiChecks"
$proc=[Diagnostics.Process]::Start($start)
$deadline=[DateTime]::UtcNow.AddSeconds(235)
$sent=$false
$complete=$false
try {
    while([DateTime]::UtcNow -lt $deadline){
        $line=$proc.StandardOutput.ReadLineAsync().WaitAsync([TimeSpan]::FromSeconds(212)).GetAwaiter().GetResult()
        if($null -eq $line){break}
        if($line -match '^INSTRUMENTATION_STATUS: challenge=(vfproof[a-f0-9]{32})\.([a-zA-Z0-9+/=]{300,450})$'){
            if($sent){throw 'Duplicate challenge'}
            $socketName=$Matches[1]
            $pub=[Convert]::FromBase64String($Matches[2])
            $rsa=[Security.Cryptography.RSA]::Create()
            $client=[Net.Sockets.TcpClient]::new()
            $port=$null
            try {
                $used=0
                $rsa.ImportSubjectPublicKeyInfo($pub,[ref]$used)
                if($rsa.KeySize -ne 2048 -or $used -ne $pub.Length){throw 'Unexpected public key'}
                $port=Invoke-QABridge forward tcp:0 "localabstract:$socketName"
                if($port -notmatch '^[1-9][0-9]{3,4}$'){throw 'Local transport'}
                $client.Connect([Net.IPAddress]::Loopback,[int]$port)
                if($live){
                    $s=ConvertTo-SecureString (Get-Content -LiteralPath $ProtectedInput -Raw)
                    $key=[System.Net.NetworkCredential]::new('', $s).Password
                    if($key -cnotmatch '^[!-~]{12,185}$'){throw 'Invalid handoff'}
                }else{$key='offline-handoff-test'}
                $plain=[Text.Encoding]::ASCII.GetBytes($key)
                $encrypted=$rsa.Encrypt($plain,[Security.Cryptography.RSAEncryptionPadding]::OaepSHA256)
                $client.GetStream().Write($encrypted,0,$encrypted.Length)
                $sent=$true
                "handoff=$mode"
            }finally{
                if($plain){[Array]::Clear($plain,0,$plain.Length)}
                $plain=$null
                $key=$null
                if($s){$s.Dispose()}
                $s=$null
                $rsa.Dispose()
                $client.Dispose()
                if($port -match '^[1-9][0-9]{3,4}$'){$null=Invoke-QABridge forward --remove "tcp:$port"}
            }
        }elseif($ApprovalChecks -and $line -match '^INSTRUMENTATION_RESULT: (gets|listed|(?:flash|next|pro)(?:Http|Code|Call|Exec|Direct|Resume|Target|Compiled|Final|Tools|Prompts|Posts|Routes|Request|Awake))=([A-Za-z0-9_./-]{0,136})$'){
            $Matches[1]+'='+$Matches[2]
        }elseif($line -match '^INSTRUMENTATION_RESULT: (handoff|stage|worker|posts|tools|providerPosts|code|http|edited|echoLiteral|undone|redone|canUndo|console|signedOut|needsUser|rpcStatus|mcp|failure|verifiedRun|finalText|providerStatus|codeMode|twoMcp)=([A-Za-z0-9_./-]{1,64})$'){
            $Matches[1]+'='+$Matches[2]
        }elseif($line -match '^INSTRUMENTATION_RESULT: location=.*?(CliCloud|CliDevice|ApprovalCloud)Checks\.java:(\d+)'){
            'line='+$Matches[1]+$Matches[2]
        }elseif($line -match '^INSTRUMENTATION_CODE: -1$'){$complete=$true}
    }
    if(!$complete -or !$sent){throw 'QA exchange incomplete'}
    'completed=true'
}finally{
    $proc.Dispose()
    [GC]::Collect()
}
