**Nota sobre uso de IA:** Utilizei inteligência artificial como assistente de estudo e revisão para aprofundar conceitos técnicos, organizar explicações e apoiar a depuração/correção de falhas ao longo do desenvolvimento deste projeto.

# RESPOSTAS — ICEIBank — Sprint 1

## Parte B — Relógio de Lamport e registro de eventos

**1. Por que o relógio de Lamport usa `max(contador_local, timestampRecebido) + 1` ao receber uma mensagem, em vez de simplesmente adotar o timestamp recebido diretamente?**

Porque adotar o timestamp recebido diretamente quebraria a garantia central
do algoritmo: que todo evento causalmente posterior tenha um timestamp
maior que os eventos que o causaram. Se a Agência 0 estivesse no contador 10
(ou seja, já processou 10 eventos locais) e simplesmente copiasse um
timestamp recebido de 3, o próximo evento local dela sairia com timestamp 4
- só que esse evento pode ter uma relação de causalidade com os 10 eventos
anteriores que ela mesma já processou. Usar apenas o timestamp recebido
"esqueceria" toda a história local da agência.

O "+1" também importa por outro motivo: garante que o evento de recebimento
em si sempre tenha um timestamp estritamente maior que o timestamp de envio
da mensagem, nunca igual. Isso preserva a propriedade de que "enviar
sempre acontece antes de receber", que é justamente o tipo de relação
causal que o relógio de Lamport precisa capturar corretamente.

**2. Se a Agência 0 está no evento de contador 10 e recebe uma mensagem com timestamp 3 (de uma agência mais "atrasada"), qual o novo valor do contador da Agência 0? O que isso implica sobre agências que processam muitos eventos rapidamente versus agências mais lentas?**

O novo valor seria max(10, 3) + 1 = 11. Como a Agência 0 já estava "à
frente" (contador 10 é maior que o timestamp recebido, 3), o contador quase
não muda - ele simplesmente continua de onde estava, ignorando na prática
o valor mais baixo recebido.

Isso implica que agências que processam muitos eventos rapidamente "puxam"
o relógio lógico do sistema inteiro para cima: uma agência lenta ou pouco
usada nunca consegue "atrasar" uma agência rápida - só o contrário, uma
agência rápida pode fazer o contador de uma agência lenta saltar várias
casas de uma vez quando elas finalmente trocam uma mensagem (foi
exatamente o que vi na prática entre a Agência 0 e a Agência 1 no meu teste
de transferência: a Agência 1 pulou de 1 direto para 4 ao receber uma
mensagem da Agência 0, que já estava mais adiantada). Isso é consistente
com a garantia do algoritmo - o relógio lógico nunca anda para trás -, mas
mostra que o valor absoluto do contador de uma agência não diz nada sobre
quantos eventos ela processou "de verdade": ele reflete tanto a atividade
local quanto o quanto ela já foi "contaminada" causalmente por agências
mais ativas.

---

## Parte D — Transferências

**1. No trecho `agenciaDestino === idAgencia` (mesma agência), por que a transferência local não precisa da lógica de `aoEnviar()`/`aoReceber()` do relógio de Lamport, enquanto a transferência entre agências precisa?**

Porque `aoEnviar()`/`aoReceber()` só fazem sentido quando existe uma
mensagem real trafegando entre dois processos diferentes, cada um com seu
próprio relógio local. Na transferência local (Ana → Carla, ambas na
Agência 0), débito e crédito são só duas operações sequenciais dentro do
mesmo processo, sem nenhuma comunicação de rede envolvida - por isso os dois
eventos usam `eventoLocal()`, e no meu log ficaram com timestamps
consecutivos: [Lamport 5] TRANSFERENCIA_DEBITO e [Lamport 6]
TRANSFERENCIA_CREDITO. É só o contador local incrementando normalmente,
regra 1 do algoritmo.

Já na transferência entre agências (Ana → Bruno, Agência 0 → Agência 1),
existem DOIS relógios independentes envolvidos, um por agência, e a
mensagem HTTP que carrega o crédito remoto é o evento que precisa
sincronizar essa causalidade entre eles. A Agência 0 usa `aoEnviar()` antes
de mandar a requisição (regra 2), anexando esse timestamp no corpo da
mensagem; a Agência 1, ao receber, usa `aoReceber(timestampRecebido)`
(regra 3) para garantir que seu próprio relógio "alcance" o da Agência 0.
No meu teste isso ficou visível: a Agência 0 tinha acabado de debitar em
[Lamport 2], e a Agência 1 - que só tinha processado sua própria criação
de conta em [Lamport 1] - recebeu a mensagem e pulou direto para [Lamport
4] no TRANSFERENCIA_CREDITO_REMOTO (max(1, 3) + 1 = 4, já que o envio da
Agência 0 tinha incrementado para 3 antes de mandar). Sem essa
sincronização, os relógios das duas agências ficariam "desconectados" -
Lamport não capturaria a relação de causa e efeito entre o débito em uma
agência e o crédito na outra.

**2. Reproduza a falha conhecida e observe o saldo da conta de origem depois do erro. Ele foi revertido? O que isso significa em termos de consistência do sistema bancário?**

Não, o saldo não foi revertido. Na minha reprodução, a conta 0 (Ana) estava
com saldo 55 antes do teste. Derrubei a Agência 1 (dona da conta 1, do
Bruno) e tentei transferir 10 da conta 0 para a conta 1. A API retornou
502 (Gateway Incorreto), com a mensagem "Débito já aplicado - inconsistência
conhecida (ver Sprint 4)" - e, ao consultar o saldo da conta 0 logo depois,
ele estava em 45, não em 55.

Isso significa que o sistema, nesse estado, viola a propriedade de
atomicidade que uma operação bancária precisa ter: a transferência deveria
ser "tudo ou nada" (ou debita E credita, ou nenhum dos dois), mas o que
aconteceu foi um estado intermediário - o débito foi persistido, mas o
crédito nunca aconteceu, porque a agência de destino estava inacessível no
momento exato entre as duas operações. Na prática, R$10 "desapareceram" do
sistema: saíram da conta da Ana e não entraram em lugar nenhum, porque a
Agência 1 nem chegou a processar a requisição (ela estava fora do ar).

Em um banco real, isso é inaceitável - seria dinheiro literalmente perdido,
sem nenhum registro de para onde foi. O único rastro que sobra é o evento
TRANSFERENCIA_FALHOU no log da agência de origem, que documenta a falha mas
não a corrige automaticamente. É exatamente essa lacuna que o Sprint 4
(transações distribuídas, com 2PC ou Saga) precisa fechar: garantir que ou
as duas operações (débito e crédito) aconteçam, ou nenhuma delas aconteça -
mesmo sob falha de rede ou de uma das agências.

**3. Pensando à frente para o Sprint 4: cite, em alto nível, duas formas possíveis de corrigir esse problema.**

Duas abordagens clássicas para garantir atomicidade nesse cenário
(discutidas na literatura de Sistemas Distribuídos, ex.: Coulouris et al.):

1) Two-Phase Commit (2PC): antes de aplicar qualquer mudança definitiva, a
agência de origem (coordenadora) pergunta à agência de destino se ela está
pronta para receber o crédito ("fase de preparação"). Só se AMBAS
confirmarem que conseguem executar a operação, a coordenadora manda o
"commit" definitivo para as duas; se qualquer uma falhar ou não responder,
manda "abort" e nenhuma mudança é aplicada. Isso evitaria exatamente o que
vi no meu teste: o débito só seria persistido de verdade depois de a
Agência 1 confirmar que estava no ar e pronta para creditar.

2) Saga (compensação): ao invés de bloquear as duas agências esperando uma
confirmação mútua, cada operação local é aplicada imediatamente, mas cada
uma vem acompanhada de uma "ação compensatória" pré-definida. Se o passo
seguinte da transação falhar (como a chamada remota nesse teste), o
orquestrador dispara a compensação do passo anterior - nesse caso, um
crédito de estorno na Agência 0, devolvendo os R$10 para a conta da Ana.
Diferente do 2PC, a inconsistência existe por um instante (a "janela" entre
o débito e o estorno), mas o sistema se autocorrige sem precisar que as
duas agências fiquem bloqueadas aguardando uma da outra.

---

## Parte E — Linha do tempo unificada

**1. O relógio de Lamport garante que, se A aconteceu antes de B causalmente, `timestamp(A) < timestamp(B)`. Ele não garante a volta. O que isso significa na prática quando você vê dois eventos com timestamps diferentes na linha do tempo, mas sem saber se um realmente influenciou o outro?**

Significa que a implicação só vale em um sentido. Ver timestamp(A) 
timestamp(B) na minha linha do tempo não me diz se A realmente causou B, ou
se são só dois eventos concorrentes que por acaso ficaram em posições
diferentes na ordenação. Por exemplo, [Lamport 2] TRANSFERENCIA_DEBITO na
Agência 0 e [Lamport 4] CRIAR_CONTA da Carla também na Agência 0 estão em
ordem crescente, mas eu sei (porque acompanhei a execução) que são duas
operações completamente independentes - uma não causou a outra, só
aconteceram nessa ordem porque foram meus comandos sequenciais. Sem esse
contexto externo, olhando só para os números, não dá pra saber com certeza:
o timestamp menor não prova causalidade, só é compatível com ela.

**2. Baseado no que você observou: o relógio de Lamport, sozinho, seria suficiente para um sistema que precisa distinguir com certeza "A e B são concorrentes" de "A aconteceu antes de B"? Por que isso motiva o relógio vetorial do Sprint 2?**

Não seria suficiente. O caso mais claro que observei foi o empate no
Lamport 4: a Agência 0 criou a conta da Carla e a Agência 1 aplicou um
crédito remoto, ambos com timestamp 4, mas com horaParede bem diferentes
(19:46 e 19:52). Isso confirma que são eventos concorrentes (nenhum causou
o outro) - só que eu só consigo afirmar isso com certeza porque sei o que
rodei manualmente. Se dois eventos tivessem timestamps DIFERENTES ao invés
de empatados, o relógio de Lamport sozinho não me daria como distinguir
"aconteceu antes de fato" de "só ficou com número menor por coincidência,
mas era concorrente". É exatamente essa ambiguidade que motiva o relógio
vetorial: em vez de um único contador por processo, cada processo mantém um
vetor com o contador de TODOS os processos que conhece, o que permite
comparar dois timestamps e determinar com certeza se um "domina" o outro
(causal) ou se nenhum domina o outro (concorrente) - sem depender de
inferência externa como eu tive que fazer aqui.

---

## Parte F — Autenticação (JWT)

### Justificativas de design

**Formato das credenciais escolhido:** login por **id da conta + senha**. A senha é definida no momento da criação da conta (`POST /contas`) e fica guardada na própria conta (nunca é devolvida nas respostas da API — o campo é marcado com `@JsonIgnore`). Essa escolha foi feita porque, neste sprint, a conta é a única entidade que já existe no sistema — criar um cadastro de "usuário" separado adicionaria uma entidade nova sem necessidade real. Como cada agência só guarda as contas sob sua responsabilidade (partição), o login também só funciona na agência dona daquela conta, o que é coerente com o resto da arquitetura.

**Chamada entre agências (`creditar-remoto`):** decidimos que essa chamada **também** precisa de um JWT válido (a rota está protegida pelo mesmo filtro que protege as demais), mas usando um **token interno separado** do token de usuário: gerado sob demanda pela agência de origem, com `subject = "sistema-interno"`, claim `tipo = "interno"` e expiração bem curta (1 minuto — token de uso único, gerado exatamente no momento da chamada). Justificativa: usar o token do usuário que iniciou a transferência exigiria propagá-lo entre agências e não faria sentido semanticamente (a chamada não é "em nome do usuário logado" perante a agência de destino, é uma chamada de sistema-a-sistema). Separar os dois tipos de token também limita o dano caso um vaze: um token interno comprometido não dá acesso às rotas de consulta/operação de uma conta específica.

**Exceção de `POST /contas` na autenticação:** diferente das demais rotas de
conta, a criação de conta não exige token JWT. Isso é proposital: exigir
autenticação para criar a primeira conta geraria um paradoxo (não há como
logar em uma conta que ainda não existe) — a analogia é abrir uma conta no
banco fisicamente, o que não exige já ser cliente. Essa liberação precisou
ser feita em dois pontos do Spring Security, que funcionam em camadas
independentes: no `JwtAuthFilter` (que decide se intercepta a requisição
pedindo token) e no `SecurityConfig` (que decide, via
`authorizeHttpRequests`, se a rota exige autenticação). Esquecer um dos dois
gera comportamentos diferentes: sem a exceção no filtro, o erro é 401 (token
ausente); sem a exceção no `SecurityConfig`, o erro é 403 (proibido, mesmo
sem token ser exigido pelo filtro) — foi exatamente esse segundo caso que
apareceu durante os testes.

### Perguntas

**1. Qual a diferença entre autenticação e autorização? Sua implementação verifica só uma das duas, ou as duas? Um usuário autenticado consegue sacar de uma conta que não é dele, na implementação atual?**

Autenticação responde "quem é você?" - confirma que a pessoa é realmente
quem diz ser (nesse sistema, provando que sabe a senha de uma conta e
recebendo um JWT válido assinado pelo servidor). Autorização responde "o
que você pode fazer?" - verifica se essa identidade já confirmada tem
permissão para a ação específica que está tentando executar.

Minha implementação verifica SÓ autenticação, não autorização. Testei isso
na prática: fiz login como a conta 0 (Ana), peguei o token dela, e usei
esse mesmo token para chamar POST /contas/3/sacar (conta da Carla, não da
Ana). A operação funcionou normalmente e sacou R$5 da conta da Carla - o
log confirma: [Lamport 3] SAQUE {id=3, valor=5.0, novoSaldo=5.0}.

O motivo é que o JwtAuthFilter só valida se existe um token e se ele é
criptograficamente válido (assinatura correta, não expirado) - ele nunca
compara o "subject" do token (o id da conta que fez login, extraído do
claims.getSubject()) com o :id que aparece na URL da requisição. Ou seja,
qualquer conta autenticada tem acesso irrestrito a qualquer outra conta na
mesma agência. Isso seria uma falha grave em um sistema real; a correção
seria adicionar uma checagem explícita nos controllers (ou um filtro
adicional) comparando o subject do token com o id da conta-alvo, rejeitando
com 403 quando forem diferentes.

**2. Por que o servidor não precisa consultar um banco de dados para validar a assinatura de um JWT a cada requisição? O que isso implica sobre escalabilidade, comparado a guardar sessões em memória no servidor?**

Porque o JWT carrega sua própria prova de validade dentro dele: a
assinatura HMAC (gerada com a chave secreta em JwtUtil.gerarToken) permite
que qualquer instância que conheça essa mesma chave verifique
matematicamente se o token não foi alterado, sem precisar perguntar a
ninguém "esse token ainda é válido?". O servidor só recalcula a assinatura
com a chave que já tem localmente (JwtUtil.validarToken) e compara - não
existe consulta a banco de dados nem a nenhum armazenamento externo nesse
processo.

Isso importa muito para escalabilidade porque, em um sistema com sessões em
memória (o modelo tradicional, com sessionId e um HttpSession guardado no
servidor), cada agência ficaria "amarrada" a saber quais sessões ela criou
- se uma requisição do mesmo usuário caísse em outra instância da agência
(em um cenário com múltiplas réplicas atrás de um load balancer, por
exemplo), essa segunda instância não teria a sessão e o usuário perderia o
login. Com JWT stateless (que é exatamente o que configurei em
SecurityConfig com SessionCreationPolicy.STATELESS), qualquer instância que
tenha a mesma chave secreta consegue validar o token de qualquer usuário,
sem precisar compartilhar estado entre elas. Isso é o que permite escalar
horizontalmente (adicionar mais instâncias da mesma agência) sem
complicação extra de sincronizar sessões.

**3. O que aconteceria com a segurança do sistema se a chave secreta usada para assinar o JWT vazasse?**

Seria uma falha crítica e completa. Como qualquer detentor da chave
consegue tanto validar quanto GERAR assinaturas válidas (é a mesma chave
usada nos dois sentidos, já que JwtUtil usa HMAC - um algoritmo simétrico),
alguém com a chave vazada poderia forjar um token JWT válido para
QUALQUER conta, sem nunca ter feito login de verdade e sem saber a senha
de ninguém. Bastaria montar um token com o "subject" da conta que quiser
(inclusive o token interno de agência-a-agência, usando
gerarTokenInterno(), que também usa a mesma chave) e assinar com a chave
vazada - o JwtAuthFilter aceitaria sem questionar, porque a assinatura
bateria matematicamente.

Isso é agravado pela falha de autorização que descobri na pergunta 1: como
o sistema também não verifica se o token corresponde à conta sendo
acessada, um invasor com a chave vazada não só conseguiria se autenticar
como qualquer conta, mas também teria acesso irrestrito a qualquer outra
conta da agência. Na prática, um vazamento da chave secreta comprometeria
a segurança inteira do sistema bancário. Por isso o application.properties
usa jwt.secret=${JWT_SECRET:...} - o valor padrão ali é só um placeholder
de desenvolvimento; em produção, essa variável de ambiente precisaria ser
configurada com um valor gerado aleatoriamente, mantido fora do controle
de versão, e rotacionado periodicamente.

---

## Parte G — Frontend

**1. Como o frontend "lembra" de reenviar o token em cada requisição depois do login? Descreva, em alto nível, o mecanismo implementado.**

O token retornado por `POST /auth/login` é salvo em `localStorage` (chave `iceibank_token`) e mantido também em memória no objeto `estado`. Toda chamada subsequente passa pela função central `chamarApi()`, que injeta automaticamente o cabeçalho `Authorization: Bearer <token>` quando `estado.token` existe — nenhuma tela precisa lidar com isso individualmente.

**2. Se o token expirar enquanto alguém está usando o frontend no meio de uma operação, o que acontece na implementação atual? A interface avisa a pessoa usuária, ou ela só vê um erro genérico?**

A interface avisa de forma clara, não é um erro genérico. A função central
`chamarApi()` em app.js intercepta especificamente o status HTTP 401: ao
detectar esse código, ela chama `limparSessao()` (removendo o token do
localStorage e do estado em memória) e lança um erro com a mensagem "Sua
sessão expirou. Faça login novamente." - essa mensagem é capturada pelo
bloco try/catch de cada ação (depósito, saque, transferência, etc.) e
exibida na caixa de mensagem vermelha correspondente daquela seção,
igual a qualquer outro erro de validação. Além disso, como `limparSessao()`
também dispara `renderSessao()`, a tela inteira volta para o estado
deslogado automaticamente, escondendo a área logada e mostrando de novo o
formulário de login - a pessoa não fica "presa" numa tela quebrada, é
redirecionada de volta para o login com uma explicação do que aconteceu.

**3. Esta unidade da disciplina trata de arquitetura MVC. No seu frontend, onde fica o "M" (Model), o "V" (View) e o "C" (Controller)? Eles existem de forma clara, ou o código ficou mais misturado do que o padrão sugere?**

Em app.js, dividi o código em três blocos comentados explicitamente:
MODEL (o objeto `estado`, mais a função `chamarApi()` que centraliza toda
comunicação com o backend), VIEW (as funções `render*` e `mostrarMensagem`/
`limparMensagem`, que só leem `estado` e mexem no DOM, sem chamar a API
diretamente) e CONTROLLER (os event listeners no final do arquivo, que
capturam a interação do usuário e orquestram Model e View).

Na prática, essa separação se sustenta razoavelmente bem para as operações
simples (ex.: `atualizarSaldo()` chama `chamarApi()` e depois `renderSaldo()`,
numa sequência clara), mas fica mais tênue no Controller: cada handler de
evento (ex.: o listener do botão "Transferir") mistura, no mesmo bloco,
tanto a leitura de inputs do DOM quanto a chamada à API quanto a atualização
da View - não existe uma camada de "Controller" isolada de verdade, tipo
uma classe separada. Num projeto maior, isso provavelmente precisaria de
uma refatoração para separar melhor "o que aciona a ação" de "como a ação
é executada" - mas para o tamanho e escopo deste sprint, a divisão em três
blocos comentados já deixa a lógica rastreável sem introduzir a
complexidade de um framework completo.

### Nota sobre a evidência `frontend-transferencia.png`

O print capturado para essa evidência mostra uma tentativa de transferência
entre agências que **falhou** (a Agência 1 estava fora do ar no momento do
teste), não uma transferência bem-sucedida. Isso não foi um erro do
frontend - pelo contrário, é uma boa demonstração de que a interface lida
corretamente com a limitação conhecida documentada na Parte D: o histórico
visível no print mostra o evento TRANSFERENCIA_FALHOU sendo registrado
normalmente, com a mensagem de erro apropriada.

Transferências bem-sucedidas (tanto local quanto entre agências) já foram
validadas e documentadas com evidências via linha de comando
(Invoke-RestMethod) nas evidências transferencia-local.png e
transferencia-entre-agencias.png. Optei por manter este print do frontend
como está, em vez de refazer o teste com a Agência 1 no ar, porque ele
agrega uma evidência adicional relevante (o comportamento da UI diante de
falha), complementando - não substituindo - a cobertura funcional já
demonstrada por linha de comando.

---

## Funcionalidade adicional (seção 2.1)

**Funcionalidade escolhida:** Histórico de transações por conta.

**O que ela faz:** um novo endpoint, `GET /contas/{id}/historico`, retorna a lista de todos os eventos registrados para uma conta específica (criação, depósitos, saques, débitos e créditos de transferência), lidos diretamente do arquivo de log `.jsonl` daquela agência. Cada evento retornado inclui o timestamp de Lamport, a hora de parede e os detalhes da operação.

**Por que essa:** o sistema já registra todo evento com riqueza de detalhes (Parte B), mas não havia nenhuma forma de consultar esses dados via API — só existiam como arquivo de log local ou agregados na linha do tempo geral (Parte E). Esse endpoint reaproveita a infraestrutura de eventos já implementada e entrega valor real: permite auditar o que aconteceu com uma conta específica sem precisar abrir o arquivo `.jsonl` manualmente.

**Evidência de teste:** ver `evidencias/sprint1/funcionalidade-adicional.png`.


---

# SPRINT 2

## Parte B — Relógio vetorial

**1. Com 3 agências, o vetor tem 3 posições. Se o sistema crescesse para 10 agências, o que aconteceria com o tamanho de cada vetor anexado a cada mensagem? Isso é um problema? Por quê (ou por que não)?**

O vetor teria 10 posições, ou seja, seu tamanho cresce linearmente com o número de processos (O(n)), e cada mensagem carregaria esse vetor inteiro. No meu teste com 3 agências, a mensagem de crédito levava `[3, 0, 0]`; com 10 seria algo como `[3, 0, 0, 0, 0, 0, 0, 0, 0, 0]`.

Para 10 agências isso não chega a ser problema: são 10 inteiros por mensagem, um custo pequeno perto do resto do corpo da mensagem (id da conta, valor, origem). O problema aparece em escala maior. Com milhares de processos, cada mensagem e cada linha de log carregaria milhares de inteiros, e o custo de comparar dois vetores (feito posição a posição) também cresce com n. Além disso, o vetor precisa ser fixo e conhecido de antemão: no meu código o tamanho vem de `NUMERO_AGENCIAS`, então incluir uma agência nova exigiria mudar todas as agências e invalidar os logs antigos. Existem variações que reduzem esse custo (vetores esparsos, que só enviam as posições alteradas, ou relógios de versão dinâmicos), mas o custo linear é o preço de ter a garantia de causalidade que o Lamport não dava.

**2. Dado V1 = [3, 1, 0] e V2 = [3, 2, 0]: qual evento aconteceu primeiro, ou eles são concorrentes? Justifique comparando posição a posição.**

V1 aconteceu antes de V2. Comparando posição a posição:

- Posição 0: 3 e 3, iguais (V1 ≤ V2).
- Posição 1: 1 e 2, então V1 < V2.
- Posição 2: 0 e 0, iguais (V1 ≤ V2).

V1[i] ≤ V2[i] em todas as posições e os vetores são diferentes, então V1 → V2 (V1 aconteceu antes de V2 e pode tê-lo influenciado). Nenhuma posição de V1 é maior que a de V2, então V2 não é anterior a V1.

**3. Dado V1 = [3, 1, 0] e V2 = [1, 3, 0]: qual evento aconteceu primeiro, ou eles são concorrentes? Justifique.**

São concorrentes. Comparando posição a posição:

- Posição 0: 3 contra 1, então V1[0] > V2[0].
- Posição 1: 1 contra 3, então V1[1] < V2[1].
- Posição 2: 0 e 0, iguais.

Como V1 é maior em uma posição e V2 é maior em outra, nem V1 ≤ V2 nem V2 ≤ V1. Nenhum dos dois eventos "conhecia" o outro: a agência 0 já tinha feito 3 eventos que a agência 1 ainda não tinha visto (V1[0]=3 contra 1), e a agência 1 tinha feito 3 eventos que a agência 0 não tinha visto (V2[1]=3 contra 1). Isso é exatamente o que o Lamport não conseguia afirmar: dois números diferentes não diriam se havia causalidade, e aqui o vetor prova que não há.



## Parte C — Publish/Subscribe entre agências

**1. No passo 4 da tarefa, o que aconteceu exatamente quando a Agência 1 voltou? Se a mensagem "sumiu" (não foi aplicada), isso foi porque a mensageria falhou, ou por outro motivo? Explique com base no que você observou no log.**

Derrubei a Agência 1 e transferi 30 da conta 0 (Ana) para a conta 1 (Bruno). A API respondeu normalmente ("Transferência publicada para a agência de destino"), e no RabbitMQ Manager a `fila-agencia-1` passou a mostrar Ready = 1 e Total = 1, enquanto as outras filas ficaram em 0. Ou seja, a mensagem ficou retida no broker, gravada em disco.

Quando subi a Agência 1 de novo, o consumidor recebeu a mensagem imediatamente e a fila voltou a 0 (entregue e confirmada com ack). Mas o log da Agência 1 mostrou `[Vetor [3, 1, 0]] CREDITO_REMOTO_FALHOU {idConta=1, valor=30.0, origemAgencia=0, motivo=conta nao encontrada}`, e a tentativa de login do Bruno retornou 401.

A mensageria não falhou: a mensagem foi entregue. O motivo do "sumiço" foi outro: as contas ficam só em memória (um `ConcurrentHashMap`), então, quando a Agência 1 reiniciou, a conta do Bruno deixou de existir. O crédito chegou, mas não encontrou onde ser aplicado. O vetor `[3, 1, 0]` confirma que a regra 3 foi aplicada: a posição 0 (valor 3) veio da mensagem da Agência 0, e a posição 1 (valor 1) é o primeiro evento da Agência 1 após reiniciar. Os 30 reais saíram da conta da Ana (saldo 70) e não entraram em lugar nenhum.

**2. Compare esse comportamento com o do Sprint 1 (chamada REST direta): o que melhorou com a mensageria, e o que continua sendo um problema em aberto (dica: pense na diferença entre "a mensagem não se perde" e "o sistema está correto")?**

O que melhorou: no Sprint 1, com a agência de destino fora do ar, a chamada REST falhava na hora (Connection refused, resposta 502) e o crédito nunca era tentado de novo. Agora a mensagem fica retida na fila durável e é entregue quando a agência volta, sem a origem precisar saber se o destino está no ar (desacoplamento no tempo). A resposta ao cliente também mudou de sentido: 200 passou a significar "mensagem publicada", e não "crédito aplicado".

O que continua em aberto: "a mensagem não se perde" não é o mesmo que "o sistema está correto". Neste teste a mensagem foi entregue e, mesmo assim, o dinheiro sumiu. O débito na origem continua sendo aplicado antes e sem reversão, e não há nenhuma ligação entre o débito e o resultado do crédito. Se o crédito falha (conta inexistente, agência reiniciada), a origem nunca fica sabendo, e o único rastro é o evento `CREDITO_REMOTO_FALHOU` no log do destino. Além disso, a mensagem é descartada com ack mesmo quando falha, então não há nova tentativa nem dead-letter queue. Faltam persistência das contas e uma transação distribuída (2PC ou Saga), que é o assunto do Sprint 4.

**3. O consumidor de mensagens (`assinar`) processa créditos sem passar por nenhuma verificação de token JWT. Isso é um problema de segurança? Por que sim, ou por que não - pense em quem consegue publicar uma mensagem na exchange do RabbitMQ hoje, no seu ambiente de desenvolvimento.**

Sim, é um problema, embora de natureza diferente do das rotas HTTP. O listener não é uma rota do Express (ou do Spring MVC), então não passa pelo `JwtAuthFilter` e não tem como carregar um cabeçalho de token. A confiança aqui está na própria exchange: o consumidor assume que toda mensagem na fila foi publicada por uma agência legítima.

No meu ambiente, quem pode publicar na exchange é qualquer pessoa que tenha a URL AMQP da instância do CloudAMQP, que contém usuário e senha. Essa URL já apareceu em tela e em conversa durante o desenvolvimento, então tive que considerar a senha comprometida e trocá-la. Com a URL, alguém poderia publicar uma mensagem `agencia.1.creditar` com qualquer `idConta` e `valor`, e a agência aplicaria o crédito sem questionar: não há autenticação da origem, assinatura da mensagem nem validação do campo `origemAgencia`, que é só um número dentro do corpo. Também não há limite de valor.

Para mitigar, seria preciso: usar usuários e permissões distintos por agência no RabbitMQ (só a Agência 0 publica como origem 0, por exemplo), assinar as mensagens (um HMAC ou um JWT dentro do corpo, validado pelo consumidor), validar os dados recebidos e guardar a URL em um segredo fora do código e do histórico do repositório. No Sprint 1 a chamada entre agências carregava um token interno; ao migrar para mensageria esse token deixou de existir, então a proteção passou da camada HTTP para a camada do broker.




## Parte D — Linha do tempo causal

**1. No Sprint 1, o relógio de Lamport não permitia essa análise (dois timestamps diferentes não davam certeza sobre concorrência). O que exatamente, no relógio vetorial, torna possível essa comparação confiável?**

No Lamport, cada evento tem um único número, e a ordem entre números só informa uma direção: se A aconteceu antes de B, então T(A) < T(B). A volta não vale, então T(A) < T(B) não prova que A influenciou B. Esse número único resume tudo o que o processo sabe em um só valor, e perde a informação de quem contribuiu com o quê.

No relógio vetorial, cada evento guarda um contador por agência, ou seja, o que aquele processo sabia sobre cada agência no momento do evento. Isso torna a comparação confiável nos dois sentidos: V1 aconteceu antes de V2 se, e somente se, V1[i] ≤ V2[i] em todas as posições (e os vetores são diferentes). Se nenhum dos dois vetores é menor ou igual ao outro, os eventos são concorrentes, porque nenhum dos dois conhecia o outro. É essa equivalência (nos dois sentidos) que o Lamport não tinha, e que o `compararVetores` do meu `MesclarLogs` implementa.

**2. Encontre, no seu próprio teste, um par de eventos que o script classificou como concorrente. Faz sentido, olhando para o que cada evento representa? Explique por que eles realmente não têm relação de causa e efeito entre si.**

O par que escolhi foi `[agencia-2] CRIAR_CONTA [0, 0, 1]` × `[agencia-1] TRANSFERENCIA_CREDITO_REMOTO [3, 2, 0]`.

Comparando posição a posição:

- Posição 0: 0 contra 3, então V1 < V2.
- Posição 1: 0 contra 2, então V1 < V2.
- Posição 2: 1 contra 0, então V1 > V2.

V1 é menor em duas posições e maior em uma, então nem V1 ≤ V2 nem V2 ≤ V1: são concorrentes. Faz sentido pelo que cada evento representa. A criação da conta da Carla aconteceu só na Agência 2, e a Agência 2 não participou da transferência: não enviou nem recebeu nenhuma mensagem. O crédito remoto é consequência de uma transferência entre as agências 0 e 1. O vetor do crédito tem 0 na posição 2, ou seja, a Agência 1 nunca soube da existência de nenhum evento da Agência 2, e o vetor da criação da Carla tem 0 nas posições 0 e 1, ou seja, a Agência 2 nunca soube de nada das outras. Sem nenhum caminho de mensagens ligando os dois, não pode haver causa e efeito.

Em contraste, o par `TRANSFERENCIA_DEBITO [2,0,0]` e `TRANSFERENCIA_CREDITO_REMOTO [3,2,0]` aparece como causal: 2 ≤ 3, 0 ≤ 2 e 0 ≤ 0. É a regra 3 em ação, já que o crédito carregava o `[3,...]` da mensagem. O script os classifica corretamente como "antes", e não como concorrentes.

**3. O algoritmo de comparação de vetores neste script é O(n²) no número de eventos (compara todos os pares). Isso seria um problema em um sistema real com milhões de eventos? O que se poderia fazer para tornar essa análise mais escalável?**

Sim, seria um problema. Com n eventos há cerca de n²/2 pares, e cada comparação ainda custa O(k), com k o número de agências. Para 1 milhão de eventos são da ordem de 5 × 10¹¹ comparações, e o script ainda carrega todos os eventos na memória. No meu teste, com 5 eventos, o custo é irrelevante.

Para escalar, algumas opções: não comparar todos os pares, e sim consultar só os eventos relevantes para uma pergunta específica, como "o que influenciou este evento?"; agrupar os eventos por agência (cada log já é totalmente ordenado pela própria posição do vetor) e comparar apenas fronteiras entre agências; processar em janelas de tempo, já que eventos distantes no tempo e já cobertos por mensagens trocadas deixam de poder ser concorrentes; guardar os eventos em um banco indexado por vetor, em vez de arquivos `.jsonl`; e paralelizar a análise por partição. Em sistemas reais costuma-se ainda limitar o que se registra, só pontos de interesse e não cada operação.





## Funcionalidade adicional (seção 2.1) — Dead-letter queue

**Funcionalidade escolhida:** dead-letter queue para créditos que falham no consumidor.

**O que ela faz:** cada agência ganhou uma fila `fila-agencia-N.dlq`, ligada à exchange `iceibank.eventos.dlx`. A fila principal `fila-agencia-N` declara essa exchange como dead-letter exchange. Quando o consumidor não consegue aplicar um crédito (conta inexistente), ele registra o evento `CREDITO_REMOTO_FALHOU` no log, com o vetor, e rejeita a mensagem sem recolocá-la na fila (`AmqpRejectAndDontRequeueException`). O RabbitMQ então a encaminha para a DLQ, onde fica retida, com o cabeçalho `x-death` indicando a origem e o motivo.

**Por que essa:** no teste de resiliência da Parte C, o crédito que chegou à Agência 1 sem conta de destino foi registrado em log e descartado com ack, e o valor sumiu sem rastro recuperável. A DLQ resolve essa parte: a mensagem não se perde e pode ser inspecionada (e, no futuro, reprocessada) depois que o problema for corrigido. Ela não resolve a consistência do sistema, porque o débito na origem continua sem ser revertido; isso depende de uma transação distribuída (Sprint 4).

**Como testei:** transferi 30 da conta 0 para a conta 4 (Agência 1), que não existia. A API respondeu 200 (publicada), a Agência 1 registrou `CREDITO_REMOTO_FALHOU` e a `fila-agencia-1.dlq` passou a mostrar 1 mensagem, com a `fila-agencia-1` em 0. **Decisão:** não usei retentativas, porque cada uma chamaria `aoReceber` de novo e inflaria o relógio vetorial e o log, e uma conta inexistente não passa a existir sozinha.

**Observação sobre a Parte C:** a resposta 2 da Parte C descreve o comportamento antes desta funcionalidade (mensagem descartada com ack, sem dead-letter). Esse ponto passa a ser tratado aqui.

**Evidência:** `evidencias/sprint2/funcionalidade-adicional.png`. 




# SPRINT 3

## Parte A — Mensagens de eleição e coordenador

**1. Por que o Bully elege o maior ID, e não o menor? O resultado mudaria se a regra fosse invertida?**

O algoritmo só precisa de uma ordem total, conhecida por todas as agências, para decidir quem tem prioridade; "maior ID vence" é a convenção do algoritmo original (Garcia-Molina, 1982): quem inicia uma eleição consulta apenas os processos de ID maior que o seu. Se a regra fosse invertida (menor ID vence), o algoritmo continuaria correto, pois bastaria trocar a comparação (`a.id < idAgencia`) e a agência 0 passaria a ser a líder preferida. O que importa é que todos usem o mesmo critério. Na prática, a única diferença seria qual agência assume a liderança quando todas estão ativas.

**2. Mais de uma agência declarou `TORNOU_LIDER` na subida. É um bug?**

É comportamento esperado do algoritmo, e não um bug. Nos logs da subida, a agência 0 declarou `TORNOU_LIDER` ([4,0,0]) porque as agências 1 e 2 ainda não estavam no ar e ninguém de ID maior respondeu. Em seguida a agência 1 subiu e também se declarou líder ([0,3,0]); a agência 0 recebeu `LIDER_ANUNCIADO` com `liderId=1` ([7,4,0]). Por fim a agência 2 subiu, se declarou líder ([0,0,2]) e anunciou o resultado: a agência 0 registrou `LIDER_ANUNCIADO` com `liderId=2` ([8,4,3]) e a agência 1 também ([0,6,4]). Cada agência só enxerga as que estão ativas naquele instante, então a "líder" é uma crença local e provisória até aparecer alguém de ID maior. O que o algoritmo garante é a convergência, e não que exista uma única declaração durante a subida: no final, as três agências responderam `liderAtual = 2` em `/bully/lider`.

**3. `/bully/eleicao` não tem autenticação. É um problema real de segurança?**

É um problema real, embora de impacto limitado nesta sprint. Qualquer processo que alcance a URL de uma agência pode disparar eleições repetidas, causando instabilidade na liderança. Pior: `/bully/coordenador` também é aberto, então um processo externo poderia anunciar um `liderId` falso e as agências o aceitariam sem verificar. Como a líder é só informativa nesta sprint, o dano fica restrito ao painel do app; no Sprint 4, quando a líder passar a coordenar transações distribuídas (2PC), uma líder falsa poderia manipular transações. Como mitigação, seria preciso autenticar as chamadas entre agências (por exemplo, com um segredo compartilhado ou token interno, como existia no Sprint 1) e restringir essas rotas à rede interna. Nesta entrega, `/bully/**` ficou fora do JWT de propósito, porque as agências não têm usuário para se autenticar entre si e `/bully/lider` precisa ser lido pelo app.

## Parte B — Heartbeat e failover

**1. Qual o efeito de um intervalo de heartbeat muito curto (100 ms) e de um muito longo (60 s)?**

Com 100 ms, cada agência que não é líder faria 10 consultas por segundo à líder. Isso gera tráfego e CPU desnecessários e, principalmente, aumenta os falsos positivos: qualquer resposta lenta vira "líder morta" e dispara uma eleição. Com 60 s, o sistema continuaria apontando para uma líder que já caiu por até um minuto, e nesse tempo o app e as demais agências teriam uma líder inexistente. Adotamos 3 s de intervalo, 1 s de timeout por consulta e 2 falhas seguidas antes de declarar a líder morta, o que dá uma detecção de até cerca de 8 s no pior caso. Quando a líder 2 foi derrubada, as agências 0 e 1 registraram `LIDER_NAO_RESPONDEU` às 23:15:07 (UTC) com 0,1 s de diferença, e a agência 1 virou líder (`TORNOU_LIDER`) 0,2 s depois. A agência 0 recebeu o `LIDER_ANUNCIADO` com `liderId=1` e as duas passaram a responder `liderAtual = 1`.

**2. Quando a agência 2 volta, ela reassume a liderança. Isso é desejável? Que problemas práticos isso traz?**

É o comportamento do Bully (o maior ID ativo sempre vence), e foi o que observamos: a agência 2 subiu às 23:21:26, iniciou a eleição e se declarou líder em 0,07 s, e as agências 0 e 1 registraram `LIDER_ANUNCIADO` com `liderId=2` às 23:21:28. Ele traz problemas práticos: (a) a liderança troca duas vezes sem necessidade (2 → 1 → 2), o que no Sprint 4 poderia interromper uma transação 2PC coordenada pela agência 1; (b) a agência que volta perdeu seu estado em memória (as contas são apagadas e o relógio vetorial recomeçou do zero, com primeiro evento `[0,0,1]`, como mostra o log), e mesmo assim assume a liderança; (c) uma agência instável, que cai e sobe várias vezes, provoca trocas de líder em sequência. Uma alternativa seria manter a líder atual enquanto ela estiver saudável, como fazem algoritmos como o Raft, mas isso foge do Bully clássico.

**3. O timeout de 1 s pode declarar morta uma agência apenas lenta. O que acontece e como mitigar?**

Num sistema assíncrono não dá para distinguir uma agência lenta de uma agência caída: ambas simplesmente não respondem a tempo. Observamos isso na prática, com a máquina de desenvolvimento sobrecarregada. Na primeira versão do heartbeat (uma única falha bastava), às 22:33:45 (UTC) as agências 0 e 1 declararam a agência 2 morta, embora ela estivesse no ar. Depois disso as agências 0 e 1 se declararam líderes ao mesmo tempo, e a agência 1 aceitou o anúncio da agência 0, de ID menor. O sistema só convergiu de novo para a agência 2 às 22:34:09. Corrigimos dois pontos: a líder só é declarada morta após 2 falhas seguidas, e uma agência ignora (`COORDENADOR_IGNORADO`) o anúncio de líder vindo de um ID menor que o seu e conduz a própria eleição. Com isso, num novo falso alarme (23:15:38, a agência 0 declarou a agência 1 morta), a agência 0 virou líder temporariamente, a agência 1 ignorou o anúncio às 23:15:52, reassumiu às 23:16:03 e as duas convergiram às 23:16:14. A mitigação tem custo: mais tolerância significa detectar mais devagar uma queda real. Outras opções seriam timeouts adaptativos, ou exigir confirmação de mais de uma agência antes de eleger.


## Parte C — Observando a eleição

**1. Quantas vezes a liderança mudou de mãos na subida inicial, antes de estabilizar? Isso tem custo real, mesmo sem afetar o resultado final?**

O histórico gerado por `HistoricoLideranca` mostra 3 declarações de liderança na subida: a agência 0 às 23:11:22 (UTC), a agência 1 às 23:11:29 e a agência 2 às 23:11:41. A liderança mudou de mãos 2 vezes (0 → 1 → 2) em cerca de 20 s, até as agências 0 e 1 registrarem o `LIDER_ANUNCIADO` com `liderId=2` (23:11:41 e 23:11:42). O resultado final não é afetado, mas existe custo. Cada declaração dispara um anúncio `/bully/coordenador` para as outras agências, e cada eleição envia `/bully/eleicao` a todas as de ID maior: nessa subida foram cerca de 9 chamadas HTTP (4 da agência 0, 3 da agência 1 e 2 da agência 2), muitas para agências que ainda nem estavam no ar. Cada chamada sem resposta consome o timeout de 1 s da thread que a fez, e cada mudança gera eventos nos logs e um painel de líder que "pisca" no app. Como subimos as agências com alguns segundos de diferença, a tempestade foi pequena. Com todas subindo ao mesmo tempo, cada agência iniciaria uma eleição e receberia as eleições das de ID menor, e o número de mensagens cresceria com o quadrado do número de agências no pior caso. Uma mitigação possível seria atrasar um pouco a primeira eleição, para dar tempo de as outras subirem.


## Parte D — App Flutter

**1. Como o app decide a frequência de consulta de `/bully/lider`? Qual o trade-off?**

O app consulta a cada 3 s enquanto a tela principal está aberta, com timeout de 2 s por agência e uma consulta por vez (sem sobreposição). O valor parte do próprio backend: o heartbeat das agências é de 3 s e uma queda só é confirmada após 2 falhas seguidas (cerca de 7 a 8 s), então consultar mais rápido que isso não faria o painel mudar antes; só gastaria rede e bateria. Um intervalo muito curto (500 ms) mantém o rádio do celular ativo, drena a bateria e sobrecarrega as agências. Um muito longo (30 s) deixaria o painel desatualizado por meio minuto depois de uma troca. Com 3 s o painel reage em poucos segundos depois que as agências concordam. O timer é cancelado quando a tela principal sai de cena (logout); como melhoria, ele também poderia pausar quando o app vai para segundo plano.

**2. Se duas agências respondessem líderes diferentes durante uma transição, como o app se comporta? É um problema real?**

O app consulta uma agência por vez e continua usando a última que respondeu, então mostra a crença de uma única agência, sem misturar respostas. Se essa agência ainda não conhece a nova eleição, o painel mostra por alguns segundos a líder antiga (ou "Eleição em andamento", quando ela responde `liderAtual = null`) e corrige sozinho na consulta seguinte, assim que o anúncio chega a ela. Isso aconteceu de verdade nos nossos logs: no teste de 23:15 (UTC), a agência 0 se considerou líder de 23:15:44 até 23:16:14, enquanto a agência 1 se considerava líder o tempo todo; só concordaram depois de cerca de 30 s, com a máquina sobrecarregada. Para um painel apenas informativo isso se resolve sozinho. Seria um problema real se uma decisão dependesse dessa leitura, como no 2PC do Sprint 4: lá não bastaria perguntar a uma agência; a própria agência que recebe a operação teria que confirmar que é a líder.

**3. O que foi reaproveitado do frontend web do Sprint 1 e o que precisou ser repensado no mobile?**

Reaproveitamos os conceitos: o mesmo contrato da API (REST com JWT no header `Authorization: Bearer` e erros no formato `{"erro": "..."}`), um wrapper único de chamadas que centraliza o tratamento de 401 (o `chamarApi` virou o `ApiClient`), a separação entre estado, telas e lógica (o MVC do web virou `AppState`, telas e `LiderService`), e o particionamento das contas por `id % 3`. No web a pessoa escolhe a URL da agência num seletor; no app a agência é deduzida do número da conta. O que mudou por ser mobile: o app roda em outro dispositivo, então o emulador acessa o computador por `10.0.2.2` (e HTTP sem TLS exigiu liberar `usesCleartextTraffic` no Android), não existe CORS porque não há navegador, o token precisa ser guardado no aparelho (`shared_preferences`, no lugar do `localStorage`), o sistema operacional pode encerrar o app a qualquer momento, e a rede móvel é instável e consome bateria. Isso motiva a consulta periódica econômica da Parte D e o modo offline-first da Parte F.


---

## Parte E — Sincronização offline-first no backend

**Evidência:** `evidencias/sprint3/conflito-sincronizacao.png` (409 ao sincronizar com o vetor antigo; 200 ao reenviar com o `vetorAtual` devolvido no conflito). Implementação: `CompararVetores.java`, `SincronizarRequest.java` e `ContasController` (`GET /contas/{id}` devolve `vetorAtual`; `POST /contas/{id}/sincronizar`).

**1. Por que comparar o vetor inteiro e não só o saldo?**
O saldo só diz *o que* a conta vale agora, não *se algo aconteceu* desde a última leitura do app. Dois casos mostram a diferença: (a) um depósito de R$ 10 e um saque de R$ 10 feitos enquanto o app estava offline deixam o saldo idêntico, mas o estado mudou e a operação pendente foi planejada sobre um histórico que não existe mais; a comparação de saldo não vê nada, o vetor avançou e vê. (b) Com saldo igual, uma operação que depende de ordem (por exemplo um saque que só era seguro antes de outro saque) seria aplicada às cegas. O vetor registra a causalidade: se o `vetorConhecido` do app é igual ao atual, nenhum evento ocorreu depois da leitura; se é menor, o app trabalhou com uma visão antiga; se é concorrente, houve eventos que o app não viu. Isso detecta mudanças que o saldo esconde.

**2. Por que qualquer mudança no vetor da agência é conflito?**
O vetor é mantido **por agência**, não por conta: cada evento local da agência (depósito de qualquer conta, uma eleição Bully, uma falha de heartbeat) incrementa a mesma posição. Assim, o vetor não distingue "mudou a minha conta" de "mudou outra conta da mesma agência", e a comparação trata os dois como conflito (falso positivo). No nosso sistema isso é ainda mais visível, porque os eventos do Bully (eleição, anúncio de líder, falha do líder) também avançam o vetor, então até a instabilidade de liderança pode gerar um 409. A simplificação existe porque é barata e segura (nunca deixa passar um conflito real). Para detectar por conta seria preciso manter um vetor (ou um número de versão) **por conta**, atualizado apenas pelas operações daquela conta, e o app guardaria e enviaria o vetor da sua conta. Assim, uma operação em outra conta, ou um evento do Bully, não causaria conflito.

**3. O que o app deve fazer após um 409?**
Perguntar à pessoa usuária. Descartar em silêncio perde uma operação que a pessoa fez de boa-fé (ela viu o saldo subir). Reenviar automaticamente é perigoso: o estado mudou e a decisão original pode não valer mais (um saque feito com o saldo antigo pode zerar a conta de forma inesperada). Como é dinheiro, quem decide é a pessoa, com a informação certa: o app mostra a operação pendente e o saldo real atual da agência (que veio no `contaAtual` do 409) e oferece "Aplicar mesmo assim" ou "Descartar operação". O detalhe da implementação está na Parte F.

---

## Parte F — App offline-first

**Evidências:** `app-offline.png` (operação pendente sem erro), `app-sincronizacao.png` (sincronização automática ao reconectar) e `app-conflito.png` (diálogo do 409), todas em `evidencias/sprint3/`.

**1. Qual biblioteca de armazenamento local e por quê?**
Usei `shared_preferences`, guardando um JSON por conta (`iceibank_cache_<id>`) com o saldo, o último `vetorAtual` conhecido e a fila de operações pendentes. Motivos: o volume é muito pequeno (um saldo, um vetor de 3 inteiros e poucas operações), já estava no projeto (guarda o token), funciona em Android e no Chrome (onde rodamos a demo) e eliminou o custo de configurar esquema e migrações num prazo curto. Alternativas consideradas: `sqflite` (bom para muitos registros e consultas, mas exagerado aqui e sem suporte em Flutter Web), Hive e Drift (também adequados, mas exigem geração de código ou configuração extra). Trade-off: `shared_preferences` não é transacional nem cifrado; num app real eu migraria a fila para um banco local e guardaria o token em armazenamento seguro. Também não usei `connectivity_plus`: o app tenta sincronizar a cada 5 s e, ao voltar a conexão, a fila é enviada sozinha, o que cobre o mesmo caso sem depender do estado de rede reportado pelo sistema (que pode dizer "online" sem alcançar a agência).

**2. O que aconteceu na tela quando a sincronização foi recusada (409)?**
Com o app offline, depositei R$ 10 (ficou pendente) e, por outro caminho, fiz um depósito direto na mesma conta pela API, o que avançou o vetor da agência. Ao reconectar, o app enviou a operação com o vetor antigo e a agência respondeu 409. O app **não aplicou nem descartou nada sozinho**: abriu um diálogo "Conflito de sincronização (409)" mostrando a operação pendente, o saldo real atual da agência e duas opções: "Aplicar mesmo assim" (adota o `vetorAtual` devolvido e reenvia a operação) e "Descartar operação" (remove da fila e volta ao saldo real, reaplicando só o que continua pendente). Enquanto o conflito não é resolvido, a fila para: nenhuma operação seguinte passa na frente. Escolhi esse comportamento pelas razões da Parte E, pergunta 3: em dinheiro, a decisão deve ser da pessoa, com o saldo verdadeiro à vista.

**3. Qual o risco da UI otimista num app bancário e como o design reduz?**
O risco é mostrar como feito um dinheiro que a agência ainda não confirmou: a pessoa pode gastar um saldo que não existe, ou acreditar que um depósito entrou quando ele será recusado ou conflitar. Mitigações no app: (a) a operação pendente aparece num cartão laranja próprio ("PENDENTE de sincronização"), com a lista das operações e o indicador "OFFLINE"; (b) o saldo mostra o aviso "Saldo otimista: inclui operações pendentes ainda não confirmadas"; (c) saques offline são validados contra o saldo local, então não deixam gastar mais do que o saldo otimista; (d) a agência continua sendo a fonte da verdade: só aplica se o vetor bater (senão 409) e valida saldo no servidor (400 se insuficiente, e o app descarta a operação e avisa); (e) o conflito é resolvido pela pessoa, e a fila é enviada em ordem. Limitação: a transferência não tem modo offline, só depósito e saque.

**Como reproduzir offline e conflito sem DevTools (modo de teste do app):** a aba *Teste* tem a chave "Simular offline", que faz o `ApiClient` tratar todas as chamadas bancárias como falha de rede (o painel da líder continua consultando as agências, para o failover seguir visível). Para provocar o 409: (1) ligar "Simular offline" e fazer um depósito, que fica pendente; (2) tocar em "Simular mudança externa (+R$ 50)", que faz um depósito direto na agência e avança o vetor dela; (3) desligar "Simular offline": a fila tenta sincronizar com o vetor antigo, a agência responde 409 e o app abre o diálogo de conflito. A tela de login também tem o botão "Criar contas de teste (0, 1 e 2)". A interface foi organizada em três abas (Início, Operações e Teste), com cartão de saldo em destaque, aviso de offline e pendentes, e painel da líder com as agências ativas.

---

## Funcionalidade adicional (Sprint 3) — Indicador de agências ativas

**O que é:** o painel de liderança do app Flutter passou a mostrar, além de quem é a líder, **quais das 3 agências estão respondendo agora**. O cabeçalho exibe "Agências ativas: N de 3" e cada agência aparece como uma etiqueta: **líder** (estrela, destacada), **no ar** (verde) ou **fora do ar** (vermelho).

**Como funciona:** o `LiderService` (`app_mobile/lib/services/lider_service.dart`) antes perguntava `GET /bully/lider` a uma agência por vez e parava na primeira que respondia. Agora ele consulta as 3 agências **em paralelo** (`Future.wait`, timeout de 2 s cada) a cada 3 s. Uma agência é considerada ativa se respondeu a requisição com sucesso; as respostas definem o mapa `ativas`. A líder continua sendo lida da última agência que respondeu e que ainda está no ar, para não alternar entre agências que discordam durante uma eleição. O widget `PainelLider` redesenha as etiquetas a cada atualização.

**Por que é útil:** durante o failover o painel mostra a causa e o efeito juntos: a agência 2 (líder) vira "fora do ar" em vermelho, o contador cai para "2 de 3" e, após o heartbeat e a eleição, a estrela passa para a agência 1. Antes só se via a mudança de líder, sem saber qual agência tinha caído.

**Evidência:** `evidencias/sprint3/app-agencias-ativas.png` (app com a agência 2 fora do ar, "2 de 3" e a nova líder). Commit próprio: `feat(app): adiciona indicador de agencias ativas no painel da lider`.

---

# SPRINT 4

## Parte A — Persistência, containers e rotas internas protegidas

**Nota de implementação:** o roteiro apresenta o código em Node.js; o ICEIBank é em Java (Spring Boot), então cada peça foi traduzida para o equivalente em Java: `config.js` → `AgenciaProperties` (variáveis de ambiente `AGENCIA_ID`, `PORTA_BASE`, `AGENCIAS_HOSTS`, `DATA_DIR`, `TOKEN_INTERNO`); `armazenamento.js` → `EstadoDuravel` (arquivo temporário + `FileChannel.force(true)` + `Files.move(..., ATOMIC_MOVE)`); `saldo.js` → saldo disponível em `Conta`/`ContaService` (saldo menos o reservado); `autenticacaoInterna` → `AutenticacaoInternaFilter` (cabeçalho `x-token-interno`); `protocoloController` → `ProtocoloController` (`/2pc/**`). O `GET /bully/lider` continua público para o app Flutter. Foi acrescentada ao `docker-compose.yml` a variável `RABBITMQ_URL`, lida do `.env` (nunca versionado) por conter a senha do CloudAMQP da Sprint 2.

**Evidências:** `evidencias/sprint4/compose-up.png` (as 3 agências no ar, portas 4000–4002), `evidencias/sprint4/persistencia-volume.png` (a conta continua lá depois de `docker compose restart agencia-0`) e `evidencias/sprint4/token-interno-401.png` (`GET /2pc/transacoes` sem o cabeçalho responde 401 com `{"erro": "Token interno ausente ou inválido."}`, e com o token responde 200 com `coordenacoes` e `participacoes` vazias). Commit: `feat(sprint4): persistencia atomica, containers e rotas internas protegidas`.

**1. Por que o arquivo é gravado em um temporário e depois renomeado, em vez de sobrescrever o arquivo definitivo diretamente? O que poderia ficar no disco se a agência caísse no meio de uma escrita direta?**

Sobrescrever o arquivo definitivo é um processo em vários passos (truncar o arquivo, escrever os bytes, fechar), e uma queda em qualquer um deles deixa o arquivo no meio do caminho. Dependendo do momento, ficaria um arquivo vazio (a queda veio logo após o truncamento), um JSON cortado no meio, ou uma mistura de bytes novos e antigos. Na subida seguinte a agência não conseguiria ler o estado (o parse do JSON falharia) ou, pior, leria um estado incoerente: por exemplo, o saldo já debitado mas a reserva e o estado da transação ainda antigos. Em ambos os casos se perderia justamente o que o voto SIM do 2PC prometeu guardar, sem a cópia anterior boa para voltar.

Com o temporário, o arquivo definitivo nunca é tocado enquanto se escreve: ele contém sempre o estado completo anterior. A sequência é: (1) escrever tudo no `.tmp`; (2) `force(true)` (fsync), que obriga o sistema operacional a levar os bytes até o disco, porque sem isso ele poderia gravar o rename antes dos dados e deixar um arquivo vazio após uma queda de energia; (3) `ATOMIC_MOVE`, que troca o nome em uma única operação indivisível. Depois de uma queda existem só duas possibilidades: o arquivo antigo completo (a queda foi antes do rename) ou o novo completo (foi depois). Um `.tmp` que sobra é uma escrita interrompida que nunca foi promovida, e por isso o `EstadoDuravel` o descarta ao subir. Além disso, como contas, reservas e o estado das transações ficam no mesmo arquivo, a mudança do saldo e a mudança do estado da transação são gravadas juntas ou nenhuma delas é.

**2. Se você removesse o volume do `docker-compose.yml` e recriasse os containers (`docker compose down` seguido de `up`), o que aconteceria com as contas? E se, no meio de uma transação 2PC, um participante perdesse o disco dessa forma: o que ele "esqueceria" e que problema isso causaria ao protocolo?**

Sem volume, o estado (`/dados/estado-agencia-N.json`) fica na camada gravável do container, que é descartada quando o container é removido e recriado. O `down` seguido de `up` criaria containers novos com `/dados` vazio, e cada agência subiria sem nenhuma conta: o `GET /contas/{id}` responderia 404 para contas que existiam, e os saldos e os logs de eventos seriam perdidos. (Com o volume nomeado, só um `docker compose down -v`, que apaga os volumes, causaria o mesmo; o `restart` e o `down` simples preservam os dados, como o print `persistencia-volume.png` mostra.)

Se isso acontecesse a um participante no meio de uma transação 2PC, ele esqueceria exatamente a promessa que fez ao votar SIM: o registro da participação (transação preparada) e a **reserva** do valor. Isso quebra o protocolo de dois modos. Primeiro, o valor deixaria de estar reservado, então o mesmo dinheiro poderia ser gasto por outro saque, e a agência não teria mais como cumprir o que prometeu. Segundo, quando o coordenador, que já decidiu COMMIT, enviasse a decisão, o participante não reconheceria a transação e não poderia aplicá-la. Resultado: a origem pode ter debitado e o destino nunca creditar, ou o contrário, violando a atomicidade, que é a única garantia que o 2PC existe para dar. É por isso que a regra do protocolo é gravar a promessa em disco **antes** de enviar o voto.

**3. O relógio vetorial (Sprint 2) não foi persistido: ao reiniciar, a agência volta a contar de `[0,0,0]`. Isso pode violar a causalidade registrada nos logs? Descreva um cenário concreto e proponha uma correção simples.**

Sim, pode. O relógio vetorial só tem sentido se for monotônico: cada evento novo deve ter um vetor que "vem depois" de todos os anteriores da mesma agência. Ao zerar, a agência perde essa história. Cenário concreto: a agência 1 está com o vetor `[2,5,1]` e registra um `DEPOSITO` com esse valor. Ela cai e sobe de novo com `[0,0,0]`; o próximo evento (por exemplo, um `SAQUE` na mesma conta) recebe `[0,1,0]`. Na linha do tempo causal, comparando os vetores, `[0,1,0]` é anterior a `[2,5,1]`: o saque, que aconteceu depois, aparece **antes** do depósito. O log passa a afirmar uma ordem causal falsa, e os eventos entre as duas gerações da agência podem até aparecer como concorrentes, e não ordenados. Outras agências que guardaram vetores maiores da agência 1 também descartariam, na mescla, os valores "menores" que ela passa a anunciar.

Correção simples: gravar o vetor junto com o estado, no mesmo arquivo atômico (`EstadoDuravel`), a cada evento, e carregá-lo na subida. Uma alternativa sem mudar o formato do arquivo é, na subida, ler a última linha do log de eventos (que já fica no volume `/dados`) e restaurar o vetor a partir dela, incrementando a posição da própria agência. Num sistema real, também se pode acrescentar um número de "incarnação" (época) que cresce a cada reinício, para que um vetor novo nunca seja confundido com um antigo.

**4. O token interno é um segredo compartilhado: qualquer agência (ou quem o descobrir) pode chamar qualquer rota interna de qualquer outra. Quais são os limites dessa proteção? O que seria mais robusto (ex.: TLS mútuo, rede privada)?**

Os limites são vários. (a) É um segredo **único**, igual para todas as agências: se uma agência for comprometida ou o segredo vazar (variável de ambiente visível em `docker inspect`, `.env`, logs, histórico do shell), o atacante passa a poder se passar por qualquer agência, e não há como saber quem fez cada chamada, pois o token não identifica o remetente. (b) A autenticação é só "quem tem o segredo entra": não há autorização por rota (qualquer agência pode chamar `/2pc/decidir`, não apenas o coordenador daquela transação), nem expiração ou rotação, e uma requisição capturada pode ser reenviada (replay). (c) O tráfego entre agências é HTTP sem criptografia, então o token viaja em texto puro e pode ser lido por quem enxergar a rede. (d) No nosso `docker-compose.yml` as portas 4000–4002 são publicadas no host, então as rotas internas ficam alcançáveis de fora da rede dos containers; só o token impede o acesso. Ele protege contra quem não o conhece, mas não contra quem já está "dentro".

O que seria mais robusto, em camadas: **rede privada** (as agências na rede interna do Docker, sem publicar as portas das rotas internas; só o necessário para o app, como `/bully/lider` e `/auth`, ficaria exposto, idealmente atrás de um gateway); **TLS mútuo (mTLS)**, em que cada agência tem seu próprio certificado e a identidade de quem chama é verificada criptograficamente e o tráfego fica cifrado; **credenciais por agência** com validade curta (por exemplo, JWT assinado pela agência de origem, com `iss` e `exp`) ou assinatura HMAC da requisição com carimbo de tempo, que evita replay; e guardar os segredos em um gerenciador (Docker secrets, AWS Secrets Manager) em vez de em variáveis de ambiente. Cada camada tem um custo de operação (emissão e renovação de certificados, gestão de chaves), que é o preço de ir além do segredo compartilhado.

## Parte B — O participante do 2PC

**Nota de implementação (Java):** `participante.js` → `ParticipanteService` (`preparar`, `decidir` e `resolverEmDuvida`, com a chave `txId:tipo` e `synchronized` no `ContaService` para que reserva, saque e decisão não se atropelem); `falhas.js` → `FalhasService` (`FALHA_2PC` + arquivo marcador em `/dados`; a queda é `Runtime.halt(1)`, uma queda abrupta que o `restart: on-failure` do Docker recupera); `protocoloController.js` → `ProtocoloController` (`POST /2pc/preparar`, `POST /2pc/decidir` com 409 para transação desconhecida, `GET /2pc/status/{txId}` e `GET /2pc/transacoes`). A correção do Bully da seção 6.4 (um líder anunciado com id menor que o meu não vale) já estava no código da Sprint 3, com o evento `COORDENADOR_IGNORADO`, e as mensagens do Bully já levam o `x-token-interno`. Um acréscimo ao roteiro: o participante só começa a perguntar ao coordenador depois de uma carência (`GRACA_DUVIDA_MS`, 15 s por padrão) desde o voto SIM. Sem ela, um participante que acabou de votar consultaria o coordenador antes de ele ter tido tempo de decidir e receberia uma resposta "ainda não decidiu" ou, no teste manual, abortaria uma transação que o coordenador nunca chegou a conhecer.

**Evidências:** `evidencias/sprint4/participante-commit.png` (voto SIM com `reservado` e `disponivel`, a decisão COMMIT enviada duas vezes e o saldo debitado uma única vez) e `evidencias/sprint4/participante-abort.png` (voto SIM, ABORT, reserva liberada e saldo inalterado). Commit: `feat(2pc): participante com reserva de fundos, idempotencia e resolucao de duvida`.

**1. Por que o participante grava a promessa em disco antes de responder SIM? Descreva o que poderia dar errado se gravasse depois.**

O voto SIM é uma promessa: "se você mandar COMMIT, eu garanto que aplico". O coordenador conta com ela para decidir, e a partir do momento em que recebe todos os SIM ele pode decidir COMMIT e comunicar a outros participantes, sem poder voltar atrás. Se o participante respondesse SIM e só depois gravasse, uma queda entre a resposta e a gravação o faria voltar sem lembrar de nada: sem o registro da participação e sem a reserva do valor. O coordenador, que já recebeu o SIM, decidiria COMMIT; o participante, ao reiniciar, não reconheceria a transação (a rota `/2pc/decidir` responde 409 "transação desconhecida") e o dinheiro, que não estava reservado, poderia até ter sido gasto por outra operação nesse intervalo. O resultado seria uma transferência aplicada em um lado só (por exemplo, o destino credita e a origem nunca debita), quebrando a atomicidade. Gravando antes, o pior caso é seguro: a queda ocorre depois de gravar e antes de responder (é o ponto `participante-apos-votar` da injeção de falhas); o coordenador não recebe o voto (e aborta por timeout), e o participante, ao voltar, encontra a transação PREPARADA no disco e resolve perguntando ao coordenador. O mesmo `estado.salvar()` grava juntos a reserva e o registro `PREPARADO`, de forma atômica.

**2. O que significa a operação ser idempotente aqui? Por que a rede torna isso obrigatório, e não opcional?**

Idempotente quer dizer que executar a mesma mensagem uma vez ou várias vezes produz o mesmo efeito final. Aqui, o `preparar` repetido para o mesmo `txId:tipo` devolve o voto já registrado, sem reservar o valor de novo; e o `decidir` repetido não aplica o COMMIT outra vez (só aplica o que está `PREPARADO`; o que já está `COMMITADO` ou `ABORTADO` é ignorado). No teste, mandar o COMMIT duas vezes debita o valor uma única vez. A rede torna isso obrigatório porque não existe entrega "exatamente uma vez": quando uma requisição dá timeout, o remetente não sabe se a mensagem se perdeu antes de chegar ou se chegou e só a resposta se perdeu, e por isso a repete. O coordenador que reinicia também reenvia as decisões pendentes (reentrega), e o participante em dúvida repete suas consultas. Sem idempotência, cada retransmissão debitaria o cliente de novo ou reservaria o valor duas vezes, e o protocolo teria que escolher entre perder mensagens (violando a vivacidade) ou duplicar dinheiro (violando a segurança).

**3. Por que o participante, depois de votar SIM, não pode decidir sozinho abortar (por exemplo, por timeout), mesmo que o coordenador esteja demorando?**

Porque, depois do SIM, ele não sabe qual foi a decisão: o coordenador pode já ter decidido COMMIT, e outros participantes podem já tê-lo aplicado. Se o participante abortasse por conta própria e a decisão real fosse COMMIT, ele liberaria a reserva e não aplicaria a operação, enquanto os outros aplicaram: um lado debitou e o outro não creditou (ou o contrário). Foi justamente a promessa do SIM que permitiu ao coordenador seguir adiante. Antes de votar, o participante é livre para dizer NAO ou abortar; depois, não é mais. O que ele pode fazer é continuar perguntando ao coordenador (`resolverEmDuvida`, que chama `GET /2pc/status/{txId}`), repetidamente, até obter COMMIT ou ABORT. Esse é o custo conhecido do 2PC: se o coordenador cair, os participantes em dúvida ficam **bloqueados**, com o valor reservado, até ele voltar. Registramos isso no log como `2PC_BLOQUEADA_AGUARDANDO_COORDENADOR`. Fica claro que a segurança (nunca divergir) foi escolhida em lugar da disponibilidade.

**4. Por que o débito reserva o valor na fase 1 em vez de simplesmente debitar? O que poderia acontecer com duas transferências simultâneas da mesma conta sem a reserva?**

Debitar na fase 1 seria uma decisão definitiva antes de se saber se a transação vai ser confirmada: se o outro participante votasse NAO, seria preciso desfazer o débito, e nesse intervalo o saldo mostrado ao cliente estaria errado e, se a agência caísse, o débito poderia ficar aplicado sem transação concluída. A reserva separa as duas coisas: o dinheiro continua no `saldo` (nada foi movido), mas fica fora do `disponivel` (`saldo - reservado`), então ninguém mais pode gastá-lo; o COMMIT converte a reserva em débito, e o ABORT apenas a libera, sem mexer no saldo. Sem a reserva, duas transferências simultâneas de R$ 100 de uma conta com R$ 150 passariam ambas na verificação do saldo na fase 1 (cada uma vê R$ 150) e ambas votariam SIM. As duas seriam confirmadas, e a conta ficaria com saldo de -R$ 50, ou uma delas falharia depois de o outro lado já ter creditado. Com a reserva, a primeira reserva R$ 100 e o `disponivel` cai para R$ 50, então a segunda vota NAO (saldo insuficiente) e aborta, e nenhum dinheiro é criado nem perdido.

## Parte C — O coordenador, a recuperação e a nova transferência

**Nota de implementação (Java):** `coordenador.js` → `CoordenadorService` (`coordenar`, votos e entregas em paralelo com `CompletableFuture`, `reentregarPendentes` a cada 3 s, `recuperar` em `@PostConstruct` e `statusDe`); `clienteInterno.js` → `ClienteInterno` (HTTP com o `x-token-interno`); `transferenciasController.js` → `TransferenciasController` (`POST /transferencias` público, com JWT, e `POST /2pc/coordenar`, interna). O estado de cada coordenação é gravado em `EstadoDuravel` (mesmo arquivo atômico das contas) e todas as chaves são criadas de saída, só trocando o valor depois, para a gravação poder ocorrer enquanto a reentrega atualiza a confirmação de um participante. A rota `GET /2pc/status/{txId}` passou a delegar a `statusDe`: devolve `ABORT` para transação desconhecida (aborto presumido), a decisão quando existe e `EM_ANDAMENTO` enquanto o coordenador ainda não decidiu. A resposta ao cliente ganhou o campo `mensagem`, além de `txId`, `resultado`, `motivos` e `pendentesDeConfirmacao`, para o app Flutter continuar a exibir um texto. O `TransferenciaService` da Sprint 2 (débito local + publicação no RabbitMQ) deixou de ser usado por `POST /transferencias`; o consumidor da fila e a DLQ continuam no código, mas a transferência não passa mais por eles.

**Evidências:** `evidencias/sprint4/2pc-commit.png` (transferência pela rota pública em uma agência que não é a líder: `resultado: COMMIT`, débito e crédito aplicados, com os logs das agências) e `evidencias/sprint4/2pc-abort.png` (transferência de R$ 99.999, maior que o saldo: `HTTP 422`, `2PC_VOTO_NAO` da agência 0 com o motivo "Saldo insuficiente.", `2PC_DECISAO_ABORT`, `ABORT_APLICADO` na agência 1 e `2PC_CONCLUIDA`; saldos iguais antes e depois, soma 1400 e reservado 0). Commit: `feat(2pc): coordenador com decisao duravel, reentrega e aborto presumido`.

**1. O coordenador grava a decisão em disco antes de comunicá-la aos participantes. Por quê? O que poderia acontecer se a ordem fosse inversa e ele caísse entre as duas etapas?**

A decisão é o ponto sem volta da transação, e ela precisa sobreviver a uma queda do coordenador, porque os participantes que votaram SIM só podem esperá-la. Gravando antes de comunicar, qualquer queda posterior deixa o coordenador sabendo, ao voltar, o que decidiu (`DECIDIDA` com `COMMIT` ou `ABORT` no disco), e a reentrega continua de onde parou. Se a ordem fosse inversa (comunicar e depois gravar) e ele caísse no meio, a decisão já teria saído para alguns participantes mas não estaria em nenhum lugar. Exemplo: o coordenador decide COMMIT e envia à agência A, que aplica o débito; cai antes de enviar à B e antes de gravar. Ao voltar, a transação aparece como `PREPARANDO` (a decisão nunca foi registrada), e o aborto presumido a trata como ABORT: a B recebe ABORT e libera a reserva, enquanto a A já debitou de forma definitiva. Resultado: dinheiro debitado e nunca creditado, uma violação da atomicidade que o protocolo existe para evitar. A ordem correta (decidir, gravar e só depois comunicar) é o que torna a recuperação possível, e é por isso que o `falhar("coordenador-apos-decidir")` fica depois do `salvar()`.

**2. Explique por que o aborto presumido é seguro para transações que ficaram na fase 1, mas não seria seguro presumir COMMIT para elas.**

O coordenador só envia COMMIT depois de gravar a decisão COMMIT em disco. Logo, se ao voltar ele não encontra nenhuma decisão para uma transação (ela está em `PREPARANDO`), então nenhum participante pode ter recebido COMMIT, e portanto ninguém aplicou nada: os que votaram SIM têm só uma reserva (que o ABORT libera) e os demais não têm nada. Abortar, portanto, não contradiz nada que já tenha acontecido. O mesmo vale para o participante em dúvida que pergunta sobre uma transação que o coordenador desconhece: a resposta ABORT é consistente. Presumir COMMIT seria inseguro porque a ausência de decisão não prova que todos votaram SIM. Algum participante pode ter votado NAO (e já abortado de verdade, sem reserva alguma), pode ter dado timeout ou nunca ter sido consultado, ou ter perdido a sua promessa. Forçar COMMIT sobre uma transação em que alguém não se comprometeu aplicaria a operação em um lado só (por exemplo, creditaria o destino sem a origem ter reservado ou conseguido debitar) e quebraria a regra de que COMMIT exige o SIM de todos.

**3. A mesma agência pode ser coordenadora e participante da mesma transação (ex.: a líder é a agência 2 e a conta de destino está nela). Isso causa algum problema para o protocolo? Como o código lida com isso?**

Não causa problema de correção, porque o coordenador e o participante são dois papéis independentes que só conversam por mensagens. No código, o `CoordenadorService` fala com todos os participantes, inclusive com a própria agência, pelas mesmas rotas HTTP `/2pc/preparar` e `/2pc/decidir` (usando a URL da própria agência), e o `ParticipanteService` não sabe se quem chama é ele mesmo. O estado também é separado: `coordenacoes` e `participacoes` no `EstadoDuravel`. A chave de participação inclui o tipo (`txId:tipo`), de modo que, se origem e destino estão na mesma agência, ela participa duas vezes da mesma transação (`DEBITO` e `CREDITO`) sem que uma sobrescreva a outra. Também não há deadlock: o coordenador não segura nenhum lock enquanto espera a resposta HTTP, e o participante só toma o lock do `ContaService` dentro de `preparar` e `decidir`, em outra thread de requisição. O que muda é o efeito de uma queda: se essa agência cai, ela perde os dois papéis ao mesmo tempo (falha correlacionada). Na recuperação, o coordenador aborta as transações que estavam na fase 1 e o participante em dúvida pergunta a si mesmo (`/2pc/status`) e recebe a decisão ou o aborto presumido, então o resultado é o mesmo do caso em que são agências diferentes.

**4. Compare com o Sprint 2 (debita e depois publica no RabbitMQ). Que garantia o 2PC dá e a abordagem anterior não dava? Que custo o 2PC introduz (latência, disponibilidade)?**

Na Sprint 2, a origem debitava na hora e publicava uma mensagem para o destino creditar depois. Não havia atomicidade: se a conta de destino não existia, a mensagem ia para a dead-letter queue e o débito continuava aplicado (o dinheiro sumia, que é exatamente o caso do `idDestino = 99`); se o RabbitMQ estava fora do ar na publicação, também ficava um débito sem crédito. A resposta 200 só significava "a mensagem foi publicada". O 2PC dá a garantia de tudo ou nada: ou o débito e o crédito são ambos aplicados (COMMIT), ou nenhum é (ABORT), e a decisão sobrevive a quedas porque é gravada em disco antes de ser comunicada. Com a reserva, ainda evita que duas transferências gastem o mesmo saldo. O cliente recebe um resultado definitivo (200 com COMMIT, 422 com ABORT e os motivos). O custo é de latência, porque são duas rodadas de mensagens (preparar e decidir) com gravações em disco com fsync em cada lado, em vez de uma única publicação; e de disponibilidade: o 2PC é bloqueante. Se o coordenador cai depois de os participantes votarem SIM, eles ficam em dúvida, com o valor reservado, até ele voltar. Se um participante está fora do ar, a votação dá timeout e a transferência é abortada, em vez de ficar na fila esperando como no RabbitMQ. A líder do Bully vira um ponto central por onde passam todas as transferências, e a vazão cai porque cada transação envolve locks e disco.

## Parte D — Testes de falha

**Método.** O invariante verificado em todos os cenários é: (1) a soma dos saldos nunca muda (dinheiro não é criado nem destruído) e (2) depois que tudo se acalma, nenhuma reserva fica presa (`reservado = 0`). Foram usadas duas contas de teste, a **30** (agência 0, origem) e a **31** (agência 1, destino), com saldos iniciais de 800 e 600 (soma **1400**). A cada cenário foram executadas, no PowerShell, funções auxiliares que consultam as duas contas (`Estado`, com soma dos saldos e total reservado), fazem a transferência pela rota pública (`Transferir`), tentam um saque (`Sacar`) e filtram os logs (`Logs`, linhas `FALHA INJETADA` e `2PC_`). As falhas são ativadas por `FALHA_2PC_<id>` no `docker-compose.yml`; cada ponto dispara uma única vez, por causa do arquivo marcador `/dados/falha-<id>-<ponto>.consumida` no volume, e a queda é `Runtime.halt(1)`, que o `restart: on-failure` do Docker recupera sozinho. O coordenador era sempre a agência 2 (líder do Bully); as transferências entravam pela agência 0 (que não é a líder) e eram encaminhadas.

**Evidências:** `evidencias/sprint4/falha-participante.png` (cenário 2), `evidencias/sprint4/falha-coordenador.png` (cenário 3) e `evidencias/sprint4/bloqueio.png` (cenário 5). Os trechos de log abaixo vêm da primeira execução de cada cenário; os prints foram tirados em uma repetição, por isso os `txId` diferem. Commit: `test(2pc): cenarios de falha de participante e coordenador, e bloqueio`.

### Cenário 1 — participante fora do ar na fase 1

**O que fiz:** `docker compose stop agencia-1` e uma transferência de R$ 100 da conta 30 para a 31 (que está na agência 1). **Esperado:** ABORT por timeout, sem débito aplicado. **Observado:** o cliente recebeu `HTTP 422`; o coordenador registrou o timeout do voto da agência 1, decidiu ABORT e passou a reenviar o ABORT a cada 3 s até a agência 1 voltar:

```
agencia-2  [Vetor [31, 19, 52]] 2PC_VOTO_TIMEOUT {agencia=1, txId=fc1fef52-e5b6-47d8-85cd-449e4c64776e}
agencia-2  [Vetor [31, 19, 53]] 2PC_DECISAO_ABORT {txId=fc1fef52-e5b6-47d8-85cd-449e4c64776e}
agencia-2  [Vetor [31, 19, 54]] 2PC_DECISAO_ENVIADA {decisao=ABORT, para=1, ...}   (repetida enquanto a agência 1 estava parada)
agencia-2  [Vetor [34, 21, 69]] 2PC_CONCLUIDA {decisao=ABORT, txId=fc1fef52-e5b6-47d8-85cd-449e4c64776e}
```

Com a agência 1 parada, a conta 30 estava com `saldo=800, reservado=0` (a reserva do débito foi liberada pelo ABORT entregue à agência 0). Depois do `start`, a agência 1 recebeu o ABORT (de uma transação que nunca conheceu, o que é aceito sem efeito) e o coordenador registrou `2PC_CONCLUIDA`. **Invariante:** soma 1400, reservas 0. ✔

### Cenário 2 — participante cai depois de votar (`participante-apos-votar`)

**O que fiz:** `FALHA_2PC_1=participante-apos-votar`, recriei a agência 1 e transferi R$ 100 de 30 para 31. **Esperado:** o coordenador não recebe o voto, conta NAO e decide ABORT; o participante, ao voltar, está em dúvida e descobre o ABORT. **Observado:**

```
agencia-1  [Vetor [34, 24, 77]] 2PC_VOTO_SIM {txId=18453174-c677-4fcc-ab0c-a8abf0b276e5, operacao={tipo=CREDITO, idConta=31, valor=100.0}}
agencia-1  [FALHA INJETADA] participante-apos-votar: derrubando a agencia 1 agora
agencia-2  [Vetor [39, 21, 79]] 2PC_VOTO_TIMEOUT {agencia=1, txId=18453174-...}
agencia-2  [Vetor [39, 21, 80]] 2PC_DECISAO_ABORT {txId=18453174-...}
agencia-2  [Vetor [39, 21, 81]] 2PC_DECISAO_ENVIADA {decisao=ABORT, para=0, ...}
agencia-2  [Vetor [42, 21, 84]] 2PC_DECISAO_ENVIADA {decisao=ABORT, para=1, ...}   (reentregas enquanto a agência 1 reiniciava)
agencia-1  [Vetor [42, 23, 85]] 2PC_ABORT_APLICADO {tipo=CREDITO, valor=100.0, txId=18453174-...}
agencia-2  [Vetor [42, 25, 92]] 2PC_CONCLUIDA {decisao=ABORT, txId=18453174-...}
```

O cliente recebeu `HTTP 422`. O Docker reiniciou a agência 1 sozinho, ela carregou a participação `PREPARADO` do disco e recebeu o ABORT. **Desvio em relação ao roteiro:** o `2PC_RESOLVIDA_POR_CONSULTA` **não** apareceu nesta execução; o ABORT chegou pela **reentrega do coordenador** (que insiste a cada 3 s) antes de a própria agência 1 perguntar. É uma corrida entre dois caminhos que levam ao mesmo resultado; o caminho por consulta foi observado no cenário 5. **Invariante:** soma 1400, reservas 0. ✔

### Cenário 3 — coordenador cai antes de decidir (`coordenador-antes-de-decidir`)

**O que fiz:** `FALHA_2PC_2=coordenador-antes-de-decidir`, recriei a agência 2 (líder, confirmado por `GET /bully/lider`) e transferi R$ 100. **Esperado:** participantes em dúvida com o dinheiro reservado; na volta, a líder faz o aborto presumido e os participantes liberam as reservas. **Observado:** o cliente recebeu `HTTP 503`; cinco segundos depois, a conta 30 estava com `saldo=800, reservado=100, disponivel=700` (soma ainda 1400). Logs:

```
agencia-2  [Vetor [0, 0, 5]] 2PC_INICIO {txId=8a2f31cb-6c13-4792-b338-00549bc740cf, valor=100.0, idDestino=31, idOrigem=30}
agencia-2  [Vetor [0, 0, 6]] 2PC_PREPARAR_ENVIADO {operacao={tipo=DEBITO, idConta=30, ...}, para=0}
agencia-2  [Vetor [0, 0, 7]] 2PC_PREPARAR_ENVIADO {operacao={tipo=CREDITO, idConta=31, ...}, para=1}
agencia-2  [FALHA INJETADA] coordenador-antes-de-decidir: derrubando a agencia 2 agora
agencia-2  [Vetor [0, 0, 1]] 2PC_ABORTO_PRESUMIDO {txId=8a2f31cb-...}          (já na nova execução, ao subir)
agencia-2  [Vetor [0, 0, 6]] 2PC_DECISAO_ENVIADA {decisao=ABORT, para=0, ...}
agencia-2  [Vetor [0, 0, 7]] 2PC_DECISAO_ENVIADA {decisao=ABORT, para=1, ...}
agencia-0  [Vetor [52, 31, 97]] 2PC_ABORT_APLICADO {tipo=DEBITO, valor=100.0, txId=8a2f31cb-...}
agencia-1  [Vetor [42, 39, 97]] 2PC_ABORT_APLICADO {valor=100.0, tipo=CREDITO, txId=8a2f31cb-...}
agencia-2  [Vetor [53, 40, 100]] 2PC_CONCLUIDA {txId=8a2f31cb-..., decisao=ABORT}
```

Depois da recuperação, saldos 800/600, `reservado=0`. **Observação:** o Docker reiniciou a agência 2 em poucos segundos, então o coordenador voltou antes de os participantes esgotarem a carência de 15 s e o bloqueio nem chegou a ser registrado; ele só aparece quando o coordenador não volta (cenário 5). **Invariante:** soma 1400, reservas 0. ✔

### Cenário 4 — coordenador cai depois de decidir COMMIT (`coordenador-apos-decidir`)

**O que fiz:** `FALHA_2PC_2=coordenador-apos-decidir` e uma transferência de R$ 100. **Esperado:** a decisão COMMIT já estava gravada, então, ao reiniciar, o coordenador a entrega e a transferência se completa, mesmo com o cliente tendo recebido erro. **Observado:** o cliente recebeu `HTTP 503`, e mesmo assim as contas passaram de 800/600 para **700/700**:

```
agencia-2  [Vetor [58, 50, 100]] 2PC_DECISAO_COMMIT {txId=066313a9-bbfd-4578-b26b-9393b452ff06}
agencia-2  [FALHA INJETADA] coordenador-apos-decidir: derrubando a agencia 2 agora
agencia-2  [Vetor [0, 0, 5]] 2PC_DECISAO_ENVIADA {decisao=COMMIT, para=0, ...}      (nova execução: reentrega)
agencia-2  [Vetor [0, 0, 6]] 2PC_DECISAO_ENVIADA {decisao=COMMIT, para=1, ...}
agencia-0  [Vetor [66, 55, 97]] 2PC_COMMIT_APLICADO {tipo=DEBITO, valor=100.0, txId=066313a9-...}
agencia-2  [Vetor [67, 60, 100]] 2PC_CONCLUIDA {decisao=COMMIT, txId=066313a9-...}
```

A decisão foi lida do disco na subida (`recuperar` só mexe em transações `PREPARANDO`; a `DECIDIDA` segue para a reentrega). **Invariante:** soma 1400 (o valor só mudou de conta), reservas 0. ✔ O que o cliente viu (erro, mas a transferência aconteceu) é tratado na Pergunta 3.

### Cenário 5 — o bloqueio do 2PC

**O que fiz:** repeti o cenário 3 e, logo após o 503, executei `docker compose stop agencia-2` para o coordenador não voltar; esperei 35 s e observei as duas agências participantes; depois executei `docker compose start agencia-2`. **Esperado:** `2PC_BLOQUEADA_AGUARDANDO_COORDENADOR` nas participantes, `reservado > 0` e um saque do valor reservado recusado; ao voltar, o bloqueio termina. **Observado:** durante o bloqueio, a conta 30 ficou com `reservado=100,0` e `disponivel=600,0`, e o saque do saldo inteiro foi recusado (`HTTP 400`, "Saldo insuficiente."), pois R$ 100 desse saldo estavam em dúvida (veja `bloqueio.png`). Quando o coordenador voltou, os logs foram:

```
agencia-2  [FALHA INJETADA] coordenador-antes-de-decidir: derrubando a agencia 2 agora
agencia-2  [Vetor [0, 0, 1]] 2PC_ABORTO_PRESUMIDO {txId=38e6cdb7-9495-4fff-adf7-9946a6ce0c81}
agencia-2  [Vetor [0, 0, 6]] 2PC_DECISAO_ENVIADA {para=0, decisao=ABORT, txId=38e6cdb7-...}
agencia-2  [Vetor [0, 0, 7]] 2PC_DECISAO_ENVIADA {para=1, decisao=ABORT, txId=38e6cdb7-...}
agencia-2  [Vetor [53, 62, 50]] 2PC_CONCLUIDA {txId=38e6cdb7-..., decisao=ABORT}
agencia-0  [Vetor [40, 43, 47]] 2PC_VOTO_SIM {operacao={tipo=DEBITO, idConta=30, valor=100.0}, txId=38e6cdb7-...}
agencia-0  [Vetor [47, 54, 47]] 2PC_BLOQUEADA_AGUARDANDO_COORDENADOR {txId=38e6cdb7-..., coordenador=2}
agencia-0  [Vetor [48, 54, 47]] 2PC_RESOLVIDA_POR_CONSULTA {decisao=ABORT, txId=38e6cdb7-...}
agencia-0  [Vetor [49, 54, 47]] 2PC_ABORT_APLICADO {valor=100.0, tipo=DEBITO, txId=38e6cdb7-...}
```

Este é o caminho que o cenário 2 não mostrou: a agência 0 registra o bloqueio (uma vez, com a carência de 15 s já vencida), pergunta ao coordenador assim que ele responde, recebe ABORT (aborto presumido) e libera a reserva. Depois: contas 700/700, `reservado=0`, soma 1400. **Invariante:** soma 1400, reservas 0. ✔ O dinheiro nunca foi criado nem perdido, mas ficou **indisponível** durante o bloqueio: é o defeito fundamental do 2PC.

### Diferenças em relação ao roteiro (documentadas)

1. **`2PC_RESOLVIDA_POR_CONSULTA` nos cenários 2 e 3:** não apareceu; o ABORT chegou antes pela reentrega do coordenador (reenvio a cada 3 s). Os dois caminhos coexistem de propósito e o primeiro que chega vence; o segundo foi observado no cenário 5.
2. **Saque recusado:** no nosso código o `SaldoInsuficienteException` responde `HTTP 400` (herança do Sprint 1), e não 422 como no roteiro.
3. **Reinício rápido:** com `restart: on-failure`, o Docker reinicia uma agência derrubada em segundos; por isso o bloqueio do coordenador só é visível parando-o (`docker compose stop`).
4. **Carência de 15 s (`GRACA_DUVIDA_MS`):** acréscimo nosso; o participante só começa a perguntar ao coordenador depois desse prazo desde o voto, para não atropelar um coordenador que ainda está no fluxo normal.

### Perguntas — Parte D

**1. No cenário 2, o coordenador decidiu ABORT por timeout, mas o participante tinha votado SIM em disco. Por que isso não gera inconsistência? Quem "vence" e como o participante fica sabendo?**

Votar SIM não é decidir: é uma promessa condicional ("aplico se você mandar COMMIT"). Quem decide é só o coordenador, e a decisão dele é a única que vale. Quando o voto não chegou, o coordenador o contou como NAO e decidiu ABORT, gravando essa decisão em disco antes de comunicá-la. ABORT é sempre seguro nessa situação, porque ninguém aplicou nada (as únicas marcas são reservas, que o ABORT desfaz), então o que a agência 1 gravou ao votar SIM (uma participação `PREPARADO`) nunca se transforma em operação aplicada, a menos que chegue um COMMIT, que nunca foi decidido. Quem "vence" é, portanto, o coordenador. O participante fica sabendo de duas formas, ambas implementadas: (a) o coordenador reenvia a decisão a cada 3 s até receber a confirmação (foi o que aconteceu no cenário 2) e (b) o participante em dúvida, depois da carência, pergunta `GET /2pc/status/{txId}` e recebe a decisão ou, se o coordenador desconhece a transação, o ABORT presumido (foi o que aconteceu no cenário 5). Como `decidir` é idempotente, não importa qual caminho chegue primeiro.

**2. No cenário 5, o dinheiro fica preso enquanto o coordenador está fora. Isso é uma falha de segurança (safety) ou de disponibilidade (liveness) do protocolo? Justifique.**

É uma falha de **vivacidade (liveness/disponibilidade)**, e não de segurança. Segurança é "nada de ruim acontece": nenhuma agência aplicou algo sem a decisão, e o invariante da soma dos saldos se manteve em todos os cenários (1400, sem dinheiro criado nem destruído; a reserva é um bloqueio, não uma perda). O que falhou foi o progresso: enquanto o coordenador está fora, os participantes que votaram SIM não podem decidir sozinhos (se abortassem e a decisão real fosse COMMIT, divergiriam), então ficam esperando, com R$ 100 indisponíveis na conta 30, até o coordenador voltar. O 2PC foi desenhado para preferir a segurança à vivacidade: é um protocolo **bloqueante**. Para não bloquear, seriam necessários um protocolo com consenso (Paxos Commit, Raft) ou o 3PC, que têm custo e premissas adicionais.

**3. No cenário 4, o cliente recebeu um erro, mas a transferência se completou depois. Isso é aceitável para um banco? O que a API poderia oferecer para que o cliente descubra o resultado real?**

Em um banco isso é inaceitável como está, porque o erro 503 convida o cliente a repetir a operação, e a repetição criaria uma **segunda** transferência (débito em dobro). A transferência em si está correta (a decisão estava gravada e foi cumprida); o que está errado é a informação que o cliente recebeu. A API deveria oferecer: (a) uma **chave de idempotência** informada pelo cliente (por exemplo, um `txId` gerado por ele ou um cabeçalho `Idempotency-Key`), de modo que repetir o mesmo pedido devolva o resultado da transação já existente em vez de criar outra (hoje o `txId` nasce dentro do coordenador e o cliente nunca o recebe em caso de erro); (b) um **comprovante consultável** por `txId` (por exemplo `GET /transferencias/{txId}`, que devolve `COMMIT`, `ABORT` ou `EM_ANDAMENTO`), que é o que a Parte F propõe; e (c) uma resposta de erro que diga a verdade: "resultado desconhecido, consulte o comprovante antes de repetir", em vez de "nada foi aplicado".

**4. Se a líder cair e o Bully eleger outra agência, quem resolve as transações em andamento da líder antiga? O código deste roteiro cobre esse caso? Explique o que acontece e o que faltaria.**

Ninguém resolve: o código **não cobre** esse caso. O estado da coordenação (`coordenacoes`, com a decisão) fica só no disco da líder antiga, e cada participação guarda o id do coordenador original (`coordenador=2`); portanto os participantes em dúvida continuam perguntando à agência 2, e não à nova líder, que não conhece essas transações (se ela fosse consultada, responderia ABORT por aborto presumido, o que seria **errado** para uma transação que já tinha COMMIT gravado na líder antiga). O resultado é o do cenário 5: as transações ficam bloqueadas até a líder antiga voltar e se recuperar. Em nossos testes ela volta em segundos, porque o Docker a reinicia com o mesmo volume, mas se o disco dela se perdesse as transações ficariam bloqueadas para sempre. O que faltaria: (a) **replicar o log de decisões** do coordenador (para as outras agências ou em um armazenamento compartilhado), para a nova líder poder assumir, concluir os COMMIT e abortar o resto; (b) um **protocolo de terminação cooperativa**, em que os participantes perguntam uns aos outros (se algum soube da decisão ou votou NAO, todos resolvem), embora ele ainda bloqueie quando todos estão apenas "preparados"; ou (c) um protocolo de consenso (Paxos Commit) ou o 3PC, que evitam o bloqueio com premissas mais fortes sobre a rede.

## Parte E — Observabilidade das transações

**Implementação.** O roteiro pede um script `transacoes.js` que consulta as três agências e mostra o estado de cada transação. Como o projeto é Java e o ambiente de execução é o PowerShell, o script foi escrito como `agencia/transacoes.ps1` (tradução direta do `transacoes.js` do roteiro; faz o mesmo e usa o mesmo nome de evidência, `transacoes-js.png`). Ele chama `GET /2pc/transacoes` em cada agência (porta base 4000, cabeçalho `x-token-interno` lido do `.env`, sem imprimir o token) e mostra, por agência: as coordenações (`txId`, estado e decisão), as participações (tipo, conta, valor e estado), os totais e o vetor atual. As opções `-Ultimas N` e `-Pendentes` limitam a saída às últimas N transações ou apenas às que ainda não terminaram. Para isso o endpoint passou a devolver listas (`coordenacoes`, `participacoes`) e o vetor da agência, e cada coordenação ganhou o campo `criadaEm`, usado para ordenar. Commit: `feat(observabilidade): script de estado das transacoes 2pc`.

**Evidências:** `evidencias/sprint4/transacoes-js.png` (tarefa 1) e `evidencias/sprint4/transacoes-bloqueio.png` (tarefa 2).

### Tarefa 1 — depois de uma transferência bem-sucedida

**O que fiz:** transferi R$ 50 da conta 30 para a 31 e executei `transacoes.ps1 -Ultimas 4`. **Esperado:** a mesma transação aparece como COMMIT em todas as agências. **Observado:** a transferência `68b5e6e9-...` voltou `COMMIT` com `pendentesDeConfirmacao` vazio, e o script mostrou:

```
=== Agencia 0 ===  [participante] 68b5e6e9  DEBITO  conta 30 valor 50,0  estado=COMMITADO
=== Agencia 1 ===  [participante] 68b5e6e9  CREDITO conta 31 valor 50,0  estado=COMMITADO
=== Agencia 2 ===  [coordenador]  68b5e6e9  estado=CONCLUIDA  decisao=COMMIT
```

Na mesma tela aparecem as transações dos cenários da Parte D: as três de R$ 100 com `estado=ABORTADO` nas agências 0 e 1, e a coordenação `9ef20764` e a `489c5776` com `decisao=ABORT`. As três agências concordam sobre o resultado de cada transação, e o `txId` abreviado permite acompanhar a mesma transação nas três colunas. A agência 2 só aparece como coordenadora (0 participações) e as agências 0 e 1 só como participantes (0 coordenações), o que confirma que a líder do Bully é quem coordena.

### Tarefa 2 — durante o bloqueio

**O que fiz:** repeti o cenário 5 (`FALHA_2PC_2=coordenador-antes-de-decidir`, transferência de R$ 50, `docker compose stop agencia-2`) e executei `transacoes.ps1 -Pendentes` com o coordenador parado. **Esperado:** os participantes aparecem presos em `PREPARADO`. **Observado:** o cliente recebeu `HTTP 503` (a líder caiu no meio da coordenação) e o script mostrou:

```
=== Agencia 0 ===  [participante] c4a6e9f4  DEBITO  conta 30 valor 50,0  estado=PREPARADO   | vetor [24, 33, 22]
=== Agencia 1 ===  [participante] c4a6e9f4  CREDITO conta 31 valor 50,0  estado=PREPARADO   | vetor [20, 35, 22]
=== Agencia 2 ===  fora do ar
```

É exatamente o bloqueio do 2PC: as duas agências prometeram (SIM) e não podem decidir sozinhas, então a reserva continua presa e só a coordenadora pode liberá-la. O script mostra o problema de forma direta: duas linhas `PREPARADO` com o mesmo `txId` e a agência 2 `fora do ar`. Depois de `docker compose start agencia-2` e 80 s de espera, `-Pendentes` mostrou `(nenhuma transacao pendente)` nas três agências: a coordenadora voltou, e pelo desenho do protocolo ela trata a coordenação que ficou sem decisão com aborto presumido e os participantes passam a receber o ABORT (o script só confirma o resultado final: nada ficou pendente e não foi preciso intervir).

**Observação sobre os vetores.** Durante o bloqueio, a terceira componente dos vetores das agências 0 e 1 ficou parada em 22, enquanto as suas próprias componentes continuaram crescendo (agência 0: 24 → 31; agência 1: 35 → 45). Ou seja, elas não receberam nenhum evento novo da agência 2 enquanto ela esteve parada, o que é coerente com o que o script mostra.

### Pergunta 1 — Por quanto tempo o estado de uma transação deve ser mantido? Qual deve ser a política de limpeza?

Depende do papel e do resultado. No **coordenador**, a coordenação com decisão **COMMIT** deve ser mantida **até todos os participantes confirmarem** a entrega (é o que o `reentregarPendentes` usa para continuar reenviando); depois disso o registro pode ser arquivado ou removido. Como o protocolo usa **aborto presumido**, o registro de uma decisão **ABORT** pode ser esquecido logo depois da confirmação, porque qualquer participante que perguntar por uma transação desconhecida recebe ABORT, que é a resposta correta. No **participante**, o registro `PREPARADO` nunca pode ser apagado (é a promessa durável) e só vira `COMMITADO` ou `ABORTADO` quando a decisão chega. Depois disso o registro só é necessário para manter as operações **idempotentes**: um `decidir` repetido, ou um `preparar` atrasado de uma transação já abortada (que precisa ser respondido NAO e não pode reservar saldo novamente). Por isso a política segura é manter o resultado por uma **janela maior que o maior atraso possível de mensagem** (timeouts, reentregas e a graça de dúvida somados, com uma folga), e depois removê-lo ou movê-lo para um histórico. Há uma ressalva importante: um `preparar` extremamente atrasado que chegasse depois de o registro ter sido apagado criaria uma nova reserva que ninguém jamais decidiria; para evitar isso o participante deve rejeitar `preparar` de transações velhas (por exemplo, usando `criadaEm` ou um número de época) em vez de depender só da existência do registro. Hoje o nosso código **não limpa nada**: o arquivo de estado só cresce (o script já mostra 16 participações na agência 0 depois de alguns testes). Além disso, se um comprovante consultável por `txId` for oferecido (Parte F), o histórico de resultados precisa ser guardado separadamente do estado operacional do protocolo, com uma política de retenção própria.

### Pergunta 2 — Por que mostrar o vetor de relógios e não apenas a hora (timestamp) de cada evento? O que o vetor mostra que a hora não mostra?

A hora de relógio de parede não serve para ordenar eventos entre máquinas, porque os relógios de cada agência não estão sincronizados (diferença de milissegundos ou mais), e dois eventos de agências diferentes com horas próximas podem ser ordenados errado. O **relógio vetorial** captura a relação de **causalidade** (aconteceu-antes): se o vetor de um evento é menor ou igual ao de outro em todas as componentes, o primeiro pode ter causado o segundo; se nenhum é menor que o outro, os eventos são **concorrentes**, algo que um timestamp nunca consegue dizer, pois sempre impõe uma ordem total. Na nossa tela isso aparece: durante o bloqueio, os vetores `[24, 33, 22]` e `[20, 35, 22]` são incomparáveis (cada agência avançou por conta própria) e a terceira componente parada em 22 mostra que ninguém soube nada novo da agência 2. A hora não mostraria isso. As limitações são: o vetor tem uma componente por agência (cresce com o número de nós), dá só uma ordem **parcial** e, no nosso código, **não é persistido**: depois que uma agência é reiniciada o relógio dela volta a contar de zero (nos logs da Parte D, o coordenador estava em `[58, 50, 100]` antes de cair e voltou em `[0, 0, 1]`), o que quebra a causalidade entre os eventos de antes e de depois do reinício. Para uso real, o vetor deveria ser gravado junto com o estado, como foi feito com as reservas. (Observação posterior: nas execuções da funcionalidade adicional da Sprint 4, o componente próprio da agência 2 voltou ao valor de antes da queda, 66, logo depois de receber as respostas dos participantes, porque as outras agências guardam o último valor que viram dela e o `max` do merge o restaura; ou seja, o prejuízo fica restrito aos eventos entre o reinício e a primeira mensagem recebida, mas continua existindo.)

## Parte F — Nuvem local com LocalStack (containers + serverless)

**Implementação.** O roteiro traz exemplos em Node.js; como as agências deste projeto são em Java, o equivalente de `eventosNuvem.js` é a classe `EventosNuvem.java`, chamada por `CoordenadorService` logo depois de gravar a decisão (`nuvem.publicarDecisao(coord)`), antes do ponto de falha `coordenador-apos-decidir`. A publicação é **assíncrona**, com timeout de 2 s, e só fica ativa se `SNS_TOPIC_ARN` estiver definido; ela registra `NUVEM_EVENTO_PUBLICADO` ou `NUVEM_PUBLICACAO_FALHOU` (com o nome da exceção) no log de eventos e nunca lança exceção para o 2PC. **Desvio:** para não acrescentar dependências ao `pom.xml`, a classe chama a API HTTP do SNS (`Action=Publish`) com `java.net.http`, sem assinatura; o LocalStack aceita, mas a AWS real exigiria o SDK, que assina as requisições (SigV4). As funções serverless são as duas em Node.js 20: `serverless/gerar-comprovante/index.mjs` (código do roteiro: grava o JSON no S3 e o índice no DynamoDB, com idempotência e `batchItemFailures`) e `serverless/consultar-comprovante/index.mjs` (escrita por mim): recebe `GET /comprovantes/{txId}` do API Gateway, valida o formato do `txId` (400 se for inválido), lê o índice no DynamoDB e o comprovante completo no S3, e devolve 404 se não existir. O `localstack/init.sh` do roteiro foi estendido com a segunda função e o API Gateway (recurso `/comprovantes/{txId}`, integração `AWS_PROXY`, estágio `dev`). O `.env` guarda `LOCALSTACK_AUTH_TOKEN` e `SNS_TOPIC_ARN` (não versionado); o `.env.example` mostra o modelo sem valores. Um `.gitattributes` fixa o fim de linha LF dos `.sh`, porque um CRLF quebraria o script dentro do container. Commit: `feat(nuvem): localstack com sns, sqs, lambda, s3 e dynamodb`.

**Evidências:** `evidencias/sprint4/localstack-saude.png`, `comprovante-s3-dynamo.png`, `api-comprovante.png` e `nuvem-fora-do-ar.png`.

### Saúde do LocalStack

`Invoke-RestMethod http://localhost:4566/_localstack/health` respondeu com `edition: pro`, `version: 2026.11.2`, `persistence=disabled` e os serviços `sns`, `sqs`, `lambda`, `s3`, `dynamodb` e `apigateway` como `available`. O `persistence=disabled` importa para a pergunta 3 e para o teste da nuvem fora do ar: o LocalStack não guarda estado entre reinícios, por isso o `init.sh` precisa rodar de novo a cada subida.

### Comprovantes de COMMIT e de ABORT

**O que fiz:** com tudo no ar e o `init.sh` executado, transferi R$ 50 da conta 30 para a 31 e depois R$ 99.999 (maior que o saldo). **Esperado:** um comprovante `COMMIT` e outro `ABORT`. **Observado:** a primeira voltou `COMMIT` (`txId 27ff404f-...`) e a segunda `HTTP 422` (`txId 1b9cf2b9-...`). O S3 passou a ter os dois objetos `comprovantes/<txId>.json` (247 e 253 bytes) e o `dynamodb scan` mostrou `Count: 2`, um com `resultado: COMMIT, valor: 50` e outro com `resultado: ABORT, valor: 99999`. Pela API Gateway, `GET .../comprovantes/<txId>` devolveu o comprovante completo de cada uma (com `coordenador: 2`, `decididaEm`, `emitidoEm` e a mensagem "Transferencia concluida." / "Transferencia nao realizada."), um `txId` inexistente devolveu `HTTP 404` e um `txId` com formato inválido devolveu `400 {"erro":"txId invalido"}`. **Observação:** a decisão foi tomada às 22:57:32 e o comprovante emitido às 22:57:45, uns 13 s depois: é a partida a frio da Lambda, porque na primeira execução o LocalStack prepara o ambiente de execução. As seguintes são rápidas.

### A nuvem fora do ar

**O que fiz:** `docker compose stop localstack` e uma transferência de R$ 50. **Esperado:** a transferência conclui e o log da coordenadora registra a falha de publicação. **Observado:** a resposta foi `COMMIT` (`txId 25fbea73-73a1-48f8-91a9-b5d5ce2114ec`) e o log da agência 2 mostrou:

```
agencia-2  [Vetor [79, 79, 137]] NUVEM_PUBLICACAO_FALHOU {erro=HttpConnectTimeoutException, txId=25fbea73-...}
```

(a linha aparece alguns segundos depois da resposta ao cliente, porque a publicação é assíncrona e espera o timeout de 2 s). Depois subi o LocalStack de novo, rodei o `init.sh` e consultei o `txId` pela API: **`HTTP 404`** (na primeira execução deste teste, com a transferência `d834e3f5-...`, a consulta depois da volta também deu `HTTP 404`). **Por quê:** (1) a publicação é "melhor esforço" e não é repetida: o evento foi perdido no momento em que a nuvem estava fora do ar; (2) a coordenadora não republica depois, nem na recuperação da Parte C; (3) além disso, o LocalStack sem persistência recomeça vazio, de modo que mesmo os comprovantes de antes do reinício deixaram de existir (na AWS real só o item 1 e o 2 se aplicariam). A transferência em si está correta e os saldos estão certos: só o comprovante falta.

### Regressão dos cenários 2 e 3 da Parte D, com `SNS_TOPIC_ARN` ativo

**Cenário 2 (`participante-apos-votar` na agência 1):** `HTTP 422`; o log mostrou `2PC_VOTO_TIMEOUT` da agência 1, `2PC_DECISAO_ABORT`, reentregas do ABORT, `2PC_ABORT_APLICADO` na agência 0 e `2PC_CONCLUIDA`; **também** apareceu `NUVEM_EVENTO_PUBLICADO` para o mesmo `txId` (7f061bfd-...), ou seja, o ABORT gerou comprovante. Saldos `500 / 900`, **soma 1400, reservado 0**. ✔

**Cenário 3 (`coordenador-antes-de-decidir` na agência 2):** `HTTP 503`; na volta, `2PC_ABORTO_PRESUMIDO`, reentrega do ABORT e `2PC_ABORT_APLICADO` nas agências 0 e 1, e `2PC_CONCLUIDA`. **Nenhuma** linha `NUVEM_...` apareceu para esse `txId` (b64233b1-...): a decisão de aborto foi tomada pela recuperação, que não publica. Saldos `500 / 900`, **soma 1400, reservado 0**. ✔ Nada regrediu; a nuvem não interfere no 2PC, e o cenário 3 mostra a lacuna da pergunta 3.

### Pergunta 1 — Onde a Lambda `gerar-comprovante` é idempotente? Um cenário em que a mesma mensagem chega duas vezes.

A idempotência está na gravação do índice: `PutCommand` com `ConditionExpression: 'attribute_not_exists(txId)'`. Na segunda entrega da mesma mensagem a condição falha, o DynamoDB lança `ConditionalCheckFailedException`, e o `catch` interno **ignora** exatamente essa exceção (as demais são relançadas e a mensagem volta para a fila). O objeto do S3 também é idempotente quanto à chave (`comprovantes/<txId>.json`, regravar sobrescreve o mesmo objeto), mas com uma pequena diferença: o `emitidoEm` é calculado a cada execução, então o S3 fica com a hora da última entrega e o DynamoDB com a da primeira; para ser perfeitamente consistente, o `emitidoEm` poderia vir do evento (`decididaEm`) ou o `PutObject` poderia usar `If-None-Match: *`. Um cenário concreto: o SQS padrão entrega "pelo menos uma vez". No nosso teste a primeira execução da Lambda levou uns 13 s (partida a frio) e o timeout da função é de 3 s: se a função é cortada depois de gravar no S3 e no DynamoDB, mas antes de devolver, a mensagem não é apagada da fila; quando o tempo de visibilidade expira ela é entregue de novo, e a segunda execução encontra o `txId` já indexado. Outro caso é um lote de 5 mensagens em que a 4ª falha: as outras 4 já foram processadas.

### Pergunta 2 — Por que `batchItemFailures` em vez de lançar uma exceção?

Se a função lançar uma exceção, o SQS considera o **lote inteiro** como falho e todas as mensagens ficam visíveis de novo, inclusive as que já tinham sido processadas com sucesso: elas são reprocessadas (trabalho repetido, e só não causa dano porque a função é idempotente). Pior, uma mensagem "venenosa" (por exemplo, um JSON inválido) faria as outras quatro do lote falharem junto, a cada tentativa, e depois de o número máximo de recebimentos (`maxReceiveCount`) todas iriam para a fila de mensagens mortas (DLQ), incluindo as boas. Com `batchItemFailures` (e `ReportBatchItemFailures` no event source mapping, como está no `init.sh`), a função devolve só o `messageId` das que falharam: o SQS apaga as bem-sucedidas e devolve apenas as falhas, que são retentadas e, se continuarem falhando, só elas vão para a DLQ.

### Pergunta 3 — A coordenadora cai depois de gravar a decisão e antes de publicar o evento. É aceitável? Padrão outbox.

Para o **comprovante**, que é informativo e não afeta saldos, a perda é tolerável como falha de qualidade de serviço, mas não é aceitável como regra: o cliente fez uma transferência que realmente aconteceu e não consegue comprová-la, e para auditoria ou conformidade esse buraco seria grave. Nos nossos testes o problema aparece de duas formas: a nuvem fora do ar (o evento é perdido, `404` depois) e o cenário 3, em que o aborto presumido da recuperação nunca é publicado. O padrão **transactional outbox** resolve isso gravando o evento **na mesma operação atômica** que grava a decisão, e deixando um processo separado publicá-lo depois: aqui, em `coordenar`, a decisão e a marca `nuvemPublicada=false` entrariam no mesmo `estado.salvar()` (que já é atômico: arquivo temporário, `fsync` e `ATOMIC_MOVE`). Um agendador, como o `reentregarPendentes` (a cada 3 s), publicaria no SNS todas as coordenações decididas com `nuvemPublicada=false` e, só depois de receber a confirmação do SNS, marcaria `true` e gravaria de novo. A recuperação da Parte C também marcaria como não publicadas as decisões que ela toma (aborto presumido). Isso dá entrega **pelo menos uma vez** (um crash entre publicar e marcar repete a publicação), o que é seguro porque a Lambda é idempotente. O custo é guardar o registro até a publicação, o que se liga à política de limpeza da Parte E: o estado só pode ser apagado depois de confirmado em todos os participantes **e** publicado.

### Pergunta 4 — Containers (coordenação) versus serverless (comprovante). Por que o 2PC seria uma má ideia dentro de uma função serverless?

A **coordenação em containers** é estado e tempo: a agência guarda a decisão em disco (volume), mantém temporizadores (reentrega a cada 3 s, resolução em dúvida, heartbeat do Bully) e um relógio vetorial, e precisa estar sempre acessível. Container tem partida lenta (35 a 60 s da JVM aqui), mas depois responde em milissegundos, escala por configuração (3 agências particionadas por `id % 3`) e custa o mesmo com ou sem carga. O **comprovante em serverless** é sem estado, disparado por evento e tolerante a atraso (o cliente não espera por ele): escala sozinho com o tamanho da fila, paga-se por execução e vai a zero quando não há transferências; em compensação a partida a frio é visível (cerca de 13 s na primeira execução), há limites de tempo e de concorrência, e o estado precisa ficar em serviços externos (S3, DynamoDB). O 2PC dentro de uma função seria má ideia porque o coordenador precisa de: (a) um **log durável** que sobreviva a quedas, e uma função é efêmera, sem disco persistente nem memória entre execuções; (b) **tempo contínuo** (esperar votos, reentregar a decisão a cada 3 s, ficar bloqueado esperando) e funções têm tempo máximo de execução e são cobradas pelo tempo parado esperando; (c) **previsibilidade de latência**: uma partida a frio de vários segundos estouraria o timeout de 2 s dos votos e abortaria transferências sem necessidade; (d) **entrega duplicada**: a plataforma pode executar a mesma função duas vezes, e o coordenador (que precisa de uma única decisão por transação) teria de tratar isso. Os participantes também precisam ser servidores endereçáveis e com estado (a reserva é uma promessa durável).

### Pergunta 5 — Um aspecto em que a AWS real se comportaria de forma diferente do LocalStack.

O principal são as **permissões (IAM)**. No LocalStack criamos o papel `lambda-role` sem anexar nenhuma política e as Lambdas gravaram no S3, no DynamoDB e leram do SQS sem problema, porque o LocalStack, por padrão, não aplica IAM. Na AWS real a mesma implantação falharia com `AccessDenied`: o papel precisaria de políticas para `s3:PutObject`/`GetObject`, `dynamodb:PutItem`/`GetItem`, `sqs:ReceiveMessage`/`DeleteMessage`/`GetQueueAttributes` e escrita de logs; a fila SQS também precisaria de uma **política de recurso** autorizando o tópico SNS a enviar mensagens para ela (que também não fizemos), e a agência precisaria de credenciais com `sns:Publish` e de requisições assinadas (SigV4), enquanto a nossa chamada HTTP sem assinatura só funciona no emulador. Outras diferenças: **limites e cotas** (concorrência de Lambda, throttling do DynamoDB e do API Gateway, o timeout padrão de 3 s da função), **latência** (a partida a frio de uns 13 s do LocalStack não representa a da AWS) e **custo** (cada publicação no SNS, mensagem no SQS, invocação, requisição ao S3 e GB de log do CloudWatch são cobrados, o que no emulador é zero).

## Funcionalidade adicional (Sprint 4) — Padrão outbox para o comprovante

**O que é e por que.** Na Parte F a publicação do evento é "melhor esforço": se a nuvem estiver fora do ar, ou se a coordenadora cair entre decidir e publicar, o comprovante daquela transferência nunca é gerado (foi o que mostrou o teste da nuvem fora do ar, com `404` depois da volta, e a Pergunta 3). A funcionalidade adicional implementa o padrão **transactional outbox** para que nenhum comprovante se perca, sem colocar a nuvem no caminho crítico. Commit próprio: `feat(outbox): publicacao confiavel do comprovante (padrao outbox)`.

**Como funciona** (`CoordenadorService` e `EventosNuvem`):

1. Quando a coordenadora decide, a decisão e a marca `nuvemPublicada=false` (mais o `decididaEm`) são gravadas **no mesmo `estado.salvar()` atômico** (arquivo temporário, `fsync`, `ATOMIC_MOVE`). Assim não existe decisão gravada sem o registro de que o evento ainda está pendente. A marca só é criada se a nuvem estiver configurada (`SNS_TOPIC_ARN`).
2. Depois do ponto de falha `coordenador-apos-decidir`, a coordenadora tenta publicar logo, de forma assíncrona e com timeout de 2 s, como na Parte F. Só depois que o SNS **confirma** (HTTP 200) a marca vira `nuvemPublicada=true` e é salva.
3. Um agendador (a cada 5 s, no mesmo agendador da reentrega do 2PC) varre as coordenações decididas com `nuvemPublicada=false` e republica cada uma, inclusive depois de um reinício, porque a marca está em disco. Um conjunto em memória evita duas tentativas simultâneas do mesmo `txId`. As falhas das tentativas repetidas não geram linha de log, para não encher o arquivo enquanto a nuvem estiver fora do ar; o sucesso registra `NUVEM_EVENTO_PUBLICADO` com `origem=outbox`.
4. A recuperação da Parte C (aborto presumido) também marca a decisão como pendente, então os abortos presumidos passam a gerar comprovante.
5. O evento carrega o `decididaEm` **da decisão** (e não a hora da publicação), então todas as tentativas enviam exatamente o mesmo evento; a entrega é "pelo menos uma vez", e a duplicata é inofensiva porque a Lambda `gerar-comprovante` é idempotente (Pergunta 1 da Parte F).

**Evidência:** `evidencias/sprint4/outbox.png`.

**Teste 1 — a nuvem fora do ar.** **O que fiz:** `docker compose stop localstack`, uma transferência de R$ 50, e depois `start` do LocalStack e `init.sh`. **Esperado:** o comprovante, que antes ficava perdido (`404`), passa a existir. **Observado:** a transferência `341b0b31-3ac9-461f-b225-deda7b9bdc74` voltou `COMMIT` normalmente; o log mostrou `2PC_CONCLUIDA`, `NUVEM_PUBLICACAO_FALHOU {erro=HttpConnectTimeoutException}` e, quando a nuvem voltou, `NUVEM_EVENTO_PUBLICADO {origem=outbox}` para o mesmo `txId`. A consulta pelo API Gateway devolveu o comprovante (`resultado: COMMIT`, `valor: 50`, `decididaEm 23:49:59`, `emitidoEm 23:51:09`); a diferença de cerca de 70 s é o tempo em que a nuvem esteve parada mais o `init.sh`.

**Teste 2 — a coordenadora cai depois de decidir (a situação da Pergunta 3).** **O que fiz:** `FALHA_2PC_2=coordenador-apos-decidir` e uma transferência de R$ 50. **Esperado:** a agência 2 cai depois de gravar a decisão e antes de publicar, e o evento mesmo assim é publicado depois do reinício. **Observado:** `HTTP 503` para o cliente, e o log:

```
agencia-2  [Vetor [38, 49, 66]] 2PC_DECISAO_COMMIT {txId=195a4e4e-5dea-4e41-bfc2-35a7d4526d60}
agencia-2  [FALHA INJETADA] coordenador-apos-decidir: derrubando a agencia 2 agora
agencia-2  [Vetor [47, 60, 66]] 2PC_CONCLUIDA {decisao=COMMIT, txId=195a4e4e-...}
agencia-2  [Vetor [47, 60, 67]] NUVEM_EVENTO_PUBLICADO {origem=outbox, txId=195a4e4e-...}
```

A decisão estava em disco, o 2PC terminou normalmente depois do reinício, e a publicação veio do outbox, que sem essa funcionalidade teria sido perdida. Saldos `300 / 1100`, **soma 1400, reservado 0**. ✔

**Teste 3 — regressão do cenário 3 (`coordenador-antes-de-decidir`).** `HTTP 503`; na volta, `2PC_ABORTO_PRESUMIDO`, `2PC_CONCLUIDA` (ABORT) e, diferente da Parte F, `NUVEM_EVENTO_PUBLICADO {origem=outbox}` para o `txId` `a3f45e7e-74e9-4977-8d5b-6632fc2c7b59`: o aborto presumido agora também gera comprovante. Soma 1400, reservado 0. ✔ A regressão do cenário 2 já tinha sido feita na Parte F; a mudança do outbox não toca o caminho do participante.

**Limites que ficam.** (1) O outbox vive no arquivo de estado da coordenadora: se o disco dela se perder junto com a decisão, o evento se perde (o mesmo vale para a própria decisão do 2PC). (2) Não há recuo exponencial: com a nuvem fora do ar a coordenadora tenta a cada 5 s, o que é aceitável aqui, mas num sistema real exigiria *backoff*. (3) Decisões tomadas antes desta funcionalidade não têm a marca e não são republicadas. (4) O LocalStack sem persistência perde os comprovantes já gravados quando reinicia; o outbox só marca como publicado o que o SNS aceitou, ele não reenvia o que a nuvem esqueceu depois. (5) O registro só pode ser apagado quando a decisão estiver **confirmada pelos participantes e publicada**, o que se soma à política de limpeza da Parte E.

**Continuidade (app Flutter e frontend web).** A transferência passou a responder `422` quando abortada, com o corpo `{resultado, mensagem, motivos, ...}` sem o campo `erro`, que é o que o `ApiClient` do app mostra nas respostas de falha (sem ele, o app exibiria "Erro inesperado (HTTP 422)"). Em vez de alterar o app, que não muda neste sprint, o backend passou a incluir também `erro` nas respostas abortadas, com a mensagem e os motivos. Teste: uma transferência de R$ 99.999 devolveu `HTTP 422` com `"erro":"Transferência abortada: nada foi aplicado. Motivo: Saldo insuficiente."`. O timeout de 8 s do app é maior que o tempo normal de um 2PC (2 a 4 s, mesmo com uma agência parada, por causa do timeout de 2 s do voto).

## Continuidade e regressão (Sprint 4)

**Objetivo.** Confirmar que JWT, contas, Bully, frontend web e app Flutter continuam funcionando agora que a transferência usa o 2PC. **Evidências:** `evidencias/sprint4/regressao-api.png`, `web-422.png` e `app-422.png`. Commit: `test(regressao): script de regressao da api e prints do app e web`.

**API (`agencia/regressao.ps1`).** O script cria quatro contas de teste (90 a 93, uma em cada partição, duas na agência 0) e verifica, com `PASS`/`FAIL`: `GET /bully/lider` público (200, com a líder atual `2`); login com JWT nas quatro contas; consulta sem token recusada (401); depositar, sacar e histórico (200); sacar mais que o saldo recusado (400); transferência **local** (90 para 93, as duas pontas na mesma agência, que ainda não tinha sido exercitada no 2PC) e entre agências (90 para 91 e 90 para 92), todas `200 COMMIT`; transferência de R$ 99.999 abortada com `422 ABORT` e o campo `erro` legível; origem igual ao destino recusada (400); e a **soma dos saldos preservada** (465 antes e 465 depois). Resultado: `REGRESSAO OK: nenhuma falha.` ✔ Na primeira execução, duas transferências entre agências (90 para 91 e 90 para 92) voltaram `422`: a causa mais provável é a conta 90 ter pouco saldo, por já ter sido usada nos testes do app (a soma inicial era 360, e não os 400 de quatro contas novas); não conferi o log para confirmar. Na segunda execução, depois de o script depositar R$ 100 na conta 90, todas passaram. Nas duas execuções a soma dos saldos foi preservada, e a transferência abortada não alterou nada, que é o comportamento esperado do 2PC.

**Frontend web.** O `frontend/app.js` mostra o campo `erro` das respostas de falha (`dados.erro || "Erro inesperado (HTTP ...)"`). Uma transferência de valor maior que o saldo exibiu "Transferência abortada: nada foi aplicado. Motivo: Saldo insuficiente." (`web-422.png`).

**App Flutter.** O `ApiClient` do app também só mostra o campo `erro`; como a transferência abortada devolve `422` com `resultado/mensagem/motivos`, sem esse campo o app exibiria "Erro inesperado (HTTP 422)". A correção foi no backend, que passou a incluir `erro` nas respostas abortadas (sem mudar o app, como pede o roteiro). Teste: uma transferência de R$ 9.999 para a conta 91 exibiu, na tela de Operações, a mensagem "Transferência abortada: nada foi aplicado. Motivo: Saldo insuficiente." (`app-422.png`). **Observação sobre o ambiente:** o app foi executado no **Chrome**, em modo de dispositivo móvel (para isso foi acrescentada a plataforma web com `flutter create --platforms web .`, sem alterar o código Dart); o emulador Android foi tentado, mas o build e a instalação saturaram o computador (a compilação terminou, e o Android do emulador caiu durante a instalação com `DeadSystemException`). O código executado é o mesmo do app Android.

**Mensageria (Sprint 2).** O consumidor do RabbitMQ e a dead-letter queue continuam no código. Depois das mudanças da Sprint 4 (containers, persistência e 2PC), o log de uma agência mostra que ela conecta ao CloudAMQP e declara a topologia sem erro: `topologia RabbitMQ declarada: exchange iceibank.eventos, fila fila-agencia-0 (dead-letter: fila-agencia-0.dlq), routing key agencia.0.creditar`. **Limite desta verificação:** testei a conexão e a declaração da topologia, e não a entrega de uma mensagem de ponta a ponta. A mudança de fundo é que a transferência entre agências deixou de ser uma mensagem "creditar" enviada pelo RabbitMQ depois do débito (que podia debitar sem creditar se a mensagem se perdesse) e passou a ser o 2PC pela API interna, em que o débito só é aplicado se o crédito também puder ser; a mensageria permanece disponível, mas fora do caminho da transferência.
