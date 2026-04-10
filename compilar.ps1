$ErrorActionPreference = "Stop"
$projectPath = "C:\Users\Kelow\Desktop\PlTTT"
Set-Location $projectPath

# 1. Organizar estrutura de pastas (Maven exige src/main/java)
Write-Host "Organizando arquivos..." -ForegroundColor Cyan
$srcJava = "src\main\java\com\exemplo\correio"
$srcRes = "src\main\resources"

New-Item -ItemType Directory -Force -Path $srcJava | Out-Null
New-Item -ItemType Directory -Force -Path $srcRes | Out-Null

# Move arquivos se estiverem na raiz
Get-ChildItem -Filter "*.java" | Move-Item -Destination $srcJava -Force
if (Test-Path "plugin.yml") { Move-Item "plugin.yml" -Destination $srcRes -Force }

# 2. Verificar e Baixar Maven
if (Get-Command "mvn" -ErrorAction SilentlyContinue) {
    Write-Host "Maven encontrado. Compilando..." -ForegroundColor Green
    mvn clean package
} else {
    Write-Host "Maven não instalado. Baixando versão portátil..." -ForegroundColor Yellow
    $mvnZip = "maven.zip"
    $mvnDir = "apache-maven-3.9.6"
    
    if (-not (Test-Path "$mvnDir\bin\mvn.cmd")) {
        Invoke-WebRequest "https://archive.apache.org/dist/maven/maven-3/3.9.6/binaries/apache-maven-3.9.6-bin.zip" -OutFile $mvnZip
        Expand-Archive $mvnZip -DestinationPath . -Force
        Remove-Item $mvnZip
    }
    & ".\$mvnDir\bin\mvn.cmd" clean package
}