package com.iceibank.agencia.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iceibank.agencia.config.AgenciaProperties;
import com.iceibank.agencia.model.Conta;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Papel de PARTICIPANTE no 2PC (equivale ao participante.js do roteiro): cada
 * agencia envolvida na transferencia (a do debito e a do credito) responde a
 * "preparar" (fase 1, votacao) e "decidir" (fase 2, decisao final).
 *
 * Regras: ao votar SIM num debito, reserva o valor e grava em disco ANTES de
 * responder; ao votar NAO, registra o aborto e nao reserva nada; tudo e
 * idempotente; se votou SIM e a decisao nao chega, esta "em duvida" e pergunta
 * ao coordenador, repetidamente, sem nunca decidir sozinho.
 */
@Service
public class ParticipanteService {

    private static final long TIMEOUT_MS = 2000;
    private static final long INTERVALO_RESOLUCAO_MS = 3000;

    public record Operacao(String tipo, int idConta, double valor) {
    }

    public record PrepararRequest(String txId, Operacao operacao, Integer coordenador, int[] vetorEnvio) {
    }

    public record DecidirRequest(String txId, String decisao, int[] vetorEnvio) {
    }

    private final AgenciaProperties agenciaProperties;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final EstadoDuravel estado;
    private final ContaService contaService;
    private final FalhasService falhas;
    // Tempo que uma transacao PREPARADA espera a decisao "normal" do coordenador antes de a
    // agencia comecar a pergunta-la (evita atropelar um coordenador que ainda esta decidindo).
    private final long gracaDuvidaMs;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(TIMEOUT_MS))
            .build();
    private final Set<String> avisouBloqueio = new HashSet<>();
    private final ScheduledExecutorService agendador = Executors.newSingleThreadScheduledExecutor(tarefa -> {
        Thread thread = new Thread(tarefa, "2pc-resolucao");
        thread.setDaemon(true);
        return thread;
    });

    public ParticipanteService(AgenciaProperties agenciaProperties, RelogioVetorial relogio,
                               RegistroEventos registro, EstadoDuravel estado, ContaService contaService,
                               FalhasService falhas,
                               @Value("${GRACA_DUVIDA_MS:15000}") long gracaDuvidaMs) {
        this.agenciaProperties = agenciaProperties;
        this.relogio = relogio;
        this.registro = registro;
        this.estado = estado;
        this.contaService = contaService;
        this.falhas = falhas;
        this.gracaDuvidaMs = gracaDuvidaMs;
    }

    // ---------------------------------------------------------------- FASE 1

    /**
     * O participante vota. So vota SIM se tem certeza de que conseguira aplicar a
     * operacao quando o coordenador mandar. E, ao votar SIM, ele se COMPROMETE:
     * grava a promessa em disco ANTES de responder.
     */
    public Map<String, Object> preparar(PrepararRequest req) {
        if (req.vetorEnvio() != null) {
            relogio.aoReceber(req.vetorEnvio());
        }
        Operacao op = req.operacao();
        // A chave inclui o tipo porque, numa transferencia entre contas da MESMA
        // agencia, ela participa duas vezes da mesma transacao (debito e credito).
        String chave = req.txId() + ":" + op.tipo();

        synchronized (contaService) {
            Map<String, Object> existente = estado.getParticipacoes().get(chave);
            if (existente != null) {
                // idempotencia: o coordenador pode repetir a pergunta
                String voto = "ABORTADO".equals(existente.get("estado")) ? "NAO" : "SIM";
                return voto("NAO".equals(voto) ? (String) existente.get("motivo") : null, voto);
            }

            Conta conta = contaService.buscar(op.idConta());
            String motivo = null;
            if (!"DEBITO".equals(op.tipo()) && !"CREDITO".equals(op.tipo())) {
                motivo = "Tipo de operação inválido.";
            } else if (conta == null) {
                motivo = "Conta não encontrada nesta agência.";
            } else if (op.valor() <= 0) {
                motivo = "Valor inválido.";
            } else if ("DEBITO".equals(op.tipo()) && conta.getDisponivel() < op.valor()) {
                motivo = "Saldo insuficiente.";
            }

            Map<String, Object> participacao = new LinkedHashMap<>();
            participacao.put("txId", req.txId());
            participacao.put("coordenador", req.coordenador());
            Map<String, Object> operacao = new LinkedHashMap<>();
            operacao.put("tipo", op.tipo());
            operacao.put("idConta", op.idConta());
            operacao.put("valor", op.valor());
            participacao.put("operacao", operacao);
            participacao.put("preparadoEm", System.currentTimeMillis());

            if (motivo != null) {
                participacao.put("estado", "ABORTADO");
                participacao.put("motivo", motivo);
                estado.getParticipacoes().put(chave, participacao);
                estado.salvar();
                registro.registrar("2PC_VOTO_NAO", relogio.eventoLocal(),
                        Map.of("txId", req.txId(), "motivo", motivo));
                return voto(motivo, "NAO");
            }

            if ("DEBITO".equals(op.tipo())) {
                conta.setReservado(conta.getReservado() + op.valor()); // o dinheiro fica "travado"
            }
            participacao.put("estado", "PREPARADO");
            estado.getParticipacoes().put(chave, participacao);
            estado.salvar(); // promessa duravel ANTES de responder SIM
            registro.registrar("2PC_VOTO_SIM", relogio.eventoLocal(),
                    Map.of("txId", req.txId(), "operacao", operacao));
            falhas.falhar("participante-apos-votar"); // caiu depois de se comprometer, antes de responder
            return voto(null, "SIM");
        }
    }

    // ---------------------------------------------------------------- FASE 2

    /**
     * O coordenador comunica a decisao final. Aplica (ou descarta) a operacao
     * preparada. Idempotente: receber a mesma decisao duas vezes e seguro.
     * Devolve um mapa com "erro" quando a transacao e desconhecida (o controller
     * responde 409 nesse caso).
     */
    public Map<String, Object> decidir(DecidirRequest req) {
        if (req.vetorEnvio() != null) {
            relogio.aoReceber(req.vetorEnvio());
        }
        String decisao = req.decisao();

        synchronized (contaService) {
            List<Map<String, Object>> minhas = new ArrayList<>();
            for (Map<String, Object> p : estado.getParticipacoes().values()) {
                if (req.txId().equals(p.get("txId"))) {
                    minhas.add(p);
                }
            }
            if (minhas.isEmpty()) {
                if ("ABORT".equals(decisao)) {
                    return ok();
                }
                Map<String, Object> erro = new LinkedHashMap<>();
                erro.put("erro", "Transação desconhecida por este participante.");
                return erro;
            }

            falhas.falhar("participante-antes-de-aplicar"); // caiu com a decisao em maos, sem aplica-la
            for (Map<String, Object> p : minhas) {
                if (!"PREPARADO".equals(p.get("estado"))) {
                    continue; // ja aplicada antes (idempotencia) ou votou NAO
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> operacao = (Map<String, Object>) p.get("operacao");
                String tipo = (String) operacao.get("tipo");
                double valor = ((Number) operacao.get("valor")).doubleValue();
                Conta conta = contaService.buscar(((Number) operacao.get("idConta")).intValue());
                if (conta == null) {
                    continue;
                }
                if ("COMMIT".equals(decisao)) {
                    if ("DEBITO".equals(tipo)) {
                        conta.setSaldo(conta.getSaldo() - valor);
                        conta.setReservado(conta.getReservado() - valor);
                    } else {
                        conta.setSaldo(conta.getSaldo() + valor);
                    }
                    p.put("estado", "COMMITADO");
                } else {
                    if ("DEBITO".equals(tipo)) {
                        conta.setReservado(conta.getReservado() - valor);
                    }
                    p.put("estado", "ABORTADO");
                }
                registro.registrar("2PC_" + decisao + "_APLICADO", relogio.eventoLocal(),
                        Map.of("txId", req.txId(), "tipo", tipo, "valor", valor));
            }
            estado.salvar(); // saldo, reserva e estado da transacao mudam juntos, de forma atomica
            return ok();
        }
    }

    // ------------------------------------------------------------ EM DUVIDA

    @EventListener(ApplicationReadyEvent.class)
    public void iniciarResolucao() {
        agendador.scheduleWithFixedDelay(this::resolverEmDuvidaSeguro, 1000, INTERVALO_RESOLUCAO_MS,
                TimeUnit.MILLISECONDS);
    }

    // Uma excecao nao tratada cancelaria TODAS as execucoes futuras do agendador.
    private void resolverEmDuvidaSeguro() {
        try {
            resolverEmDuvida();
        } catch (RuntimeException e) {
            System.err.println("[2PC] erro ao resolver transacoes em duvida: " + e);
        }
    }

    /**
     * Se este participante votou SIM e nunca recebeu a decisao (o coordenador
     * caiu, a rede falhou...), ele esta "em duvida": nao pode decidir sozinho.
     * So resta perguntar ao coordenador, repetidamente, ate conseguir resposta.
     */
    void resolverEmDuvida() {
        long agora = System.currentTimeMillis();
        List<Map<String, Object>> copia;
        synchronized (contaService) {
            copia = new ArrayList<>(estado.getParticipacoes().values());
        }
        for (Map<String, Object> p : copia) {
            if (!"PREPARADO".equals(p.get("estado")) || !(p.get("coordenador") instanceof Number coord)) {
                continue;
            }
            long preparadoEm = p.get("preparadoEm") instanceof Number n ? n.longValue() : 0L;
            if (agora - preparadoEm < gracaDuvidaMs) {
                continue; // o coordenador ainda esta no prazo normal de decidir
            }
            String txId = (String) p.get("txId");
            String decisao = consultarDecisao(coord.intValue(), txId);
            if (decisao == null) {
                // coordenador inalcancavel: bloqueada. Avisa uma vez e tenta de novo no proximo ciclo.
                if (avisouBloqueio.add(txId)) {
                    registro.registrar("2PC_BLOQUEADA_AGUARDANDO_COORDENADOR", relogio.eventoLocal(),
                            Map.of("txId", txId, "coordenador", coord.intValue()));
                }
            } else if ("COMMIT".equals(decisao) || "ABORT".equals(decisao)) {
                registro.registrar("2PC_RESOLVIDA_POR_CONSULTA", relogio.eventoLocal(),
                        Map.of("txId", txId, "decisao", decisao));
                decidir(new DecidirRequest(txId, decisao, null));
                avisouBloqueio.remove(txId);
            }
            // qualquer outra resposta ("PENDENTE"): o coordenador ainda nao decidiu, continua em duvida
        }
    }

    /** Pergunta ao coordenador. null = inalcancavel; "PENDENTE" = respondeu, mas ainda nao decidiu. */
    private String consultarDecisao(int idCoordenador, String txId) {
        try {
            HttpRequest requisicao = HttpRequest.newBuilder(
                            URI.create(agenciaProperties.urlDaAgencia(idCoordenador) + "/2pc/status/" + txId))
                    .timeout(Duration.ofMillis(TIMEOUT_MS))
                    .header("x-token-interno", agenciaProperties.getTokenInterno())
                    .GET()
                    .build();
            HttpResponse<String> resposta = http.send(requisicao, HttpResponse.BodyHandlers.ofString());
            if (resposta.statusCode() < 200 || resposta.statusCode() >= 300) {
                return null;
            }
            Object decisao = objectMapper.readValue(resposta.body(), Map.class).get("decisao");
            return decisao == null ? "PENDENTE" : decisao.toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    // --------------------------------------------------------------- helpers

    private Map<String, Object> voto(String motivo, String voto) {
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("voto", voto);
        if (motivo != null) {
            resposta.put("motivo", motivo);
        }
        resposta.put("vetorEnvio", relogio.aoEnviar());
        return resposta;
    }

    private Map<String, Object> ok() {
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("ok", true);
        resposta.put("vetorEnvio", relogio.aoEnviar());
        return resposta;
    }
}
