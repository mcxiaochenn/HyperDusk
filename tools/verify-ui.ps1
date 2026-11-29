<#
.SYNOPSIS
  安装最新 HyperDusk APK 并抓取 UI 验收截图 + 日志。

.DESCRIPTION
  设备连上后一次性跑完：安装覆盖、冷启动、主页/设置/关于/二级页截图、抓 logcat。
  截图输出到 _scratch/ui-verify/，不写入仓库。

.EXAMPLE
  pwsh -File tools/verify-ui.ps1 -Apk _scratch/ci-release/app-release.apk
#>
param(
    [string]$Apk = "",
    [string]$OutDir = "_scratch/ui-verify"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

if (-not $Apk) {
    $candidates = Get-ChildItem -Path (Join-Path $root "_scratch") -Recurse -Filter "*.apk" -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending
    if (-not $candidates) { throw "找不到 APK，请用 -Apk 指定路径" }
    $Apk = $candidates[0].FullName
}
if (-not (Test-Path $Apk)) { throw "APK 不存在: $Apk" }

$devices = adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\sdevice$" }
if (-not $devices) { throw "没有已连接且授权的设备" }

$out = Join-Path $root $OutDir
New-Item -ItemType Directory -Force -Path $out | Out-Null

Write-Host "[1/6] 安装 $(Split-Path -Leaf $Apk)"
adb install -r "$Apk" | Select-Object -Last 1
if ($LASTEXITCODE -ne 0) { throw "安装失败" }

Write-Host "[2/6] 冷启动"
adb logcat -c
adb shell am force-stop com.mcxiaochen.hyperdusk
adb shell am start -W -n com.mcxiaochen.hyperdusk/.ui.HomePageActivity | Select-String "Status"
Start-Sleep -Seconds 4

function Save-Shot([string]$name) {
    $remote = "/sdcard/hyperdusk-$name.png"
    $local = Join-Path $out "$name.png"
    adb shell screencap -p $remote
    adb pull $remote $local | Out-Null
    adb shell rm -f $remote
    Write-Host "  截图: $local"
}

Write-Host "[3/6] 主页截图"
Save-Shot "home"

Write-Host "[4/6] 设置 / 关于截图"
adb shell input tap 610 2480; Start-Sleep -Seconds 2; Save-Shot "settings"
adb shell input tap 1010 2480; Start-Sleep -Seconds 2; Save-Shot "about"

Write-Host "[5/6] 二级页截图"
adb shell input tap 166 2480; Start-Sleep -Seconds 2
adb shell input tap 500 700; Start-Sleep -Seconds 2; Save-Shot "system-settings"
adb shell input keyevent KEYCODE_BACK; Start-Sleep -Seconds 1

Write-Host "[6/6] 抓日志"
$log = Join-Path $out "logcat.txt"
adb logcat -d -s AndroidRuntime HyperDusk | Out-File -Encoding utf8 $log
$fatal = Select-String -Path $log -Pattern "FATAL" -Quiet
if ($fatal) { Write-Warning "logcat 中存在 FATAL，请查看 $log" } else { Write-Host "无 FATAL" }
Write-Host "完成，产物目录: $out"
