[CmdletBinding()]
param([switch] $OfflineCheck)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$tools = Join-Path $repo 'tools'
$launcher = Join-Path $tools 'gradlew.bat'
$classpathFile = Join-Path $tools 'build\r2-role-preflight-classpath.txt'
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { (Get-Command java.exe).Source }

function Set-MaskedValue($start, [string] $name, [string] $prompt) {
    $value = Read-Host -Prompt $prompt -AsSecureString
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($value)
    try {
        # Java inherits the value only in this child process. It is never an argument or a file.
        $start.EnvironmentVariables[$name] = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
        $value.Dispose()
    }
}

function Wait-Preflight($process) {
    try {
        $process.WaitForExit()
        return $process.ExitCode
    } finally {
        $process.Dispose()
    }
}

& $launcher -p $tools --no-daemon --console=plain r2RolePreflightClasspath
if ($LASTEXITCODE -ne 0) { throw 'Could not build the preflight classpath.' }
$classpath = [IO.File]::ReadAllText($classpathFile).Trim()
$start = New-Object System.Diagnostics.ProcessStartInfo
$start.FileName = $java
$start.WorkingDirectory = $tools
$start.UseShellExecute = $false
$javaArguments = '-Djava.awt.headless=true -Dorg.slf4j.simpleLogger.defaultLogLevel=off -cp "' +
    $classpath + '" com.sakezuki.tools.images.R2RolePreflight'
# Check class loading and synthetic image integrity before reading any live R2 input.
$start.Arguments = $javaArguments + ' --self-test'
$offlineStatus = Wait-Preflight ([Diagnostics.Process]::Start($start))
if ($OfflineCheck -or $offlineStatus -ne 0) { exit $offlineStatus }

$start.Arguments = $javaArguments
$credentialNames = [System.Collections.Generic.List[string]]::new()
try {
    $expected = 'sakezuki-service-role-buckets'
    $endpoint = Read-Host 'R2 account S3 HTTPS endpoint from the Cloudflare dashboard'
    if ($endpoint -cnotmatch '\Ahttps://[a-f0-9]{32}\.r2\.cloudflarestorage\.com/?\z') {
        throw 'Expected an R2 account S3 endpoint.'
    }
    if ((Read-Host "To verify the three service buckets, enter $expected") -cne $expected) {
        throw 'Confirmation did not match.'
    }
    $start.EnvironmentVariables['R2_SMOKE_CONFIRM'] = $expected
    $roles = [ordered]@{
        'IMAGE_STAGING_R2_' = 'staging'
        'IMAGE_DELIVERY_R2_' = 'delivery'
        'IMAGE_PRIVATE_DELIVERY_R2_' = 'private-delivery'
    }
    foreach ($role in $roles.GetEnumerator()) {
        $start.EnvironmentVariables[$role.Key + 'ENDPOINT'] = $endpoint.TrimEnd('/')
        $start.EnvironmentVariables[$role.Key + 'REGION'] = 'auto'
        $start.EnvironmentVariables[$role.Key + 'BUCKET'] = 'sakezuki-images-' + $role.Value
    }
    foreach ($prefix in (@($roles.Keys) + 'R2_READONLY_')) {
        $label = if ($prefix -eq 'R2_READONLY_') { 'private-delivery RO' } else { $roles[$prefix] + ' RW' }
        foreach ($field in @('ACCESS_KEY_ID', 'SECRET_ACCESS_KEY')) {
            $name = $prefix + $field
            $credentialNames.Add($name)
            Set-MaskedValue $start $name "$label $field"
        }
    }
    $process = [Diagnostics.Process]::Start($start)
} finally {
    foreach ($name in $credentialNames) { $start.EnvironmentVariables.Remove($name) }
}
exit (Wait-Preflight $process)
