package com.iceibank.agencia.service;

import com.iceibank.agencia.config.AgenciaProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Papel de COORDENADOR no 2PC (equivale ao coordenador.js do roteiro): quem
 * conduz a transacao. No ICEIBank, e a agencia que o Bully elegeu como lider.
 *
 * Pontos criticos: (1) a decisao so vale depois de gravada em disco (ponto sem
 * volta); (2) COMMIT so se TODOS votaram SIM e timeout conta como NAO; (3) a
 * decisao e entregue a todos, e o coordenador insiste ate receber a confirmacao;
 * (4) aborto presumido: transacao que ficou na fase 1 quando a agencia caiu e
 * abortada ao subir, e uma transacao desconhecida e respondida com ABORT.
 *
 * O estado de cada coordenacao fica em estado.getCoordenacoes() como mapas
 * (txId, estado, decisao, participantes[...]). Todas as chaves sao criadas de
 * saida e depois so tem o valor trocado, para a gravacao em disco poder ocorrer
 * em paralelo com as atualizacoes sem erro de modificacao concorrente.
 */
@Service
public class CoordenadorService {

    private static final long TIMEOUT_MS = 2000;
    private static final long INTERVALO_REENTREGA_MS = 3000;
    private static final long INTERVALO_OUTBOX_MS = 5000;

    private final AgenciaProperties agenciaProperties;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final EstadoDuravel estado;
    private final FalhasService falhas;
    private final ClienteInterno cliente;
    private final EventosNuvem nuvem;

    private final ExecutorService pool = Executors.newCachedThreadPool(tarefa -> {
        Thread thread = new Thread(tarefa, "2pc-coordenador");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService agendador = Executors.newSingleThreadScheduledExecutor(tarefa -> {
        Thread thread = new Thread(tarefa, "2pc-reentrega");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean reentregando = new AtomicBoolean(false);
    // txIds com uma publicacao na nuvem em andamento (evita duas tentativas ao mesmo tempo)
    private final Set<String> emPublicacao = ConcurrentHashMap.newKeySet();

    public CoordenadorService(AgenciaProperties agenciaProperties, RelogioVetorial relogio,
                              RegistroEventos registro, EstadoDuravel estado, FalhasService falhas,
                              ClienteInterno cliente, EventosNuvem nuvem) {
        this.agenciaProperties = agenciaProperties;
        this.relogio = relogio;
        this.registro = registro;
        this.estado = estado;
        this.falhas = falhas;
        this.cliente = cliente;
        this.nuvem = nuvem;
    }

    // ------------------------------------------------------------ COORDENAR

    public Map<String, Object> coordenar(int idOrigem, int idDestino, double valor) {
        String txId = UUID.randomUUID().toString();
        List<Map<String, Object>> participantes = new ArrayList<>();
        participantes.add(novoParticipante(agenciaProperties.agenciaResponsavel(idOrigem), "DEBITO", idOrigem, valor));
        participantes.add(novoParticipante(agenciaProperties.agenciaResponsavel(idDestino), "CREDITO", idDestino, valor));

        Map<String, Object> coord = new LinkedHashMap<>();
        coord.put("txId", txId);
        coord.put("estado", "PREPARANDO");
        coord.put("decisao", null);
        coord.put("participantes", participantes);
        coord.put("criadaEm", System.currentTimeMillis());
        estado.getCoordenacoes().put(txId, coord);
        estado.salvar();
        registro.registrar("2PC_INICIO", relogio.eventoLocal(),
                Map.of("txId", txId, "idOrigem", idOrigem, "idDestino", idDestino, "valor", valor));

        // FASE 1: pergunta a todos os participantes se podem se comprometer (em paralelo)
        List<CompletableFuture<Void>> votos = new ArrayList<>();
        for (Map<String, Object> p : participantes) {
            votos.add(CompletableFuture.runAsync(() -> pedirVoto(txId, p), pool));
        }
        votos.forEach(CompletableFuture::join);
        falhas.falhar("coordenador-antes-de-decidir");

        // DECISAO: commit so se TODOS votaram SIM; qualquer outra coisa e abort.
        // Gravar a decisao em disco e o ponto sem volta da transacao.
        boolean todosSim = participantes.stream().allMatch(p -> "SIM".equals(p.get("voto")));
        String decisao = todosSim ? "COMMIT" : "ABORT";
        coord.put("decisao", decisao);
        coord.put("estado", "DECIDIDA");
        marcarParaPublicar(coord); // outbox: o evento fica pendente no MESMO salvar() da decisao
        estado.salvar();
        registro.registrar("2PC_DECISAO_" + decisao, relogio.eventoLocal(), Map.of("txId", txId));
        falhas.falhar("coordenador-apos-decidir");
        // Parte F: notificacao "melhor esforco" da decisao na nuvem, FORA do caminho critico
        // (assincrona, com timeout curto). Se falhar, ou se a agencia cair antes, o outbox
        // (publicarPendentesNaNuvem) tenta de novo ate o SNS confirmar.
        publicarNaNuvem(coord, "decisao", true);

        // FASE 2: comunica a decisao a todos
        List<CompletableFuture<Void>> entregas = new ArrayList<>();
        for (Map<String, Object> p : participantes) {
            entregas.add(CompletableFuture.runAsync(() -> entregarDecisao(txId, coord, p), pool));
        }
        entregas.forEach(CompletableFuture::join);
        concluirSeTudoConfirmado(coord);
        return resumo(coord);
    }

    private Map<String, Object> novoParticipante(int agencia, String tipo, int idConta, double valor) {
        Map<String, Object> operacao = new LinkedHashMap<>();
        operacao.put("tipo", tipo);
        operacao.put("idConta", idConta);
        operacao.put("valor", valor);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("agencia", agencia);
        p.put("operacao", operacao);
        p.put("voto", null);
        p.put("motivo", null);
        p.put("confirmou", false);
        return p;
    }

    private void pedirVoto(String txId, Map<String, Object> p) {
        int agencia = ((Number) p.get("agencia")).intValue();
        try {
            int[] vetorEnvio = relogio.aoEnviar();
            registro.registrar("2PC_PREPARAR_ENVIADO", vetorEnvio,
                    Map.of("txId", txId, "para", agencia, "operacao", p.get("operacao")));
            Map<String, Object> corpo = new LinkedHashMap<>();
            corpo.put("txId", txId);
            corpo.put("operacao", p.get("operacao"));
            corpo.put("coordenador", agenciaProperties.getIdAgencia());
            corpo.put("vetorEnvio", vetorEnvio);
            ClienteInterno.Resposta resposta = cliente.post(
                    agenciaProperties.urlDaAgencia(agencia) + "/2pc/preparar", corpo, TIMEOUT_MS);
            if (!resposta.sucesso()) {
                throw new IllegalStateException("HTTP " + resposta.status());
            }
            absorverVetor(resposta.corpo().get("vetorEnvio"));
            p.put("voto", resposta.corpo().get("voto"));
            Object motivo = resposta.corpo().get("motivo");
            p.put("motivo", motivo == null ? null : motivo.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            votoTimeout(txId, p, agencia);
        } catch (Exception e) {
            // sem resposta dentro do prazo conta como voto NAO
            votoTimeout(txId, p, agencia);
        }
    }

    private void votoTimeout(String txId, Map<String, Object> p, int agencia) {
        p.put("voto", "NAO");
        p.put("motivo", "Agência não respondeu a tempo.");
        registro.registrar("2PC_VOTO_TIMEOUT", relogio.eventoLocal(), Map.of("txId", txId, "agencia", agencia));
    }

    private void entregarDecisao(String txId, Map<String, Object> coord, Map<String, Object> p) {
        if (Boolean.TRUE.equals(p.get("confirmou"))) {
            return;
        }
        int agencia = ((Number) p.get("agencia")).intValue();
        String decisao = (String) coord.get("decisao");
        try {
            int[] vetorEnvio = relogio.aoEnviar();
            registro.registrar("2PC_DECISAO_ENVIADA", vetorEnvio,
                    Map.of("txId", txId, "para", agencia, "decisao", decisao));
            Map<String, Object> corpo = new LinkedHashMap<>();
            corpo.put("txId", txId);
            corpo.put("decisao", decisao);
            corpo.put("vetorEnvio", vetorEnvio);
            ClienteInterno.Resposta resposta = cliente.post(
                    agenciaProperties.urlDaAgencia(agencia) + "/2pc/decidir", corpo, TIMEOUT_MS);
            if (!resposta.sucesso()) {
                return; // nao confirmou: a reentrega periodica tenta de novo
            }
            absorverVetor(resposta.corpo().get("vetorEnvio"));
            p.put("confirmou", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // participante fora do ar: a reentrega periodica tenta de novo
        }
    }

    private void absorverVetor(Object bruto) {
        if (bruto instanceof List<?> lista && lista.size() == AgenciaProperties.NUMERO_AGENCIAS) {
            int[] vetor = new int[lista.size()];
            for (int i = 0; i < vetor.length; i++) {
                vetor[i] = ((Number) lista.get(i)).intValue();
            }
            relogio.aoReceber(vetor);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> participantesDe(Map<String, Object> coord) {
        return (List<Map<String, Object>>) coord.get("participantes");
    }

    private void concluirSeTudoConfirmado(Map<String, Object> coord) {
        synchronized (coord) {
            if ("DECIDIDA".equals(coord.get("estado"))
                    && participantesDe(coord).stream().allMatch(p -> Boolean.TRUE.equals(p.get("confirmou")))) {
                coord.put("estado", "CONCLUIDA");
                estado.salvar();
                registro.registrar("2PC_CONCLUIDA", relogio.eventoLocal(),
                        Map.of("txId", coord.get("txId"), "decisao", coord.get("decisao")));
            }
        }
    }

    private Map<String, Object> resumo(Map<String, Object> coord) {
        List<Map<String, Object>> participantes = participantesDe(coord);
        List<Object> motivos = new ArrayList<>();
        List<Object> pendentes = new ArrayList<>();
        for (Map<String, Object> p : participantes) {
            if (!"SIM".equals(p.get("voto"))) {
                motivos.add(p.get("motivo"));
            }
            if (!Boolean.TRUE.equals(p.get("confirmou"))) {
                pendentes.add(p.get("agencia"));
            }
        }
        String decisao = (String) coord.get("decisao");
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("txId", coord.get("txId"));
        resposta.put("resultado", decisao);
        resposta.put("mensagem", "COMMIT".equals(decisao)
                ? "Transferência concluída (2PC)."
                : "Transferência abortada: nada foi aplicado.");
        resposta.put("motivos", motivos);
        resposta.put("pendentesDeConfirmacao", pendentes);
        return resposta;
    }

    // ------------------------------------------------- REENTREGA / RECUPERACAO

    @EventListener(ApplicationReadyEvent.class)
    public void iniciarReentrega() {
        agendador.scheduleWithFixedDelay(this::reentregarPendentesSeguro, INTERVALO_REENTREGA_MS,
                INTERVALO_REENTREGA_MS, TimeUnit.MILLISECONDS);
        agendador.scheduleWithFixedDelay(this::publicarPendentesNaNuvemSeguro, INTERVALO_OUTBOX_MS,
                INTERVALO_OUTBOX_MS, TimeUnit.MILLISECONDS);
    }

    // Uma excecao nao tratada cancelaria TODAS as execucoes futuras do agendador.
    private void reentregarPendentesSeguro() {
        try {
            reentregarPendentes();
        } catch (RuntimeException e) {
            System.err.println("[2PC] erro na reentrega: " + e);
        }
    }

    /** Reenvia decisoes que algum participante ainda nao confirmou. */
    void reentregarPendentes() {
        if (!reentregando.compareAndSet(false, true)) {
            return;
        }
        try {
            for (Map<String, Object> coord : new ArrayList<>(estado.getCoordenacoes().values())) {
                if (!"DECIDIDA".equals(coord.get("estado"))) {
                    continue;
                }
                String txId = (String) coord.get("txId");
                List<CompletableFuture<Void>> entregas = new ArrayList<>();
                for (Map<String, Object> p : participantesDe(coord)) {
                    if (!Boolean.TRUE.equals(p.get("confirmou"))) {
                        entregas.add(CompletableFuture.runAsync(() -> entregarDecisao(txId, coord, p), pool));
                    }
                }
                entregas.forEach(CompletableFuture::join);
                concluirSeTudoConfirmado(coord);
            }
        } finally {
            reentregando.set(false);
        }
    }

    /**
     * Roda UMA vez, ao criar o bean (antes de o servidor aceitar requisicoes).
     * Transacoes que estavam na fase 1 quando a agencia caiu nunca chegaram a uma
     * decisao: por seguranca, sao abortadas ("aborto presumido").
     */
    @PostConstruct
    public void recuperar() {
        boolean mudou = false;
        for (Map<String, Object> coord : estado.getCoordenacoes().values()) {
            if ("PREPARANDO".equals(coord.get("estado"))) {
                coord.put("decisao", "ABORT");
                coord.put("estado", "DECIDIDA");
                marcarParaPublicar(coord);
                mudou = true;
                registro.registrar("2PC_ABORTO_PRESUMIDO", relogio.eventoLocal(), Map.of("txId", coord.get("txId")));
            }
        }
        if (mudou) {
            estado.salvar();
        }
    }

    // ----------------------------------------------------------------- OUTBOX

    /**
     * Padrao outbox: a decisao e o fato "evento ainda nao publicado" sao gravados juntos pelo
     * mesmo estado.salvar() (atomico). So existe se a nuvem estiver configurada.
     */
    private void marcarParaPublicar(Map<String, Object> coord) {
        coord.put("decididaEm", Instant.now().toString());
        if (nuvem.ativo()) {
            coord.put("nuvemPublicada", false);
        }
    }

    /** Tenta publicar uma decisao; so marca como publicada (e salva) depois da confirmacao do SNS. */
    private void publicarNaNuvem(Map<String, Object> coord, String origem, boolean registrarFalha) {
        if (!nuvem.ativo()) {
            return;
        }
        String txId = (String) coord.get("txId");
        if (!emPublicacao.add(txId)) {
            return;
        }
        nuvem.publicarDecisao(coord, registrarFalha, origem).whenComplete((confirmado, erro) -> {
            emPublicacao.remove(txId);
            if (Boolean.TRUE.equals(confirmado)) {
                synchronized (coord) {
                    coord.put("nuvemPublicada", true);
                    estado.salvar();
                }
            }
        });
    }

    private void publicarPendentesNaNuvemSeguro() {
        try {
            publicarPendentesNaNuvem();
        } catch (RuntimeException e) {
            System.err.println("[nuvem] erro no outbox: " + e);
        }
    }

    /** Republica as decisoes que ainda nao foram confirmadas pelo SNS (inclusive depois de um reinicio). */
    void publicarPendentesNaNuvem() {
        if (!nuvem.ativo()) {
            return;
        }
        for (Map<String, Object> coord : new ArrayList<>(estado.getCoordenacoes().values())) {
            if (coord.get("decisao") != null && Boolean.FALSE.equals(coord.get("nuvemPublicada"))) {
                publicarNaNuvem(coord, "outbox", false);
            }
        }
    }

    // ---------------------------------------------------------------- STATUS

    /** Resposta a pergunta de um participante em duvida: "qual foi a decisao?" */
    public Map<String, Object> statusDe(String txId) {
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("txId", txId);
        Map<String, Object> coord = estado.getCoordenacoes().get(txId);
        if (coord == null) {
            resposta.put("decisao", "ABORT");
            resposta.put("observacao", "transação desconhecida (aborto presumido)");
        } else if (coord.get("decisao") != null) {
            resposta.put("decisao", coord.get("decisao"));
        } else {
            resposta.put("decisao", "EM_ANDAMENTO");
        }
        return resposta;
    }
}
