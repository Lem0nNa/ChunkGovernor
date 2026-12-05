param([Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9-]+/[A-Za-z0-9_.-]+$')][string]$Repository)
$ErrorActionPreference = 'Stop'
function Invoke-Checked {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}
$null = Get-Command git, gh
$tag = 'v1.0.0-1.21.11'
$jar = Join-Path $PSScriptRoot 'chunkgovernor-1.0.0-1.21.11.jar'
$zip = Join-Path $PSScriptRoot 'ChunkGovernor-1.0.0-1.21.11-release.zip'
$actual = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
if ($actual -ne '37526BF5D5F027556E84289626D7DB5695C7E477216A2D2AA2536067D05FC3E8') { throw 'Unexpected JAR checksum' }
Invoke-Checked gh @('auth','status','--hostname','github.com')
$details = Invoke-Checked gh @('repo','view',$Repository,'--json','nameWithOwner,visibility,isEmpty,url')
$target = ($details -join '') | ConvertFrom-Json
if ($target.nameWithOwner -ine $Repository -or $target.visibility -ne 'PUBLIC' -or !$target.isEmpty) {
    throw 'Select an existing empty public repository. Existing history and renamed repositories are protected.'
}
$stage = Join-Path $PSScriptRoot ('publish-' + [Guid]::NewGuid().ToString('N'))
Expand-Archive -LiteralPath $zip -DestinationPath $stage
$source = Join-Path $stage 'source'
Push-Location -LiteralPath $source
try {
    Invoke-Checked git @('init','-b','main')
    Invoke-Checked git @('add','--all')
    Invoke-Checked git @('commit','-m','Initial public release for Minecraft 1.21.11')
    Invoke-Checked git @('remote','add','origin',$target.url)
    Invoke-Checked gh @('auth','setup-git','--hostname','github.com')
    Invoke-Checked git @('push','--set-upstream','origin','main')
    Invoke-Checked git @('tag',$tag)
    Invoke-Checked git @('push','origin',"refs/tags/$tag")
    $notes = Join-Path $stage 'release-notes.md'
    @'
ChunkGovernor for Minecraft 1.21.11 on Fabric.

This release includes chunk-group tick control, cost accounting, and the chat map. The release JAR passed 178 unit tests and a server smoke test with Lithium, C2ME, and Carpet installed together. See the repository README for setup and compatibility details.
'@ | Set-Content -LiteralPath $notes -Encoding UTF8
    Invoke-Checked gh @('release','create',$tag,$jar,$zip,'--repo',$target.nameWithOwner,'--verify-tag','--title','ChunkGovernor 1.0.0 for Minecraft 1.21.11','--notes-file',$notes)
} finally {
    Pop-Location
}
