# Mostra, para cada agencia, as transacoes 2PC que ela conhece e em que estado estao
# (equivale ao transacoes.js do roteiro; o projeto e Java, entao o script e PowerShell).
#
# Uso (PowerShell, a partir da pasta do projeto):
#   .\agencia\transacoes.ps1                # as ultimas 8 transacoes de cada agencia
#   .\agencia\transacoes.ps1 -Pendentes     # so o que ainda nao terminou (em duvida, bloqueado...)
#   .\agencia\transacoes.ps1 -Ultimas 20
#
# O token interno vem de $env:TOKEN_INTERNO ou, se nao existir, do arquivo .env
# (nunca e impresso).
param(
    [int]$Ultimas = 8,
    [switch]$Pendentes,
    [int]$PortaBase = 4000
)

$token = $env:TOKEN_INTERNO
if (-not $token) {
    $arquivoEnv = Join-Path $PSScriptRoot "..\.env"
    if (Test-Path $arquivoEnv) {
        $linha = Get-Content $arquivoEnv | Where-Object { $_ -like 'TOKEN_INTERNO=*' } | Select-Object -Last 1
        if ($linha) { $token = $linha.Split('=', 2)[1] }
    }
}
if (-not $token) { Write-Host "Defina TOKEN_INTERNO (variavel de ambiente ou arquivo .env)."; exit 1 }

# Estados finais: nada mais a fazer. O resto (PREPARANDO, DECIDIDA, PREPARADO) ainda esta em andamento.
$finaisCoord = @('CONCLUIDA')
$finaisPart = @('COMMITADO', 'ABORTADO')

foreach ($id in 0..2) {
    $url = "http://localhost:$($PortaBase + $id)"
    Write-Host ""
    Write-Host "=== Agencia $id ($url) ==="
    try {
        $r = Invoke-RestMethod -Uri "$url/2pc/transacoes" -Headers @{ "x-token-interno" = $token } -TimeoutSec 2
    } catch {
        $codigo = $null
        if ($_.Exception.Response) { $codigo = [int]$_.Exception.Response.StatusCode }
        if ($codigo) { Write-Host "  resposta $codigo (token interno correto?)" } else { Write-Host "  fora do ar" }
        continue
    }

    $coord = @($r.coordenacoes | Sort-Object { [double]$_.criadaEm })
    $part = @($r.participacoes | Sort-Object { [double]$_.preparadoEm })
    $totalCoord = $coord.Count
    $totalPart = $part.Count
    if ($Pendentes) {
        $coord = @($coord | Where-Object { $finaisCoord -notcontains $_.estado })
        $part = @($part | Where-Object { $finaisPart -notcontains $_.estado })
    }
    $coord = @($coord | Select-Object -Last $Ultimas)
    $part = @($part | Select-Object -Last $Ultimas)

    foreach ($c in $coord) {
        $pendentesConf = @($c.participantes | Where-Object { -not $_.confirmou } | ForEach-Object { $_.agencia }) -join ','
        $extra = if ($pendentesConf) { "  aguardando confirmacao de: $pendentesConf" } else { "" }
        Write-Host ("  [coordenador]  {0}  estado={1}  decisao={2}{3}" -f $c.txId.Substring(0, [Math]::Min(8, $c.txId.Length)), $c.estado, $c.decisao, $extra)
    }
    foreach ($p in $part) {
        Write-Host ("  [participante] {0}  {1} conta {2} valor {3}  estado={4}" -f $p.txId.Substring(0, [Math]::Min(8, $p.txId.Length)), $p.operacao.tipo, $p.operacao.idConta, $p.operacao.valor, $p.estado)
    }
    if ($coord.Count + $part.Count -eq 0) { Write-Host "  (nenhuma transacao$(if ($Pendentes) { ' pendente' }))" }
    Write-Host ("  total conhecido: {0} como coordenador, {1} como participante | vetor atual: [{2}]" -f $totalCoord, $totalPart, ($r.vetor -join ', '))
}
