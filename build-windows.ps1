$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) { throw 'Maven não encontrado. Instale Maven e configure o PATH.' }
if (-not (Get-Command jpackage -ErrorAction SilentlyContinue)) { throw 'jpackage não encontrado. Configure o JDK 21 no PATH.' }

$javaHome = $env:JAVA_HOME
if (-not $javaHome -or -not (Test-Path (Join-Path $javaHome 'bin\jpackage.exe'))) {
    throw 'JAVA_HOME não aponta para um JDK 21 válido.'
}

mvn clean package
if ($LASTEXITCODE -ne 0) { throw 'A compilação Maven falhou.' }

$lib = Join-Path $root 'target\lib'
$fxBase = Join-Path $lib 'javafx-base-21.0.6-win.jar'
$fxGraphics = Join-Path $lib 'javafx-graphics-21.0.6-win.jar'
$fxControls = Join-Path $lib 'javafx-controls-21.0.6-win.jar'
foreach ($file in @($fxBase,$fxGraphics,$fxControls)) {
    if (-not (Test-Path $file)) { throw "Dependência JavaFX para Windows não encontrada: $file" }
}

$dest = Join-Path $root 'dist'
if (Test-Path $dest) { Remove-Item $dest -Recurse -Force }
New-Item -ItemType Directory -Force -Path $dest | Out-Null

$modulePath = '$APPDIR\lib\javafx-base-21.0.6-win.jar;$APPDIR\lib\javafx-graphics-21.0.6-win.jar;$APPDIR\lib\javafx-controls-21.0.6-win.jar'
& (Join-Path $javaHome 'bin\jpackage.exe') `
    --type app-image `
    --name UrnaEducativa `
    --input target `
    --main-jar urna-educativa-1.0.0.jar `
    --main-class br.edu.urna.UrnaEducativaApplication `
    --dest $dest `
    --java-options "--module-path=$modulePath" `
    --java-options "--add-modules=javafx.controls"

if ($LASTEXITCODE -ne 0) { throw 'O jpackage falhou.' }

$appImage = Join-Path $dest 'UrnaEducativa'
$exe = Join-Path $appImage 'UrnaEducativa.exe'
if (-not (Test-Path $exe)) { throw 'O executável principal não foi criado.' }

$javaExe = Join-Path $appImage 'runtime\bin\java.exe'
$javawExe = Join-Path $appImage 'runtime\bin\javaw.exe'
if (-not (Test-Path $javaExe) -and -not (Test-Path $javawExe)) {
    throw 'O runtime foi criado sem java.exe/javaw.exe. Não distribua esta imagem; verifique o JDK usado pelo jpackage.'
}

Write-Host ''
Write-Host 'Aplicativo criado e runtime verificado em dist\UrnaEducativa' -ForegroundColor Green
Write-Host 'Para testar: .\dist\UrnaEducativa\UrnaEducativa.exe'
Write-Host 'Não distribua a chave firebase-service-account.json dentro do app-image.'
