param(
    [Parameter(Mandatory)][string]$Serial,
    [Parameter(Mandatory)][string]$Directory,
    [string]$Python = 'python',
    [string]$Sdk = (Join-Path $env:LOCALAPPDATA 'Android/Sdk')
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$Project = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$Scratch = (Resolve-Path (Join-Path $Project '.reference/tmp')).Path
$Work = (Resolve-Path -LiteralPath $Directory).Path
if (-not $Work.StartsWith($Scratch + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Directory must be a task-owned directory under .reference/tmp.'
}
for ($parent = Get-Item -LiteralPath $Work; $null -ne $parent; $parent = $parent.Parent) {
    if ($parent.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Linked scratch path.' }
}
$Base = 'https://huggingface.co/Horizon-Labs/multilingual-punctuation-truecase-small/resolve/7659418dcd2c0e44ecc6da3ea92e8443e3cf0f85'
$Artifacts = @{
    'tokenizer.json' = 'f34b44a6dc8a0eef651bfa10e8325057530152606a69d9c3b6ae02efb1558f0a'
    'onnx/model_quantized.onnx' = 'a732af171c17413f709d2a37550353cb92d0f07412fc5b7ed0cf7e34efa1ec57'
    'config.json' = '968fa6c797aa9048264d6be3765d462efa27639df5d6a580aef3e8bb187d60dc'
}
foreach ($artifact in $Artifacts.GetEnumerator()) {
    $target = Join-Path $Work ([IO.Path]::GetFileName($artifact.Key))
    if (!(Test-Path -LiteralPath $target)) {
        & curl.exe -fsSL --retry 2 --max-time 180 --output $target "$Base/$($artifact.Key)?download=true"
        if ($LASTEXITCODE -ne 0) { throw "Download failed: $($artifact.Key)" }
    }
    if ((Get-FileHash -LiteralPath $target).Hash -ne $artifact.Value) { throw "Hash mismatch: $($artifact.Key)" }
}
& $Python -B (Join-Path $PSScriptRoot 'prepare.py') $Work
if ($LASTEXITCODE -ne 0) { throw 'Reference tokenizer preparation failed.' }

$Aar = Join-Path $Project 'app/libs/sherpa-onnx-1.13.6.aar'
$Headers = Join-Path $Project 'app/src/main/cpp/onnxruntime'
$Ndk = Join-Path $Sdk 'ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin'
$RelativeLib = 'jni/arm64-v8a/libonnxruntime.so'
& tar.exe -xf $Aar -C $Work $RelativeLib
if ($LASTEXITCODE -ne 0) { throw 'Could not extract app runtime.' }
$Library = Join-Path $Work $RelativeLib
$Probe = Join-Path $Work 'libselia_vox_lid.so'
& (Join-Path $Ndk 'aarch64-linux-android28-clang.cmd') -shared -fPIC -std=c11 -O2 -Wall -Wextra -Werror `
    '-Wl,-z,max-page-size=16384' -I $Headers (Join-Path $Project 'app/src/main/cpp/text_formatter.c') $Library -o $Probe
if ($LASTEXITCODE -ne 0) { throw 'Native build failed.' }
$Classes = Join-Path $Work 'classes'
& javac -encoding UTF-8 --release 8 -Xlint:all -Werror -d $Classes (Join-Path $PSScriptRoot 'FormatterProbe.java') `
    (Join-Path $Project 'app/src/main/java/cz/localvoice/app/DictationFormatter.java')
if ($LASTEXITCODE -ne 0) { throw 'Java build failed.' }
$Jar = Join-Path $Work 'classes.jar'
& jar cf $Jar -C $Classes cz
if ($LASTEXITCODE -ne 0) { throw 'Java archive failed.' }
$Dex = Join-Path $Work 'format.jar'
& (Join-Path $Sdk 'build-tools/36.0.0/d8.bat') --min-api 28 --output $Dex --lib (Join-Path $Sdk 'platforms/android-36/android.jar') $Jar
if ($LASTEXITCODE -ne 0) { throw 'Dex build failed.' }

function Invoke-Device {
    $result = & adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB failed: $($args[0]) ($LASTEXITCODE) $($result -join ' ')" }
    $result
}

$Temporary = (Invoke-Device shell mktemp -d '/data/local/tmp/selia-format-XXXXXXXX').Trim()
if ($Temporary -cnotmatch '^/data/local/tmp/selia-format-[A-Za-z0-9]{8}$') { throw 'Unexpected scratch path.' }
$Files = @($Library, $Probe, $Dex, (Join-Path $Work 'cases.txt'),
             (Join-Path $Work 'tokenizer.pack'), (Join-Path $Work 'model_quantized.onnx'))
$Failure = $null
try {
    foreach ($file in $Files) {
        $name = [IO.Path]::GetFileName($file)
        Invoke-Device push $file "$Temporary/$name"
        $remote = ((Invoke-Device shell sha256sum "$Temporary/$name") -split ' ')[0]
        if ($remote -ne (Get-FileHash -LiteralPath $file).Hash) { throw "Phone hash mismatch: $name" }
    }
    foreach ($attempt in @(1, 2)) {
        $output = & adb -s $Serial shell "CLASSPATH=$Temporary/format.jar LD_LIBRARY_PATH=$Temporary app_process64 /system/bin cz.localvoice.app.FormatterProbe $Temporary 2" 2>&1
        $code = $LASTEXITCODE
        $output | Set-Content -LiteralPath (Join-Path $Work "device-$attempt.log")
        $output | Select-Object -Last 14
        if ($code -ne 0) { throw "Device probe failed: $code" }
    }
} catch {
    $Failure = $_
} finally {
    try {
        foreach ($file in $Files) {
            $name = [IO.Path]::GetFileName($file)
            Invoke-Device shell rm -f "$Temporary/$name"
        }
        foreach ($subdir in @('oat/arm64', 'oat')) {
            & adb -s $Serial shell test -d "$Temporary/$subdir"
            if ($LASTEXITCODE -eq 0) { Invoke-Device shell rmdir "$Temporary/$subdir" }
        }
        Invoke-Device shell rmdir $Temporary
    } catch {
        if ($null -eq $Failure) { $Failure = $_ }
        else { Write-Warning "Device cleanup also failed: $($_.Exception.Message)" }
    }
}
if ($null -ne $Failure) { throw $Failure }
'Removed task-owned files from phone.'
