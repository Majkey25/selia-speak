#Requires -Version 7.0
param(
    [Parameter(Mandatory)][string]$Bundle,
    [Parameter(Mandatory)][string]$Destination
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if (-not $IsWindows) { throw 'Upload-key storage uses Windows DPAPI.' }
$bundlePath = (Resolve-Path -LiteralPath $Bundle).Path
$destinationPath = [IO.Path]::GetFullPath($Destination)
if (Test-Path -LiteralPath $destinationPath) { throw 'Choose a new destination; existing bundles are not overwritten.' }
if (Test-Path Env:SELIA_SPEAK_UPLOAD_PASSWORD) { throw 'The signing password environment variable is already set.' }
Get-Command keytool, jarsigner -CommandType Application -ErrorAction Stop | Out-Null

$signingDirectory = Join-Path $env:USERPROFILE '.android/selia-speak'
if ((Test-Path -LiteralPath $signingDirectory) -and
    ((Get-Item -LiteralPath $signingDirectory).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    throw 'The signing directory must not be a link.'
}
[IO.Directory]::CreateDirectory($signingDirectory) | Out-Null
$owner = [Security.Principal.WindowsIdentity]::GetCurrent().User
# Set-Acl can request SACL privileges; icacls changes only the DACL.
& icacls $signingDirectory /inheritance:r /grant:r "*$($owner.Value):(OI)(CI)F" | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not restrict upload-key storage permissions.' }
$acl = Get-Acl -LiteralPath $signingDirectory
$rules = @($acl.Access)
if (-not $acl.AreAccessRulesProtected -or $rules.Count -ne 1 -or
    $rules[0].IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value -ne $owner.Value -or
    $rules[0].AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow) {
    throw 'Upload-key storage must be accessible only to the current Windows user.'
}

$keyStore = Join-Path $signingDirectory 'upload.p12'
$passwordFile = Join-Path $signingDirectory 'password.dpapi'
if ((Test-Path -LiteralPath $keyStore) -and -not (Test-Path -LiteralPath $passwordFile)) {
    throw 'The existing upload key has no saved password. Restore its password; do not replace the key.'
}
if (-not (Test-Path -LiteralPath $passwordFile)) {
    $newPassword = ConvertTo-SecureString -AsPlainText -Force (
        [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    )
    try {
        ConvertFrom-SecureString $newPassword | Set-Content -LiteralPath $passwordFile -Encoding ascii
    } finally {
        $newPassword.Dispose()
    }
}
$password = ConvertTo-SecureString (Get-Content -LiteralPath $passwordFile -Raw).Trim()
try {
    $env:SELIA_SPEAK_UPLOAD_PASSWORD = [Net.NetworkCredential]::new('', $password).Password
    if (-not (Test-Path -LiteralPath $keyStore)) {
        & keytool -genkeypair -keystore $keyStore -storetype PKCS12 -alias selia-speak-upload `
            -storepass:env SELIA_SPEAK_UPLOAD_PASSWORD -keypass:env SELIA_SPEAK_UPLOAD_PASSWORD `
            -keyalg RSA -keysize 4096 -validity 10000 -dname 'CN=Selia Speak Upload'
        if ($LASTEXITCODE -ne 0) { throw 'Upload-key generation failed.' }
    }
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destinationPath)) | Out-Null
    & jarsigner -keystore $keyStore -storetype PKCS12 `
        -storepass:env SELIA_SPEAK_UPLOAD_PASSWORD -keypass:env SELIA_SPEAK_UPLOAD_PASSWORD `
        -digestalg SHA-256 -sigalg SHA256withRSA -signedjar $destinationPath $bundlePath selia-speak-upload
    if ($LASTEXITCODE -ne 0) { throw 'Bundle signing failed.' }
    & jarsigner -verify -strict -keystore $keyStore -storetype PKCS12 `
        -storepass:env SELIA_SPEAK_UPLOAD_PASSWORD $destinationPath selia-speak-upload
    if ($LASTEXITCODE -ne 0) { throw 'Signed bundle verification failed.' }
    Get-FileHash -LiteralPath $destinationPath -Algorithm SHA256
} finally {
    Remove-Item Env:SELIA_SPEAK_UPLOAD_PASSWORD -ErrorAction SilentlyContinue
    $password.Dispose()
}
