# Funcoes de apoio para os testes da Sprint 4 (contas 30 na agencia 0 e 31 na agencia 1, senha teste123).
# Uso, na raiz do projeto:   . .\agencia\ferramentas.ps1
[Console]::OutputEncoding = [Text.Encoding]::UTF8

function Token($id, $porta) {
  $corpo = @{ id = $id; senha = "teste123" } | ConvertTo-Json -Compress
  (Invoke-RestMethod -Method Post -Uri "http://localhost:$porta/auth/login" -ContentType "application/json" -Body $corpo).token
}

# Mostra o saldo das contas 30 e 31, a soma dos saldos e o total reservado.
function Estado {
  $soma = 0.0
  $reservado = 0.0
  foreach ($par in @(@(30, 4000), @(31, 4001))) {
    $h = @{ Authorization = "Bearer " + (Token $par[0] $par[1]) }
    $c = Invoke-RestMethod -Uri ("http://localhost:" + $par[1] + "/contas/" + $par[0]) -Headers $h
    "conta {0}: saldo={1:0.0} reservado={2:0.0} disponivel={3:0.0}" -f $par[0], $c.saldo, $c.reservado, $c.disponivel
    $soma += $c.saldo
    $reservado += $c.reservado
  }
  $inv = [Globalization.CultureInfo]::InvariantCulture
  "SOMA DOS SALDOS = {0}   |   RESERVADO TOTAL = {1}" -f $soma.ToString("0.0", $inv), $reservado.ToString("0.0", $inv)
}

# Transfere $v da conta 30 para a 31 pela agencia 0 (rota publica). Em erro, mostra so o HTTP.
function Transferir($v) {
  $h = @{ Authorization = "Bearer " + (Token 30 4000) }
  $corpo = @{ idOrigem = 30; idDestino = 31; valor = $v } | ConvertTo-Json -Compress
  try {
    $r = Invoke-WebRequest -Method Post -Uri "http://localhost:4000/transferencias" -Headers $h -ContentType "application/json" -Body $corpo -UseBasicParsing
    [Text.Encoding]::UTF8.GetString($r.RawContentStream.ToArray()) | ConvertFrom-Json
  } catch {
    "HTTP " + [int]$_.Exception.Response.StatusCode
  }
}
