param(
    [Parameter(Position = 0, Mandatory = $true)]
    [ValidateSet("start", "version", "release")]
    [string]$Action,

    [Parameter()]
    [string]$Serial
)

$ErrorActionPreference = "Stop"
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$apk = Join-Path $projectRoot "app\build\outputs\apk\debug\app-debug.apk"

function Find-Adb {
    $sdkAdb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    if (Test-Path -LiteralPath $sdkAdb) { return $sdkAdb }
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "ADB não encontrado. Instale o Android SDK Platform-Tools ou configure o PATH."
}

function Find-Gradle {
    $cached = Join-Path $env:USERPROFILE ".gradle\wrapper\dists\gradle-8.9-bin"
    $gradle = Get-ChildItem -LiteralPath $cached -Filter "gradle.bat" -Recurse -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
    if ($gradle) { return $gradle }
    $cmd = Get-Command gradle -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "Gradle 8.9 não encontrado no cache local e gradle não está no PATH."
}

function Set-Jdk21 {
    # O ambiente local tem JDKs mais novos; use JDK 21, compatível com a versão Kotlin/Gradle deste projeto.
    $jdk21 = Get-ChildItem -LiteralPath "C:\Program Files\Eclipse Adoptium" -Directory -Filter "jdk-21*" -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
    if ($jdk21) { $env:JAVA_HOME = $jdk21 }
}

function Get-ProjectVersion {
    $gradleFile = Join-Path $projectRoot "app\build.gradle.kts"
    $contents = Get-Content -LiteralPath $gradleFile -Raw
    $code = [regex]::Match($contents, 'versionCode\s*=\s*(\d+)')
    $name = [regex]::Match($contents, 'versionName\s*=\s*"([^"]+)"')
    if (-not $code.Success -or -not $name.Success) { throw "Não consegui ler versionCode/versionName em $gradleFile" }
    return [pscustomobject]@{ Code = [int]$code.Groups[1].Value; Name = $name.Groups[1].Value }
}

function Select-AndroidDevice([string]$adbPath, [string]$requestedSerial) {
    $lines = & $adbPath devices
    if ($LASTEXITCODE -ne 0) { throw "Não foi possível consultar os dispositivos ADB." }
    $available = @(
        foreach ($line in $lines) {
            if ($line -match '^([^\s]+)\s+device$' -and $Matches[1] -ne "List") { $Matches[1] }
        }
    )
    if ($requestedSerial) {
        if ($available -notcontains $requestedSerial) { throw "O dispositivo '$requestedSerial' não está conectado ou autorizado no ADB." }
        return $requestedSerial
    }
    if ($available.Count -eq 0) { throw "Nenhum dispositivo Android autorizado. Conecte o celular/emulador e aceite a depuração USB." }
    if ($available.Count -eq 1) { return $available[0] }

    Write-Host "Dispositivos Android conectados:"
    for ($i = 0; $i -lt $available.Count; $i++) { Write-Host "[$($i + 1)] $($available[$i])" }
    $choice = Read-Host "Escolha o número do dispositivo"
    $index = 0
    if (-not [int]::TryParse($choice, [ref]$index) -or $index -lt 1 -or $index -gt $available.Count) {
        throw "Escolha inválida."
    }
    return $available[$index - 1]
}

if ($Action -eq "version") {
    $projectVersion = Get-ProjectVersion
    Write-Host "Versão do projeto: v$($projectVersion.Name) (code $($projectVersion.Code))"
    $adb = Find-Adb
    $device = Select-AndroidDevice $adb $Serial
    $packageInfo = @(& $adb -s $device shell dumpsys package com.matheus.bot)
    if ($LASTEXITCODE -ne 0) { throw "Não consegui ler a versão instalada em $device." }
    $nameLine = $packageInfo | Select-String -Pattern 'versionName=' | Select-Object -First 1
    $codeLine = $packageInfo | Select-String -Pattern 'versionCode=' | Select-Object -First 1
    $installedName = if ($nameLine) { [regex]::Match($nameLine.ToString(), 'versionName=([^\s]+)').Groups[1].Value } else { "não instalado" }
    $installedCode = if ($codeLine) { [regex]::Match($codeLine.ToString(), 'versionCode=(\d+)').Groups[1].Value } else { "?" }
    Write-Host "Versão no Android ($device): v$installedName (code $installedCode)"
    if ($installedName -eq $projectVersion.Name -and $installedCode -eq [string]$projectVersion.Code) {
        Write-Host "Projeto e Android estão na mesma versão." -ForegroundColor Green
    } else {
        Write-Host "O APK instalado não corresponde à versão atual do projeto." -ForegroundColor Yellow
    }
    return
}

$gradle = Find-Gradle

if ($Action -eq "release") {
    $gradleFile = Join-Path $projectRoot "app\build.gradle.kts"
    $original = Get-Content -LiteralPath $gradleFile -Raw
    $current = Get-ProjectVersion
    $newName = ([decimal]::Parse($current.Name, [Globalization.CultureInfo]::InvariantCulture) + [decimal]0.001).ToString("0.000", [Globalization.CultureInfo]::InvariantCulture)
    $newCode = $current.Code + 1
    $codeRegex = [regex]::new('versionCode\s*=\s*\d+')
    $nameRegex = [regex]::new('versionName\s*=\s*"[^"]+"')
    $updated = $codeRegex.Replace($original, "versionCode = $newCode", 1)
    $updated = $nameRegex.Replace($updated, "versionName = `"$newName`"", 1)
    [System.IO.File]::WriteAllText($gradleFile, $updated, [System.Text.UTF8Encoding]::new($false))
    Set-Jdk21
    Write-Host "Finalizando versão v$newName (code $newCode)..."
    Push-Location $projectRoot
    try { & $gradle assembleDebug; $buildExit = $LASTEXITCODE } finally { Pop-Location }
    if ($buildExit -ne 0) {
        [System.IO.File]::WriteAllText($gradleFile, $original, [System.Text.UTF8Encoding]::new($false))
        throw "Build falhou; restaurei a versão anterior $($current.Name)."
    }
    $apk = Join-Path $projectRoot "app\build\outputs\apk\debug\app-debug.apk"
    $releaseApk = Join-Path (Join-Path $env:USERPROFILE "Downloads") "BotSobrevivente-v$newName-debug.apk"
    Copy-Item -LiteralPath $apk -Destination $releaseApk -Force
    Write-Host "Versão v$newName gerada e salva em $releaseApk" -ForegroundColor Green
    return
}

$adb = Find-Adb
$device = Select-AndroidDevice $adb $Serial
Set-Jdk21

Write-Host "Compilando o app..."
Push-Location $projectRoot
try { & $gradle assembleDebug } finally { Pop-Location }
if ($LASTEXITCODE -ne 0) { throw "A compilação falhou; o app não foi instalado." }
if (-not (Test-Path -LiteralPath $apk)) { throw "APK de depuração não foi gerado: $apk" }

Write-Host "Instalando no dispositivo $device..."
& $adb -s $device install -r $apk
if ($LASTEXITCODE -ne 0) { throw "A instalação falhou no dispositivo $device." }
Write-Host "Instalacao concluida com sucesso! ($device)" -ForegroundColor Green

Write-Host "Abrindo o Bot Sobrevivente..."
& $adb -s $device shell monkey -p com.matheus.bot 1 | Out-Null
if ($LASTEXITCODE -ne 0) { throw "O app foi instalado, mas não consegui abri-lo." }
Write-Host "Pronto. Toque em Iniciar captura no app e confirme a captura de tela do Android."
