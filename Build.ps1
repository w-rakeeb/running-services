param(
    [string]$Sdk = 'D:\Codex\Shared Build Tools\android-sdk',
    [string]$Jdk = 'D:\Codex\Shared Build Tools\jdk-21.0.13.1+2',
    [string]$BuildTools = '36.0.0'
)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$env:JAVA_HOME = $Jdk
$env:Path = "$Jdk\bin;$env:Path"
$tools = Join-Path $Sdk "build-tools\$BuildTools"
$android = Join-Path $Sdk 'platforms\android-36\android.jar'
$version = '13.1.5'
$work = New-Item -ItemType Directory -Force work
$build = New-Item -ItemType Directory -Force "$work\build"
$release = New-Item -ItemType Directory -Force release
$env:TEMP = $work.FullName
$env:TMP = $work.FullName

function Invoke-Checked($program, [string[]]$arguments) {
    & $program @arguments
    if ($LASTEXITCODE -ne 0) { throw "$program failed with exit code $LASTEXITCODE" }
}

$libs = foreach ($module in 'api','provider','aidl','shared') {
    $dep = New-Item -ItemType Directory -Force "$work\$module"
    $artifact = "$work\$module.aar"
    if (!(Test-Path $artifact)) {
        $url = "https://repo.maven.apache.org/maven2/dev/rikka/shizuku/$module/$version/$module-$version.aar"
        Invoke-Checked curl.exe @('--fail','--silent','--show-error','--location',$url,'--output',"$artifact.download")
        Move-Item -LiteralPath "$artifact.download" -Destination $artifact
    }
    Push-Location $dep.FullName
    try { Invoke-Checked 'jar.exe' @('xf',$artifact,'classes.jar') }
    finally { Pop-Location }
    "$dep\classes.jar"
}
$generated = New-Item -ItemType Directory -Force "$build\generated"
$classes = New-Item -ItemType Directory -Force "$build\classes"
Invoke-Checked "$tools\aapt2.exe" @('compile','--dir','source\res','-o',"$build\resources.zip")
Invoke-Checked "$tools\aapt2.exe" @('link','-I',$android,'--manifest','source\AndroidManifest.xml','--java',
    $generated.FullName,'-o',"$build\unsigned.apk","$build\resources.zip")
Invoke-Checked "$tools\aidl.exe" @('-Isource\aidl','-o', $generated.FullName, 'source\aidl\com\wrakeeb\runningservices\IDeviceShell.aidl')
$sources = @(Get-ChildItem -File -Filter '*.java' -Recurse -Path 'source\java',$generated.FullName | Select-Object -ExpandProperty FullName)
Invoke-Checked 'javac.exe' (@('-encoding','UTF-8','--release','11','-classpath',(@($android)+$libs -join ';'),'-d',$classes.FullName)+$sources)
$tests = New-Item -ItemType Directory -Force "$build\tests"
Invoke-Checked 'javac.exe' @('-encoding','UTF-8','--release','11','-classpath',"$android;$classes",'-d',$tests.FullName,'source\test\SnapshotTest.java')
Invoke-Checked 'java.exe' @('-ea','-classpath',"$tests;$classes;$android",'com.wrakeeb.runningservices.SnapshotTest')
$classFiles = @(Get-ChildItem -File -Filter '*.class' -Recurse $classes.FullName | Select-Object -ExpandProperty FullName)
Invoke-Checked "$tools\d8.bat" (@('--min-api','30','--lib',$android,'--output',$build.FullName)+$libs+$classFiles)
Push-Location $build.FullName
try { Invoke-Checked 'jar.exe' @('uf','unsigned.apk','classes.dex') }
finally { Pop-Location }
Invoke-Checked "$tools\zipalign.exe" @('-f','4',"$build\unsigned.apk","$build\aligned.apk")
$key = "$work\local-install.p12"
if (!(Test-Path -LiteralPath $key)) {
    Invoke-Checked 'keytool.exe' @('-genkeypair','-keystore',$key,'-storepass','android','-alias','local-install',
        '-keyalg','RSA','-keysize','2048','-validity','10000','-dname','CN=Running Services Local Install')
}
$apk = "$release\Running Services View and Closer.apk"
Invoke-Checked "$tools\apksigner.bat" @('sign','--ks',$key,'--ks-pass','pass:android','--out',$apk,"$build\aligned.apk")
Invoke-Checked "$tools\apksigner.bat" @('verify','--verbose',$apk)
Get-Item -LiteralPath $apk | Select-Object FullName,Length
