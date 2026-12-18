$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

function Invoke-BuildStep {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE" }
}

if (-not [Runtime.InteropServices.RuntimeInformation]::IsOSPlatform([Runtime.InteropServices.OSPlatform]::Windows) -or
    [Runtime.InteropServices.RuntimeInformation]::ProcessArchitecture -ne 'X64') {
    throw 'Build on Windows with an x64 PowerShell.'
}

$previousInstallDir = $env:UV_PYTHON_INSTALL_DIR
$env:UV_PYTHON_INSTALL_DIR = Join-Path (Get-Location) '.windows-python'
try {
    Invoke-BuildStep uv @('python', 'install', '3.12', '--no-bin')
    $python = (& uv python find --managed-python --no-project --no-config 3.12).Trim()
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $python)) { throw 'Managed Python not found.' }

    # Native Python wheels use the Visual C++ runtime from the application directory.
    $vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio/Installer/vswhere.exe'
    $visualStudio = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    if (-not $visualStudio) { throw 'Visual Studio C++ Build Tools not found.' }
    $crt = Get-ChildItem (Join-Path $visualStudio 'VC/Redist/MSVC') -Recurse -File -Filter msvcp140.dll |
        Where-Object { $_.DirectoryName -match '\\x64\\Microsoft\.VC[0-9]+\.CRT$' } |
        Sort-Object { $_.VersionInfo.FileVersionRaw } -Descending |
        Select-Object -First 1
    if (-not $crt) { throw 'Install the x64 Visual C++ Redistributable component in Visual Studio Build Tools.' }
    Copy-Item (Join-Path $crt.DirectoryName '*.dll') -Destination (Split-Path $python)

    # Install into the project-local Python copy that will be shipped in the installer.
    Invoke-BuildStep uv @('pip', 'install', '--break-system-packages', '--python', $python, '-r', 'requirements.txt')
    Invoke-BuildStep $python @('scripts/models.py')
    Invoke-BuildStep $python @('-X', 'utf8', '-m', 'pytest', '-q', 'tests')
    Invoke-BuildStep npm.cmd @('ci')
    Invoke-BuildStep rustup @('target', 'add', 'x86_64-pc-windows-msvc')

    $runtime = "../.windows-python/$(Split-Path (Split-Path $python) -Leaf)"
    $config = @{
        bundle = @{
            resources = @{
                $runtime = 'python/'
            }
        }
    } | ConvertTo-Json -Depth 6
    $configFile = Join-Path (Get-Location) '.windows-bundle.json'
    [IO.File]::WriteAllText($configFile, $config)
    Invoke-BuildStep npm.cmd @('run', 'desktop:bundle', '--', '--bundles', 'nsis', '--target', 'x86_64-pc-windows-msvc', '--config', $configFile)
} finally {
    $env:UV_PYTHON_INSTALL_DIR = $previousInstallDir
}
