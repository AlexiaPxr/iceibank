# Regressao rapida da API (Sprint 4): JWT, contas, Bully e transferencias 2PC
# (local, entre agencias, abortada). Cria 4 contas de teste (ids 90 a 93, senha 123).
#   powershell -ExecutionPolicy Bypass -File .\agencia\regressao.ps1
$ErrorActionPreference = "Stop"
$global:falhas = 0
$portaBase = 4000

function Url($id, $caminho) { "http://localhost:" + ($portaBase + ($id % 3)) + $caminho }

function Chamar($metodo, $url, $corpo, $token) {
  $p = @{ Uri = $url; Method = $metodo; UseBasicParsing = $true; ContentType = "application/json; charset=utf-8" }
  if ($token) { $p.Headers = @{ Authorization = "Bearer $token" } }
  if ($corpo) { $p.Body = [Text.Encoding]::UTF8.GetBytes(($corpo | ConvertTo-Json -Compress)) }
  try {
    $r = Invoke-WebRequest @p
    $status = [int]$r.StatusCode
    $texto = $r.Content
  } catch {
    $resp = $_.Exception.Response
    if (-not $resp) { throw }
    $status = [int]$resp.StatusCode
    $texto = (New-Object IO.StreamReader($resp.GetResponseStream(), [Text.Encoding]::UTF8)).ReadToEnd()
  }
  $json = $null
  if ($texto) { try { $json = $texto | ConvertFrom-Json } catch { } }
  [pscustomobject]@{ Status = $status; Corpo = $json }
}

function Verificar($nome, $condicao, $detalhe) {
  if ($condicao) { Write-Host ("  PASS  " + $nome) -ForegroundColor Green }
  else { Write-Host ("  FAIL  " + $nome + "  -> " + $detalhe) -ForegroundColor Red; $global:falhas++ }
}

Get-Date
$contas = 90, 91, 92, 93

Write-Host "== Bully e contas =="
$lider = Chamar GET (Url 0 "/bully/lider") $null $null
Verificar "GET /bully/lider publico (200)" ($lider.Status -eq 200) ("HTTP " + $lider.Status)
Write-Host ("  lider: " + ($lider.Corpo | ConvertTo-Json -Compress))

$tokens = @{}
foreach ($id in $contas) {
  Chamar POST (Url $id "/contas") @{ id = $id; nomeAluno = "Teste regressao $id"; senha = "123"; saldoInicial = 100 } $null | Out-Null
  $login = Chamar POST (Url $id "/auth/login") @{ id = $id; senha = "123" } $null
  Verificar ("login da conta $id (JWT)") ($login.Status -eq 200 -and $login.Corpo.token) ("HTTP " + $login.Status)
  $tokens[$id] = $login.Corpo.token
}

Write-Host "== JWT e operacoes basicas (conta 90) =="
$semToken = Chamar GET (Url 90 "/contas/90") $null $null
Verificar "consulta sem token e recusada (401)" ($semToken.Status -eq 401) ("HTTP " + $semToken.Status)
$dep = Chamar POST (Url 90 "/contas/90/depositar") @{ valor = 10 } $tokens[90]
Verificar "depositar (200)" ($dep.Status -eq 200) ("HTTP " + $dep.Status)
$saq = Chamar POST (Url 90 "/contas/90/sacar") @{ valor = 5 } $tokens[90]
Verificar "sacar (200)" ($saq.Status -eq 200) ("HTTP " + $saq.Status)
$saqMuito = Chamar POST (Url 90 "/contas/90/sacar") @{ valor = 99999 } $tokens[90]
Verificar "sacar mais que o saldo e recusado (400)" ($saqMuito.Status -eq 400) ("HTTP " + $saqMuito.Status)
$hist = Chamar GET (Url 90 "/contas/90/historico") $null $tokens[90]
Verificar "historico (200)" ($hist.Status -eq 200) ("HTTP " + $hist.Status)

function Soma() {
  $t = 0
  foreach ($id in $contas) { $t += (Chamar GET (Url $id "/contas/$id") $null $tokens[$id]).Corpo.saldo }
  $t
}

Write-Host "== Transferencias pelo 2PC =="
# garante saldo para as transferencias, mesmo que a conta ja existisse com pouco dinheiro
Chamar POST (Url 90 "/contas/90/depositar") @{ valor = 100 } $tokens[90] | Out-Null
$antes = Soma
Write-Host ("  soma dos saldos antes: " + $antes)
$t1 = Chamar POST (Url 90 "/transferencias") @{ idOrigem = 90; idDestino = 93; valor = 10 } $tokens[90]
Verificar "local, mesma agencia 90 -> 93 (200 COMMIT)" ($t1.Status -eq 200 -and $t1.Corpo.resultado -eq "COMMIT") ("HTTP " + $t1.Status + " " + $t1.Corpo.erro)
$t2 = Chamar POST (Url 90 "/transferencias") @{ idOrigem = 90; idDestino = 91; valor = 10 } $tokens[90]
Verificar "entre agencias 90 -> 91 (200 COMMIT)" ($t2.Status -eq 200 -and $t2.Corpo.resultado -eq "COMMIT") ("HTTP " + $t2.Status + " " + $t2.Corpo.erro)
$t3 = Chamar POST (Url 90 "/transferencias") @{ idOrigem = 90; idDestino = 92; valor = 10 } $tokens[90]
Verificar "entre agencias 90 -> 92 (200 COMMIT)" ($t3.Status -eq 200 -and $t3.Corpo.resultado -eq "COMMIT") ("HTTP " + $t3.Status + " " + $t3.Corpo.erro)
$t4 = Chamar POST (Url 90 "/transferencias") @{ idOrigem = 90; idDestino = 91; valor = 99999 } $tokens[90]
Verificar "abortada por saldo (422 ABORT com campo erro)" ($t4.Status -eq 422 -and $t4.Corpo.resultado -eq "ABORT" -and $t4.Corpo.erro) ("HTTP " + $t4.Status)
if ($t4.Corpo.erro) { Write-Host ("  mensagem para o app: " + $t4.Corpo.erro) }
$t5 = Chamar POST (Url 90 "/transferencias") @{ idOrigem = 90; idDestino = 90; valor = 1 } $tokens[90]
Verificar "origem igual ao destino e recusada (400)" ($t5.Status -eq 400) ("HTTP " + $t5.Status)
Start-Sleep 3
$depois = Soma
Write-Host ("  soma dos saldos depois: " + $depois)
Verificar "soma dos saldos preservada pelas transferencias" ($antes -eq $depois) ("antes=$antes depois=$depois")

Write-Host ""
if ($global:falhas -eq 0) { Write-Host "REGRESSAO OK: nenhuma falha." -ForegroundColor Green }
else { Write-Host ("REGRESSAO COM " + $global:falhas + " FALHA(S).") -ForegroundColor Red }
