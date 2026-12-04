# Calcula P50/P95/P99 de "access facts ms=" y cuenta reintentos en un log de `adb logcat -s ChaskiAccess:D`.
# Uso: powershell -ExecutionPolicy Bypass -File tools/latency/chaski-access-latency.ps1 -Path tools/latency/chaski-access.log
# Privacidad: solo imprime agregados (conteos y percentiles); nunca líneas crudas del log. Los .log no se versionan (.gitignore).
param([Parameter(Mandatory = $true)][string]$Path)
$lines = Get-Content -LiteralPath $Path -Encoding UTF8
$ms = @(); $problems = 0
foreach ($l in $lines) {
    if ($l -match 'access facts ms=(\d+)') {
        $ms += [int]$Matches[1]
        if ($l -notmatch 'problem=null') { $problems++ }
    }
}
$retries   = @($lines | Where-Object { $_ -match 'access renewal retry' }).Count
$cancelled = @($lines | Where-Object { $_ -match 'access facts cancelled' }).Count
if ($ms.Count -eq 0) { Write-Output "Sin muestras 'access facts ms=' (¿APK debug? ¿filtro ChaskiAccess:D?)"; exit 1 }
$sorted = $ms | Sort-Object
function Get-Percentile([int[]]$s, [double]$p) { $s[[math]::Max(0, [math]::Ceiling($p * $s.Count) - 1)] }  # nearest-rank
Write-Output ("muestras={0} min={1} P50={2} P95={3} P99={4} max={5} ms" -f $sorted.Count, $sorted[0],
    (Get-Percentile $sorted 0.50), (Get-Percentile $sorted 0.95), (Get-Percentile $sorted 0.99), $sorted[-1])
Write-Output ("reintentos={0} canceladas={1} con_problema={2}" -f $retries, $cancelled, $problems)
if ($sorted.Count -lt 100) { Write-Output "Aviso: con menos de 100 muestras P99 equivale casi al máximo; no es representativo." }
